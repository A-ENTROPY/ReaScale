package io.reascale.app.core.engine

import android.content.res.AssetManager
import android.graphics.Bitmap
import io.reascale.app.debug.LogBus

/**
 * ReascaleNcnn — 自己实现的 ncnn Vulkan JNI 桥接
 *
 * 对应 libreascale_ncnn.so（RegisterNatives 注册）
 * 包名 + 类名必须与 JNI_OnLoad 注册的类名一致
 *
 * [P0-FIX 2026-12-05] 本类的职责之一是"别让 native 失败被静默吞掉"：
 * - so 加载失败 → 明确提示（不再是裸 UnsatisfiedLinkError）
 * - nativeCreate 返回 0（C++ new/bad_alloc/Vulkan 初始化失败）→ 立即抛异常，不拿空句柄继续用
 * - nativeProcess 返回 false（显存/内存不足、被系统回收、tile 推理失败）→ 抛可读异常，
 *   让上层 task 标 FAILED，而不是把半成品/全黑图当成功返回
 */
class ReascaleNcnn {

    companion object {
        private const val TAG = "ReascaleNcnn"
        private const val LIB_NAME = "reascale_ncnn"

        /**
         * [P0-FIX 2026-12-05] so 加载失败原因（null = 加载成功）
         *
         * 旧实现把 System.loadLibrary 直接写在 init 里：加载失败会让类初始化抛
         * ExceptionInInitializerError / UnsatisfiedLinkError，调用方只能看到
         * "couldn't find \"libreascale_ncnn.so\"" 这种原始栈，不知道是 ABI 缺失还是没打包。
         * 现在捕获并保存，公共入口统一抛带可读原因的 IllegalStateException。
         */
        @Volatile
        private var libraryLoadError: Throwable? = null

        init {
            try {
                System.loadLibrary(LIB_NAME)
            } catch (t: Throwable) {
                libraryLoadError = t
                LogBus.e(
                    TAG,
                    "System.loadLibrary(\"$LIB_NAME\") 失败：" +
                        "libreascale_ncnn.so 未打进 APK 或 ABI 不匹配（检查 jniLibs / abiFilters）",
                    t
                )
            }
        }

        /** [P0-FIX] 库未加载成功时给出明确提示，而不是让调用点撞 UnsatisfiedLinkError */
        private fun requireLibraryLoaded() {
            libraryLoadError?.let { cause ->
                throw IllegalStateException(
                    "native 库 libreascale_ncnn.so 加载失败" +
                        "（so 缺失或 ABI 不匹配，请检查 lib/<abi>/ 是否打包）: ${cause.message}",
                    cause
                )
            }
        }
    }

    /**
     * C++ 推理进度回调（每完成一个 tile 回调一次，0..1）
     * [FIX 2026-08-17] tile 级实时进度，替代原先"一段段跳"
     */
    interface NcnnProgressListener {
        fun onProgress(p: Float)
    }

    // 原生句柄（0 = 未创建/已释放；[P0-FIX] 任何 native 调用前必须非 0）
    private var nativeHandle: Long = 0

    // ── JNI 接口（签名与 C++ gMethods 完全对齐）──

    /** gpuid: -1=CPU, >=0=GPU, ttaMode: true=启用, numThreads: >0 */
    private external fun nativeCreate(gpuid: Int, numThreads: Int, ttaMode: Boolean): Long
    /** [PERF 2026-08-29] 查询设备 GPU 数量（>0 表示可用 Vulkan） */
    private external fun nativeGpuCount(): Int
    /** 从 assets 加载 .param + ByteArray 加载 .bin */
    private external fun nativeLoadFromAssets(
        handle: Long,
        assetManager: AssetManager,
        paramPath: String,
        binData: ByteArray
    ): Boolean
    /** 从文件系统加载 .param + .bin（用户导入模型） */
    private external fun nativeLoadFromFile(
        handle: Long,
        paramPath: String,
        binPath: String
    ): Boolean
    /** 推理（listener 可为 null；每完成一个 tile 回调 onProgress(done/total)） */
    private external fun nativeProcess(
        handle: Long,
        input: Bitmap,
        output: Bitmap,
        scale: Int,
        noise: Int,
        tileSize: Int,
        prepadding: Int,
        listener: NcnnProgressListener?
    ): Boolean
    private external fun nativeSetScale(handle: Long, scale: Int)
    private external fun nativeSetTileSize(handle: Long, tile: Int)
    private external fun nativeGetTileSize(handle: Long): Int
    private external fun nativeSetPrepadding(handle: Long, pad: Int)
    private external fun nativeSetNumThreads(handle: Long, threads: Int)
    private external fun nativeDestroy(handle: Long)

    // ── 公开 API ──

    /** [PERF 2026-08-29] 设备可用 GPU 数（0 = 无 Vulkan，用 CPU） */
    fun gpuCount(): Int = runCatching {
        requireLibraryLoaded()
        nativeGpuCount()
    }.getOrDefault(0)

    /**
     * 创建 native 会话。
     *
     * [P0-FIX 2026-12-05] handle == 0（C++ new 失败 / bad_alloc / Vulkan 初始化异常）必须立刻失败：
     * 旧实现把 0 存进 nativeHandle 继续调用，之后所有 native 调用都拿空指针办事
     * → 要么静默返回 false（用户看到"处理失败"但无原因），要么在 native 里踩空崩溃。
     */
    fun init(gpuid: Int = -1, ttaMode: Boolean = false, numThreads: Int = 4) {
        requireLibraryLoaded()
        // 重复 init 先释放旧会话（ncnn::Net + Vulkan 资源很重，泄漏会 OOM）
        release()
        val handle: Long = try {
            nativeCreate(gpuid, numThreads, ttaMode)
        } catch (t: Throwable) {
            // native 侧已 try/catch 收敛，这里只兜 so 卸载/句柄失效等边角情况
            LogBus.e(TAG, "nativeCreate 抛异常: gpuid=$gpuid, threads=$numThreads", t)
            throw IllegalStateException(
                "native 会话创建异常（gpuid=$gpuid, threads=$numThreads）: ${t.message}",
                t
            )
        }
        if (handle == 0L) {
            LogBus.e(TAG, "nativeCreate 返回 0（会话创建失败）: gpuid=$gpuid, threads=$numThreads")
            throw IllegalStateException(
                "native 会话创建失败（nativeCreate 返回 0）：gpuid=$gpuid, threads=$numThreads。" +
                    "通常是内存/显存不足，或 Vulkan 设备初始化失败"
            )
        }
        nativeHandle = handle
        LogBus.i(TAG, "native 会话创建成功: handle=$handle, gpuid=$gpuid, threads=$numThreads")
    }

    fun loadFromAssets(assetManager: AssetManager, paramPath: String, binData: ByteArray): Boolean {
        requireLibraryLoaded()
        if (nativeHandle == 0L) {
            // [P0-FIX] 不再拿 0 句柄去调 native（旧实现由 C++ 早退 false，调用方看不出是"没初始化"）
            LogBus.e(TAG, "loadFromAssets 被调用，但 native 会话未创建: $paramPath")
            return false
        }
        val ok = nativeLoadFromAssets(nativeHandle, assetManager, paramPath, binData)
        if (!ok) {
            LogBus.e(TAG, "loadFromAssets 失败: $paramPath（C++ 层 ReaScaleNcnn 日志有详细原因）")
        }
        return ok
    }

    /** 从文件系统加载模型（用户导入的 ncnn 模型） */
    fun loadFromFile(paramPath: String, binPath: String): Boolean {
        requireLibraryLoaded()
        if (nativeHandle == 0L) {
            LogBus.e(TAG, "loadFromFile 被调用，但 native 会话未创建: $paramPath")
            return false
        }
        val ok = nativeLoadFromFile(nativeHandle, paramPath, binPath)
        if (!ok) {
            LogBus.e(TAG, "loadFromFile 失败: $paramPath（C++ 层 ReaScaleNcnn 日志有详细原因）")
        }
        return ok
    }

    fun process(
        input: Bitmap,
        scale: Int,
        noise: Int = -1,
        tileSize: Int = 0,
        prepadding: Int = 0,
        onProgress: ((Float) -> Unit)? = null
    ): Bitmap {
        requireLibraryLoaded()
        // [P0-FIX 2026-12-05] 会话未创建 → 立即给出可读原因（旧实现传 0 句柄，最后只有一句
        // "ncnn process 失败"，无法区分"没 init"和"推理 OOM"）
        check(nativeHandle != 0L) {
            "native 会话未初始化（nativeHandle=0），请先调用 init()"
        }
        // [FIX 2026-08-09] 必须先同步 native 的 s->scale，否则 native 尺寸校验
        // 用默认值 2 去比对实际输出（如 4x），返回 false → "ncnn process 失败"
        setScale(scale)
        val outW = (input.width * scale).coerceAtLeast(1)
        val outH = (input.height * scale).coerceAtLeast(1)
        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val listener = if (onProgress != null) {
            object : NcnnProgressListener {
                override fun onProgress(p: Float) { onProgress(p) }
            }
        } else null
        val ok = try {
            nativeProcess(nativeHandle, input, output, scale, noise, tileSize, prepadding, listener)
        } catch (t: Throwable) {
            LogBus.e(TAG, "nativeProcess 抛异常: in=${input.width}x${input.height}, scale=$scale", t)
            throw IllegalStateException(
                "native 推理异常（in=${input.width}x${input.height}, scale=$scale）: ${t.message}",
                t
            )
        }
        if (!ok) {
            // [P0-FIX 2026-12-05] 失败必须抛，不能静默返回：上层 NcnnEngine 会 close 引擎并重抛，
            // 任务标 FAILED（旧实现只有一句 "ncnn process 失败"，线上看不出是显存不足）
            val reason = "native 推理失败（可能是显存/内存不足或被系统回收）: " +
                "in=${input.width}x${input.height}, out=${outW}x${outH}, " +
                "scale=$scale, tile=$tileSize, prepad=$prepadding"
            LogBus.e(TAG, reason)
            throw IllegalStateException(reason)
        }
        return output
    }

    fun setScale(scale: Int) = nativeSetScale(nativeHandle, scale)
    fun setTileSize(tile: Int) = nativeSetTileSize(nativeHandle, tile)
    fun getTileSize(): Int = nativeGetTileSize(nativeHandle)
    fun setPrepadding(pad: Int) = nativeSetPrepadding(nativeHandle, pad)
    fun setNumThreads(threads: Int) = nativeSetNumThreads(nativeHandle, threads)

    fun release() {
        val h = nativeHandle
        // 先清句柄再调 native：即使 nativeDestroy 出问题也不会重复释放同一句柄
        nativeHandle = 0
        if (h == 0L) return
        try {
            nativeDestroy(h)
        } catch (t: Throwable) {
            // 释放路径不抛：调用方（含 close/异常清理）不该被清理失败二次打断
            LogBus.w(TAG, "nativeDestroy($h) 异常（已忽略）: ${t.message}")
        }
    }
}
