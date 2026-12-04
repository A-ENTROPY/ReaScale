package io.reascale.app.core.processing

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import io.reascale.app.core.MemoryBudget
import io.reascale.app.core.Tile
import io.reascale.app.core.engine.NcnnEngine
import io.reascale.app.core.engine.OnnxEngine
import io.reascale.app.core.TilePlan
import io.reascale.app.core.engine.UpscaleEngine
import io.reascale.app.core.engine.UpscaleEngine.Companion.selectPath
import io.reascale.app.core.engine.UpscalePath
import io.reascale.app.core.encode.QualityMapper
import io.reascale.app.core.imageio.ImageProbe
import io.reascale.app.core.imageio.RegionDecoder
import io.reascale.app.data.EncodeOptions
import io.reascale.app.data.EngineProfile
import io.reascale.app.data.ImageJob
import io.reascale.app.data.OutputFormat
import io.reascale.app.debug.LogBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 单张图超分全流程
 * 对应 §6.1 + §7 + §8 + §24
 *
 * 流程：
 * 1. ImageProbe 探元数据（宽/高/EXIF）
 * 2. MemoryBudget.planTiles 决定是否分块
 * 3. RegionDecoder 解码
 * 4. UpscaleEngine.upscale（StubEngine 占位 / M3 替换真 ORT）
 * 5. Bitmap.compress + MediaStoreWriter 写盘
 * 6. 返回 output Uri + 耗时
 */
/** [THRESHOLD-FIX] 整图路径 Bitmap 内存预算：180MB ≈ 4500 万输出像素（搜证：WebP 16383px / HEVC 8K / AV1 8192） */
private const val WHOLE_IMAGE_BITMAP_BUDGET_BYTES = 180L * 1024L * 1024L

/** [THRESHOLD-FIX] HEIC/HEIF/AVIF 编码器边长上限（HEVC 硬件 8K 级 / libaom 实用 8192） */
private const val ENCODER_EDGE_LIMIT = 8192L

class ImageProcessor(
    private val context: Context,
    private val engineProvider: (String) -> UpscaleEngine,
    // [FIX 2026-08-17] 用户选择的输出目录（SAF tree uri，设置页配置；空=默认相册）
    private val outputDirProvider: suspend () -> String = { "" }
) {
    // [FIX 2026-08-11] 引擎缓存：复用 NcnnEngine 实例避免反复加载模型
    // 同时防止多个引擎实例并发推理导致 ncnn 内部死锁
    // [P0-FIX 2026-12-05] mutableMapOf → ConcurrentHashMap：最多 4 个 worker 并发
    // getOrPut/remove 时普通 HashMap 会结构损坏，还可能重复创建 ~50MB 的 native 引擎。
    private val engineCache = java.util.concurrent.ConcurrentHashMap<String, UpscaleEngine>()

    /**
     * 分块处理结果。
     *
     * [P0-FIX 2026-12-05] 原实现用单例字段 `streamingDoneUri` 传递流式输出 Uri：
     * 该字段写入后**永不置空**，而 process() 又无条件早返回。后果是一旦队列里有任意
     * 一张大图走了流式路径，后续每一张图都会直接返回上一张的输出 Uri 并被标记
     * COMPLETED —— 批量处理静默产出错误文件（比崩溃更隐蔽）。
     * 现改为显式返回值：天然按调用隔离，并发下也不会串扰。
     */
    private sealed interface TiledOutcome {
        /** 常规路径：返回待编码的位图 */
        data class Raster(val bitmap: Bitmap) : TiledOutcome

        /** 流式路径：已直接写盘完成，返回最终 Uri */
        data class Streamed(val uri: Uri) : TiledOutcome
    }

    /**
     * 处理单个 Job，更新进度 + 最终状态
     *
     * 注意：调用方应负责把 Job 标 RUNNING + COMPLETED/FAILED，
     *       本方法只通过 [progress] 回调返回中间进度（0..1）。
     * progress 是普通 lambda，因为 UpscaleEngine.upscale 接受非 suspend 回调
     *
     * 闪退防护（systematic-debugging 2026-08-01）：
     * - 每个 step 都包 try-catch（ImageProbe / engineProvider / decode / upscale / encode / write）
     * - 单步失败 → markFailed，不让 app crash
     *
     * 超大图像分块策略（spec §7.2 + §24）：
     * - 单张图总面积 > 32M pixel → 走 processTiled（BitmapRegionDecoder 流式分块）
     * - 单块 ≤ 2M pixel（2000x1000 长条形），按 baseScale 4x 输出 = 8000x4000 (32M) 安全
     * - 引擎处理后再按 baseScale 缩放回输出位置
     */
    suspend fun process(
        job: ImageJob,
        profile: EngineProfile,
        progress: (Float) -> Unit
    ): Result<Uri> = runCatching {
        progress(0.05f)
        LogBus.i("ImageProcessor", "🚀 process START: job=${job.id.take(8)}, src=${job.sourceDisplayName}, engine=${profile.id}, targetScale=${job.upscalePlan.targetScale}, sizeBytes=${job.sourceSizeBytes}")

        // 1. 探元数据
        val srcUri = Uri.parse(job.sourceUri)
        val meta = try {
            ImageProbe.probe(context, srcUri)
        } catch (t: Throwable) {
            throw IllegalStateException("图片元数据读取失败: ${t.message}", t)
        } ?: throw IllegalStateException("无法读取图片元数据: ${job.sourceUri}")
        progress(0.10f)
        LogBus.i("ImageProcessor", "📷 meta: ${meta.width}x${meta.height}, ${meta.fileSizeBytes} bytes")

        // 2. 选择引擎（来自 profile）— 缓存复用
        val engine = try {
            val e = engineCache.getOrPut(profile.id) {
                engineProvider(profile.id).also {
                    LogBus.i("ImageProcessor", "🎯 新引擎创建: ${it::class.java.simpleName}, id=${it.engineId}")
                }
            }
            e
        } catch (t: Throwable) {
            // 缓存创建失败，清除缓存项
            engineCache.remove(profile.id)
            LogBus.e("ImageProcessor", "🔴 engine loading FAILED for ${profile.id}", t)
            throw IllegalStateException("引擎加载失败: ${t.message}", t)
        }

        // 3. 选路径（§24 三路径放大）
        val path = selectPath(profile, job.upscalePlan)
        val factor = when (path) {
            UpscalePath.BASIC -> profile.capabilities.baseScale
            UpscalePath.CHAIN -> job.upscalePlan.targetScale
            UpscalePath.BASIC_DOWNSCALE -> profile.capabilities.baseScale
        }

        // 4. 解块 + 推理 + 拼回
        // v18 策略：
        //   - 超大图（> 32M pixel）：BitmapRegionDecoder 流式分块 + 每块独立推理（串行但每块小）
        //   - 大图（> 2M pixel）：整图解码后交给 OnnxEngine 内部并行 tile 处理
        //   - 小图（≤ 2M pixel）：整图解码 + 一次推理
        // 这样 OnnxEngine 的并行 tile 能力在中等大图上能充分发挥
        val baseNameEarly = try { job.sourceDisplayName.substringBeforeLast('.') }
            catch (t: Throwable) { "image" }
        val tiledOutcome: TiledOutcome = try {
            // [THRESHOLD-FIX 2026-08-29] 整图路径内存阈值（搜证后重设）：
            // - WebP(libwebp) 最大 16383px 边；HEVC 硬件编码器 8K 级（8192 边）；
            //   AV1/libaom 实用上限 8192 边；JPEG/PNG 无实用上限（流式兜底）
            // - 输出 ≤ 180MB bitmap（≈4500 万像素 ≈ 8192×5500）：WebP 总能编；
            //   HEIC/HEIF/AVIF 需再按 8192 边长校验（下方 forceStreaming）
            // - >180MB 输出：JXL/PNG/JPEG 走流式；其余格式降级 JPEG（流式）
            val hugeOutput = meta.width.toLong() * factor * meta.height * factor * 4L >
                WHOLE_IMAGE_BITMAP_BUDGET_BYTES
            // [THRESHOLD-FIX] HEIC/HEIF/AVIF 依赖硬件 HEVC / libaom：边长超 8192（8K）必失败 → 强制降级流式
            val fmt = job.encodeOptions.format
            val overEncoderLimit = (fmt == io.reascale.app.data.OutputFormat.HEIC ||
                fmt == io.reascale.app.data.OutputFormat.HEIF ||
                fmt == io.reascale.app.data.OutputFormat.AVIF) &&
                (meta.width.toLong() * factor > ENCODER_EDGE_LIMIT || meta.height.toLong() * factor > ENCODER_EDGE_LIMIT)
            if (meta.pixelCount > 32_000_000L || hugeOutput || overEncoderLimit) {
                // 超大图 / 超出编码器限制：BitmapRegionDecoder 流式分块 + 流式/降级写出
                val plan = MemoryBudget.planTiles(meta.width, meta.height, context)
                processTiled(engine, srcUri, meta.width, meta.height, plan, factor, profile, baseNameEarly, job, progress)
            } else {
                // 普通图/大图：整图解码 → OnnxEngine 内部并行 tile
                val src = safeDecodeBitmap(context, srcUri, meta.width, meta.height)
                    ?: throw IllegalStateException("解码失败")
                val bmp = try {
                    // [FIX 2026-08-17] 引擎 tile 级进度 → 平滑映射 0.10..0.90
                    engine.upscale(src, job.upscalePlan) { p ->
                        progress(0.10f + p * 0.80f)
                    }
                } finally {
                    if (!src.isRecycled) src.recycle()
                }
                TiledOutcome.Raster(bmp)
            }
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("内存不足（OOM），请缩小图片或降低并发数", oom)
        }
        // [P0-FIX 2026-12-05] 流式路径已直接写盘：返回**本次调用**自己的 Uri，
        // 不再依赖共享字段（原实现会把上一张图的输出 Uri 串给当前任务）。
        var finalBitmap: Bitmap = when (tiledOutcome) {
            is TiledOutcome.Streamed -> {
                progress(1.0f)
                return@runCatching tiledOutcome.uri
            }
            is TiledOutcome.Raster -> tiledOutcome.bitmap
        }
        // [FIX 2026-08-16] 确保实际输出尺寸 = 目标放大倍数 × 原图
        // 引擎可能因 CHAIN 非整除（如 3x 模型 target=4）只输出了 baseScale 次方倍，
        // 这里把 finalBitmap 缩放到准确的 targetScale 尺寸
        val desiredW = meta.width * job.upscalePlan.targetScale
        val desiredH = meta.height * job.upscalePlan.targetScale
        if (finalBitmap.width != desiredW || finalBitmap.height != desiredH) {
            LogBus.i("ImageProcessor", "🔧 输出尺寸校正: ${finalBitmap.width}x${finalBitmap.height} → ${desiredW}x${desiredH}")
            val scaled = Bitmap.createScaledBitmap(finalBitmap, desiredW, desiredH, true)
            if (scaled !== finalBitmap && !finalBitmap.isRecycled) finalBitmap.recycle()
            finalBitmap = scaled
        }
        progress(0.90f)

        // 5. C 路径：4x→2x 下采样（user 选了比 baseScale 小的 target）
        val outBitmap: Bitmap = if (path == UpscalePath.BASIC_DOWNSCALE &&
            job.upscalePlan.targetScale < profile.capabilities.baseScale) {
            try {
                val targetW = meta.width * job.upscalePlan.targetScale
                val targetH = meta.height * job.upscalePlan.targetScale
                Bitmap.createScaledBitmap(finalBitmap, targetW, targetH, true).also {
                    if (it !== finalBitmap && !finalBitmap.isRecycled) finalBitmap.recycle()
                }
            } catch (oom: OutOfMemoryError) {
                throw IllegalStateException("下采样 OOM", oom)
            }
        } else {
            finalBitmap
        }
        progress(0.92f)

        // 6. 编码 + 写盘（[FIX 2026-08-17] 支持设置页配置的输出目录）
        val outUri = try {
            MediaStoreWriter.write(
                context = context,
                bitmap = outBitmap,
                options = job.encodeOptions,
                displayName = "${baseNameEarly}_${profile.capabilities.baseScale}x",
                outputDirUri = outputDirProvider()
            )
        } catch (t: Throwable) {
            throw IllegalStateException("输出失败: ${t.message}", t)
        } ?: throw IllegalStateException("写入失败")
        if (!outBitmap.isRecycled) outBitmap.recycle()

        progress(1.0f)
        outUri
    }

    /**
     * 分块流式处理
     * 每块单独解码 → 推理 → 画到最终 canvas
     * 内存峰值 ≈ 1 个 tile 大小 + 引擎常驻
     *
     * 2026-08-08 v8 OOM 终极修复：sub-canvas 拆分（支持 1 亿像素）
     * 之前（v7）：申请整张 outBitmap（1 亿像素@2x = 1.6GB）→ 必 OOM
     * 现在（v8.1）：先尝试单 canvas（< 200MB bitmap）。
     *           单 canvas OOM → fallback 到 multi-PNG 输出（4x4 = 16 个 sub-canvas PNG）
     */
    private suspend fun processTiled(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        plan: TilePlan,
        factor: Int,
        profile: EngineProfile,
        baseName: String,  // 2026-08-08 v8.1: 大图 multi-PNG 需此参数
        job: ImageJob,
        progress: (Float) -> Unit
    ): TiledOutcome {
        val outW = srcW * factor
        val outH = srcH * factor
        val outPx = outW.toLong() * outH.toLong()
        LogBus.i("ImageProcessor", "🟦 processTiled: src=${srcW}x${srcH} → out=${outW}x${outH} (${outPx}px), factor=${factor}x")

        // === v8 决策：output bitmap 大小 vs heap ===
        // [OOM-FIX 2026-08-29] 整图路径阈值 200MB → 32MB：40MP 输出 Bitmap(native) 192MB +
        // 输入解码 48MB + NCNN 中间缓冲 = 单张 300-400MB 峰值；2-3 并发即 1GB+ 高峰 →
        // [THRESHOLD-FIX 2026-08-29] 整图 vs 流式阈值：输出 ≤180MB bitmap（≈4500 万像素）走整图
        // （WebP 16383px / HEVC 8K / AV1 8192 均覆盖，见 process() 注释）；超出走流式/降级。
        val outputBitmapBytes = outPx * 4L
        val maxOutputBitmapBytes = WHOLE_IMAGE_BITMAP_BUDGET_BYTES
        val canFitSingleBitmap = outputBitmapBytes <= maxOutputBitmapBytes

        // [FIX 2026-08-18] 超大输出（>180MB bitmap）：
        // JXL → libjxl 流式编码；PNG → 纯 Kotlin StreamingPngWriter；
        // 其他格式暂不支持流式，明确报错并给出建议。
        if (!canFitSingleBitmap) {
            when (job.encodeOptions.format) {
                OutputFormat.JXL -> return TiledOutcome.Streamed(
                    processTiledStreamingJxl(
                        engine, srcUri, srcW, srcH, factor, baseName, job, progress
                    )
                )
                OutputFormat.PNG -> return TiledOutcome.Streamed(
                    processTiledStreamingPng(
                        engine, srcUri, srcW, srcH, factor, baseName, job, progress
                    )
                )
                OutputFormat.JPEG -> return TiledOutcome.Streamed(
                    processTiledStreamingJpeg(
                        engine, srcUri, srcW, srcH, factor, baseName, job, progress
                    )
                )
                // [FIX 2026-08-25] WebP/HEIC/HEIF/AVIF 均依赖整图编码器（HeifWriter
                //   INPUT_MODE_BITMAP / libaom），无流式入口；且硬件 HEVC 编码器普遍有
                //   分辨率上限（4K-8K），超大图必然失败 → 统一自动降级 JPEG，不再抛错
                OutputFormat.WEBP,
                OutputFormat.HEIC,
                OutputFormat.HEIF,
                OutputFormat.AVIF -> {
                    LogBus.w(
                        "ImageProcessor",
                        "⚠️ ${job.encodeOptions.format} 不支持超大图流式输出，已自动改用 JPEG"
                    )
                    val jpegJob = job.copy(encodeOptions = job.encodeOptions.copy(format = OutputFormat.JPEG))
                    return TiledOutcome.Streamed(
                        processTiledStreamingJpeg(
                            engine, srcUri, srcW, srcH, factor, baseName, jpegJob, progress
                        )
                    )
                }
            }
        }

        // [FIX 2026-08-11] 输出 bitmap > 200MB 时抛异常，避免 OOM → native SIGSEGV
        // 超大图可后续走 processTiledMultiPng（v8.1 已实现但输出路径需重构）
        if (!canFitSingleBitmap) {
            throw IllegalStateException(
                "输出图片过大（${outPx}px ≈ ${outputBitmapBytes / 1024 / 1024}MB），" +
                "超过单 canvas 上限 200MB。请缩小图片或降低放大倍数"
            )
        }
        return TiledOutcome.Raster(
            processTiledSingleCanvas(
                engine, srcUri, srcW, srcH, plan, factor, outW, outH, progress
            )
        )
    }

    /**
     * 流式 JPEG：超大输出不驻留整图（纯 Kotlin StreamingJpegWriter）。
     * 行带两阶段，同 PNG 版。
     */
    private suspend fun processTiledStreamingJpeg(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        factor: Int,
        baseName: String,
        job: ImageJob,
        progress: (Float) -> Unit
    ): Uri {
        val outW = srcW * factor
        val outH = srcH * factor
        LogBus.i("ImageProcessor", "🟩 streaming-JPEG: src=${srcW}x${srcH} → out=${outW}x${outH} (${outW.toLong() * outH}px)")

        val tile = MemoryBudget.maxTileEdge(context).coerceIn(128, 256)
        val outTile = tile * factor
        val bands = (srcH + tile - 1) / tile
        val cols = (srcW + tile - 1) / tile
        val totalTiles = bands * cols

        val displayName = "${baseName}_${factor}x"
        val quality = QualityMapper.directQuality(job.encodeOptions)

        val uri = MediaStoreWriter.writeJpegStreaming(
            context = context,
            displayName = displayName,
            outputDirUri = outputDirProvider(),
            width = outW,
            height = outH,
            quality = quality,
            produce = { feed ->
                val doneTiles = java.util.concurrent.atomic.AtomicInteger(0)
                for (band in 0 until bands) {
                    val y0 = band * tile
                    val th = (srcH - y0).coerceAtMost(tile)
                    // 并行推理本行带所有列
                    val rowBitmaps = inferBandParallel(
                        engine, srcUri, y0, th, cols, tile, srcW, factor, doneTiles, totalTiles, progress
                    )
                    try {
                        val bandOutH = rowBitmaps.maxOf { it.bmp.height }
                        val row = ByteArray(outW * 3)
                        for (yy in 0 until bandOutH) {
                            java.util.Arrays.fill(row, 0)
                            for (bt in rowBitmaps) {
                                if (yy >= bt.bmp.height) continue
                                val w = bt.bmp.width
                                val pxRow = IntArray(w)
                                bt.bmp.getPixels(pxRow, 0, w, 0, yy, w, 1)
                                for (xx in 0 until w) {
                                    val p = pxRow[xx]
                                    val o = (bt.xOff + xx) * 3
                                    row[o] = ((p shr 16) and 0xFF).toByte()
                                    row[o + 1] = ((p shr 8) and 0xFF).toByte()
                                    row[o + 2] = (p and 0xFF).toByte()
                                }
                            }
                            feed(band * outTile + yy, 0, row)
                        }
                    } finally {
                        rowBitmaps.forEach { if (!it.bmp.isRecycled) it.bmp.recycle() }
                    }
                }
            },
            progress = progress
        )
        if (uri == null) throw IllegalStateException("流式 JPEG 输出失败")
        LogBus.i("ImageProcessor", "✅ streaming-JPEG done: $uri")
        return uri
    }

    /** 行带 tile 数据 */
    private class BandTile(val xOff: Int, val bmp: Bitmap)

    /**
     * [PERF 2026-08-25] 行带 tile 并行推理：解码+推理并发（Dispatchers.Default），
     * 结果按列序返回。ONNX ORT Session 线程安全可并发 run；
     * NCNN 引擎由 C++ 内部行带并行，Kotlin 层 inferenceLock 会串行化但
     * 解码仍并行，且 NCNN 场景走 processTiledSingleCanvas 不经过本函数。
     *
     * @return 与 [cols] 同序的放大后位图列表（调用方负责 recycle）
     */
    private suspend fun inferBandParallel(
        engine: UpscaleEngine,
        srcUri: Uri,
        y0: Int,
        th: Int,
        cols: Int,
        tile: Int,
        srcW: Int,
        factor: Int,
        doneTiles: java.util.concurrent.atomic.AtomicInteger,
        totalTiles: Int,
        progress: (Float) -> Unit
    ): List<BandTile> = coroutineScope {
        // [PERF] 限流 4 路并发：ORT intra-op=2 → 4×2=8 线程填满大核不过订阅
        val sem = kotlinx.coroutines.sync.Semaphore(4)
        val jobs = (0 until cols).map { col ->
            async(Dispatchers.Default) {
                sem.acquire()
                try {
                    val x0 = col * tile
                    val tw = (srcW - x0).coerceAtMost(tile)
                    val rect = android.graphics.Rect(x0, y0, x0 + tw, y0 + th)
                    val tileBmp = RegionDecoder.decodeRegion(context, srcUri, rect)
                        ?: throw IllegalStateException("分块解码失败 at $rect")
                    try {
                        val up = engine.upscale(
                            input = tileBmp,
                            plan = io.reascale.app.data.UpscalePlan(targetScale = factor)
                        ) { }
                        val d = doneTiles.incrementAndGet()
                        progress(0.10f + (d.toFloat() / totalTiles) * 0.82f)
                        BandTile(x0 * factor, up)
                    } finally {
                        if (!tileBmp.isRecycled) tileBmp.recycle()
                    }
                } finally {
                    sem.release()
                }
            }
        }
        jobs.awaitAll()
    }

    /**
     * 流式 PNG：超大输出不驻留整图（纯 Kotlin StreamingPngWriter）。
     * 行带两阶段：先推理行带内所有列 tile（保留位图），再逐输出行拼整行喂入。
     * 行带位图内存 ≈ nCols × bandOutH × bandOutW × 4（tile=256 → ~80MB）。
     */
    private suspend fun processTiledStreamingPng(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        factor: Int,
        baseName: String,
        job: ImageJob,
        progress: (Float) -> Unit
    ): Uri {
        val outW = srcW * factor
        val outH = srcH * factor
        LogBus.i("ImageProcessor", "🟩 streaming-PNG: src=${srcW}x${srcH} → out=${outW}x${outH} (${outW.toLong() * outH}px)")

        val tile = MemoryBudget.maxTileEdge(context).coerceIn(128, 256)
        val outTile = tile * factor
        val bands = (srcH + tile - 1) / tile
        val cols = (srcW + tile - 1) / tile
        val totalTiles = bands * cols

        val displayName = "${baseName}_${factor}x"
        // [FIX 2026-08-25] 质量条映射：q=100→0(最快) q=1→9(最大压缩)，与 Bitmap.compress 一致
        val compressionLevel = QualityMapper.pngCompressionLevel(job.encodeOptions)

        val uri = MediaStoreWriter.writePngStreaming(
            context = context,
            displayName = displayName,
            outputDirUri = outputDirProvider(),
            width = outW,
            height = outH,
            compressionLevel = compressionLevel,
            produce = { feed ->
                val doneTiles = java.util.concurrent.atomic.AtomicInteger(0)
                for (band in 0 until bands) {
                    val y0 = band * tile
                    val th = (srcH - y0).coerceAtMost(tile)
                    // 1. 并行推理本行带所有列
                    val rowBitmaps = inferBandParallel(
                        engine, srcUri, y0, th, cols, tile, srcW, factor, doneTiles, totalTiles, progress
                    )
                    try {
                        val bandOutH = rowBitmaps.maxOf { it.bmp.height }
                        val row = ByteArray(outW * 3)
                        for (yy in 0 until bandOutH) {
                            java.util.Arrays.fill(row, 0)
                            for (bt in rowBitmaps) {
                                if (yy >= bt.bmp.height) continue
                                val w = bt.bmp.width
                                val pxRow = IntArray(w)
                                bt.bmp.getPixels(pxRow, 0, w, 0, yy, w, 1)
                                var xx = 0
                                while (xx < w) {
                                    val p = pxRow[xx]
                                    val o = (bt.xOff + xx) * 3
                                    row[o] = ((p shr 16) and 0xFF).toByte()
                                    row[o + 1] = ((p shr 8) and 0xFF).toByte()
                                    row[o + 2] = (p and 0xFF).toByte()
                                    xx++
                                }
                            }
                            feed(band * outTile + yy, 0, row)
                        }
                    } finally {
                        rowBitmaps.forEach { if (!it.bmp.isRecycled) it.bmp.recycle() }
                    }
                }
            },
            progress = progress
        )
        if (uri == null) throw IllegalStateException("流式 PNG 输出失败")
        LogBus.i("ImageProcessor", "✅ streaming-PNG done: $uri")
        return uri
    }

    /**
     * 流式 JXL：超大输出（bitmap >200MB）不驻留整图。
     * 外部按无重叠 tile 网格逐个解码→推理，输出行直接流式
     * 喂入 libjxl（jxl_stream_writer JNI），完成后写 MediaStore/SAF。
     *
     * 完成后直接返回输出 Uri（[P0-FIX 2026-12-05] 已改为显式返回值，
     * 不再经共享字段传递，避免跨任务串扰）。
     */
    private suspend fun processTiledStreamingJxl(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        factor: Int,
        baseName: String,
        job: ImageJob,
        progress: (Float) -> Unit
    ): Uri {
        val outW = srcW * factor
        val outH = srcH * factor
        LogBus.i("ImageProcessor", "🟩 streaming-JXL: src=${srcW}x${srcH} → out=${outW}x${outH} (${outW.toLong() * outH}px)")

        // 无重叠 tile 网格（步长限制 512 → 行带并行度受控）
        val tile = MemoryBudget.maxTileEdge(context).coerceIn(128, 256)
        val cols = (srcW + tile - 1) / tile
        val bands = (srcH + tile - 1) / tile
        val totalTiles = bands * cols
        LogBus.i("ImageProcessor", "🟩 streaming-JXL grid=${cols}x${bands} tile=$tile")

        val displayName = "${baseName}_${factor}x"
        val quality = QualityMapper.directQuality(job.encodeOptions)
        val lossless = quality >= 100

        val uri = MediaStoreWriter.writeJxlStreaming(
            context = context,
            displayName = displayName,
            outputDirUri = outputDirProvider(),
            width = outW,
            height = outH,
            quality = quality,
            lossless = lossless,
            produce = { feed ->
                val doneTiles = java.util.concurrent.atomic.AtomicInteger(0)
                for (band in 0 until bands) {
                    val y0 = band * tile
                    val th = (srcH - y0).coerceAtMost(tile)
                    // 并行推理本行带所有列（tile 输出覆盖语义：后列覆盖同区域？无重叠网格→各列独立）
                    val rowBitmaps = inferBandParallel(
                        engine, srcUri, y0, th, cols, tile, srcW, factor, doneTiles, totalTiles, progress
                    )
                    try {
                        // 行带内逐 tile 按行喂出（xOff 定位）
                        for (bt in rowBitmaps) {
                            val uW = bt.bmp.width
                            val uH = bt.bmp.height
                            // [OOM-FIX 2026-08-29] 整块 IntArray(uW*uH) 改逐行取像素：
                            // 5120 宽 tile 的整块像素数组 = 100MB+ Java heap（上千张累计
                            // GC 滞留 → heap 逼近限制 → MIUI ProcessManager 杀进程）
                            val pxRow = IntArray(uW)
                            val row = ByteArray(uW * 3)
                            for (yy in 0 until uH) {
                                bt.bmp.getPixels(pxRow, 0, uW, 0, yy, uW, 1)
                                for (xx in 0 until uW) {
                                    val p = pxRow[xx]
                                    row[xx * 3] = ((p shr 16) and 0xFF).toByte()
                                    row[xx * 3 + 1] = ((p shr 8) and 0xFF).toByte()
                                    row[xx * 3 + 2] = (p and 0xFF).toByte()
                                }
                                feed(y0 * factor + yy, bt.xOff, row)
                            }
                        }
                    } finally {
                        rowBitmaps.forEach { if (!it.bmp.isRecycled) it.bmp.recycle() }
                    }
                }
            },
            progress = progress
        )
        if (uri == null) {
            throw IllegalStateException("流式 JXL 输出失败")
        }
        LogBus.i("ImageProcessor", "✅ streaming-JXL done: $uri")
        return uri
    }

    /**
     * v8 子函数：单 canvas 分块处理（适用于 output ≤ 200MB bitmap）
     */
    private suspend fun processTiledSingleCanvas(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        plan: TilePlan,
        factor: Int,
        outW: Int,
        outH: Int,
        progress: (Float) -> Unit
    ): Bitmap {
        val canvas = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val androidCanvas = android.graphics.Canvas(canvas)
        val tileCount = plan.tiles.size.coerceAtLeast(1)
        val doneTiles = java.util.concurrent.atomic.AtomicInteger(0)

        // [PERF 2026-08-29] 主路径 tile 并行化：tile 解码+推理并发（Semaphore(4)），
        // 拼接按序在主线程完成（canvas 不同区域，无竞争）。
        // 前提：引擎支持并发推理——NCNN 已去 Mutex（官方多 extractor 并发）、ONNX 本就无锁。
        val sem = kotlinx.coroutines.sync.Semaphore(4)
        coroutineScope {
            val jobs = plan.tiles.map { tile ->
                async(Dispatchers.Default) {
                    sem.acquire()
                    try {
                        val rect = android.graphics.Rect(
                            tile.x, tile.y,
                            (tile.x + tile.w).coerceAtMost(srcW),
                            (tile.y + tile.h).coerceAtMost(srcH)
                        )
                        val tileBmp = RegionDecoder.decodeRegion(context, srcUri, rect)
                            ?: throw IllegalStateException("分块解码失败 at $rect")
                        try {
                            val idx = doneTiles.get()
                            val upscaledTile = engine.upscale(
                                input = tileBmp,
                                plan = io.reascale.app.data.UpscalePlan(targetScale = factor),
                                progress = { p ->
                                    progress(0.10f + ((idx + p) / tileCount) * 0.80f)
                                }
                            )
                            Pair(tile, upscaledTile)
                        } finally {
                            if (!tileBmp.isRecycled) tileBmp.recycle()
                        }
                    } finally {
                        sem.release()
                    }
                }
            }
            // 按序拼接 + 回收（保留 tile 顺序，避免抖动画面）
            for (job in jobs) {
                val (tile, upscaledTile) = job.await()
                try {
                    androidCanvas.drawBitmap(
                        upscaledTile,
                        (tile.x * factor).toFloat(),
                        (tile.y * factor).toFloat(),
                        null
                    )
                } finally {
                    if (!upscaledTile.isRecycled) upscaledTile.recycle()
                }
                doneTiles.incrementAndGet()
                progress(0.10f + (doneTiles.get().toFloat() / tileCount) * 0.78f)
            }
        }
        return canvas
    }

    /**
     * v8.1 子函数：multi-PNG 输出（适用于 output > 200MB bitmap）
     *
     * 1 亿像素 @ 2x = 20000x20000 = 400M pixel = 1.6GB bitmap → Android Bitmap 100% 失败
     * 解决：拆 4x4 = 16 个 sub-canvas（每块 ≤ 100MB bitmap），每个 sub-canvas 完成后立即 compress(PNG, 95)
     *       写入 MediaStore 文件：displayName_row_col.png
     * 内存峰值：sub-canvas 100MB + tile bitmap + 其它 ~80MB = 180MB < 256MB ✅
     */
    private suspend fun processTiledMultiPng(
        engine: UpscaleEngine,
        srcUri: Uri,
        srcW: Int,
        srcH: Int,
        plan: TilePlan,
        factor: Int,
        outW: Int,
        outH: Int,
        baseName: String,
        profile: EngineProfile,
        progress: (Float) -> Unit
    ): Uri {
        // 决定 4x4 sub-canvas 数（output 长宽方向）
        val subCanvasCount = 4
        val subW = outW / subCanvasCount
        val subH = outH / subCanvasCount
        LogBus.i("ImageProcessor", "🟩 v8.1 multi-PNG: out=${outW}x${outH}, sub-canvas=4x4 of ~${subW}x${subH}")

        var primaryUri: Uri? = null
        val baseDisplayName = "${baseName}_${profile.capabilities.baseScale.toInt()}x"
        val totalSubCanvas = subCanvasCount * subCanvasCount
        var processedSubCanvas = 0

        for (subRow in 0 until subCanvasCount) {
            for (subCol in 0 until subCanvasCount) {
                val sxOrg = subCol * subW
                val syOrg = subRow * subH
                val sxEnd = if (subCol == subCanvasCount - 1) outW else (subCol + 1) * subW
                val syEnd = if (subRow == subCanvasCount - 1) outH else (subRow + 1) * subH
                val curSubW = sxEnd - sxOrg
                val curSubH = syEnd - syOrg
                val subCanvasBitmap = Bitmap.createBitmap(curSubW, curSubH, Bitmap.Config.ARGB_8888)
                val subCanvas = android.graphics.Canvas(subCanvasBitmap)
                LogBus.i("ImageProcessor", "🟩 sub-canvas [$subRow,$subCol]: ${curSubW}x${curSubH}")

                // 处理所有影响此 sub-canvas 的 tile
                for (tile in plan.tiles) {
                    val rect = android.graphics.Rect(
                        tile.x, tile.y,
                        (tile.x + tile.w).coerceAtMost(srcW),
                        (tile.y + tile.h).coerceAtMost(srcH)
                    )
                    val tileBmp = RegionDecoder.decodeRegion(context, srcUri, rect)
                        ?: throw IllegalStateException("分块解码失败 at $rect")
                    try {
                        val upscaledTile = engine.upscale(
                            input = tileBmp,
                            plan = io.reascale.app.data.UpscalePlan(targetScale = factor),
                            progress = { /* 块内进度不细分 */ }
                        )
                        try {
                            val tileOutX = tile.x * factor
                            val tileOutY = tile.y * factor
                            val localX = tileOutX - sxOrg
                            val localY = tileOutY - syOrg
                            if (tileOutX + upscaledTile.width > sxOrg && tileOutX < sxEnd &&
                                tileOutY + upscaledTile.height > syOrg && tileOutY < syEnd) {
                                subCanvas.drawBitmap(
                                    upscaledTile,
                                    localX.toFloat(),
                                    localY.toFloat(),
                                    null
                                )
                            }
                        } finally {
                            if (!upscaledTile.isRecycled) upscaledTile.recycle()
                        }
                    } finally {
                        if (!tileBmp.isRecycled) tileBmp.recycle()
                    }
                }

                // 立即 compress(PNG, 95) → 写 MediaStore
                val subDisplayName = "${baseDisplayName}_r${subRow}_c${subCol}"
                val subUri = MediaStoreWriter.write(
                    context = context,
                    bitmap = subCanvasBitmap,
                    options = io.reascale.app.data.EncodeOptions(
                        format = io.reascale.app.data.OutputFormat.PNG,
                        quality = 95
                    ),
                    displayName = subDisplayName
                )
                if (!subCanvasBitmap.isRecycled) subCanvasBitmap.recycle()
                if (subUri != null) {
                    if (primaryUri == null) primaryUri = subUri
                    LogBus.i("ImageProcessor", "✅ sub-canvas [$subRow,$subCol] written: $subUri")
                } else {
                    LogBus.w("ImageProcessor", "❌ sub-canvas [$subRow,$subCol] write FAILED")
                }
                processedSubCanvas++
                progress(0.10f + (processedSubCanvas.toFloat() / totalSubCanvas) * 0.85f)
            }
        }
        return primaryUri ?: throw IllegalStateException("multi-PNG 全部 sub-canvas 写入失败")
    }

    companion object {

        /**
         * 解码原始分辨率图像
         */
        fun safeDecodeBitmap(
            context: android.content.Context,
            srcUri: Uri,
            srcW: Int,
            srcH: Int
        ): Bitmap? {
            val resolver = context.contentResolver
            val opts = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            resolver.openInputStream(srcUri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
            val origW = opts.outWidth
            val origH = opts.outHeight
            if (origW <= 0 || origH <= 0) return null

            val decodeOpts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            return resolver.openInputStream(srcUri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        }

        /**
         * 默认的 engineProvider
         *
         * 2026-08-18 兼容策略（ONNX 后端恢复）：
         * 1. `ncnn:xxx/yyy/file` → NCNN 原生（libreascale_ncnn.so）
         *    modelDir = "ncnn/xxx/yyy"，paramName = "file.param"
         * 2. `*.param` 文件路径 → NCNN 原生（用户导入 ncnn 模型）
         * 3. `*.onnx` 文件路径 → OnnxEngine（用户导入 ONNX 模型，ORT 自动探测）
         * 4. `asset:models/` 前缀 → 内置 ONNX 资产缺失，显式报错
         * 5. 其它 → 抛异常
         */
        fun defaultEngineProvider(
            context: Context,
            profile: EngineProfile,
            paramsProvider: () -> io.reascale.app.data.ModelParameters = { io.reascale.app.data.ModelParameters() }
        ): UpscaleEngine {
            val uri = profile.modelUri

            // 1) NCNN 原生路径
            if (uri.startsWith("ncnn:")) {
                val rest = uri.removePrefix("ncnn:")  // realcugan/models-se/up2x-no-denoise
                val lastSlash = rest.lastIndexOf('/')
                val modelDir = if (lastSlash >= 0) "ncnn/" + rest.substring(0, lastSlash) else "ncnn"
                val baseName = if (lastSlash >= 0) rest.substring(lastSlash + 1) else rest
                val paramName = "$baseName.param"
                try {
                    val engine = NcnnEngine.create(
                        profile = profile,
                        context = context,
                        modelDir = modelDir,
                        paramName = paramName,
                        scale = profile.capabilities.baseScale,
                        paramsProvider = paramsProvider
                    )
                    LogBus.i("ImageProcessor", "🟢 使用 NCNN 原生推理: ${profile.id} ($modelDir/$paramName)")
                    return engine
                } catch (t: Throwable) {
                    LogBus.e("ImageProcessor", "🔴 NCNN 加载失败: ${profile.id}", t)
                    throw IllegalStateException("NCNN 引擎加载失败: ${t.message}", t)
                }
            }

            // [FIX 2026-08-16] 用户导入模型：modelUri = 内部文件绝对路径（.param）
            if (uri.endsWith(".param") || uri.endsWith(".bin")) {
                val paramFile = java.io.File(uri)
                if (paramFile.exists() && uri.endsWith(".param")) {
                    val binFile = java.io.File(uri.replace(".param", ".bin"))
                    if (binFile.exists()) {
                        val engine = NcnnEngine.create(
                            profile = profile,
                            context = context,
                            modelDir = "",
                            paramName = paramFile.name,
                            scale = profile.capabilities.baseScale,
                            paramsProvider = paramsProvider,
                            fileParamPath = paramFile.absolutePath,
                            fileBinPath = binFile.absolutePath
                        )
                        LogBus.i("ImageProcessor", "🟢 使用导入的 NCNN 模型: ${profile.id} (${paramFile.name})")
                        return engine
                    }
                }
                throw IllegalStateException("导入的模型文件不存在: $uri")
            }

            // [FIX 2026-08-18] 用户导入 ONNX 模型：modelUri = 内部文件绝对路径（.onnx）
            // OnnxEngine 自动探测尺寸/语义（scale、残差、输入域），无需档案元数据准确
            if (uri.endsWith(".onnx")) {
                val onnxFile = java.io.File(uri)
                if (!onnxFile.exists()) {
                    throw IllegalStateException("导入的模型文件不存在: $uri")
                }
                try {
                    val engine = OnnxEngine.create(
                        profile = profile,
                        context = context,
                        modelFilePath = onnxFile.absolutePath,
                        paramsProvider = paramsProvider
                    )
                    LogBus.i("ImageProcessor", "🟢 使用导入的 ONNX 模型: ${profile.id} (${onnxFile.name})")
                    return engine
                } catch (t: Throwable) {
                    LogBus.e("ImageProcessor", "🔴 ONNX 加载失败: ${profile.id}", t)
                    throw IllegalStateException("ONNX 引擎加载失败: ${t.message}", t)
                }
            }

            // 2) 旧 asset:models/ 路径：内置 ONNX 资产不存在（GFPGAN 待补），显式报错
            if (uri.startsWith("asset:models/")) {
                LogBus.e("ImageProcessor", "🔴 内置 ONNX 资产缺失: ${profile.id} (uri=$uri)")
                throw IllegalStateException("内置模型文件缺失: $uri")
            }

            // 3) 其它路径
            LogBus.e("ImageProcessor", "🔴 未知模型 URI: ${profile.id} (uri=$uri)")
            throw IllegalStateException("不支持的模型路径: $uri")
        }
    }
}