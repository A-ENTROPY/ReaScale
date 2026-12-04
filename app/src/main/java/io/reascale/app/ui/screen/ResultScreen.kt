package io.reascale.app.ui.screen

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.reascale.app.data.ImageJob
import io.reascale.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 处理结果 · 前后对比页
 *
 * [P0 2026-12-05] 评审团一致认定的 P0：用户处理完一张图以后，
 * 原来只能点队列卡片跳系统看图器看成品，**没有任何地方能看"原图 vs 成品"的对比**，
 * 放大效果（ReaScale 的核心价值）完全不可见。
 *
 * 本页提供：
 * 1. 全屏可拖拽的前后对比滑杆（自研，无第三方依赖）：左原图 / 右成品
 * 2. 底部尺寸信息条：原图 1080×1920 → 放大 4× → 成品 4320×7680
 * 3. 分享 / 系统看图器 / 完成 三个出口
 *
 * 入口：QueueScreen 已完成卡片的"查看对比"（→ ReaScaleApp 的 result/{jobId} 路由）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultScreen(
    job: ImageJob,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val hasOutput = job.outputUri.isNotBlank()
    val scale = job.upscalePlan.targetScale

    // [P0 2026-12-05] 滑杆位置：默认居中；rememberSaveable 保证转屏/分屏重建后不弹回中间
    // （Float 是 Bundle 原生支持类型，无需自定义 Saver）
    var fraction by rememberSaveable { mutableStateOf(0.5f) }

    // [P0 2026-12-05] 尺寸只在 IO 线程读文件头（inJustDecodeBounds，不解码像素）：
    // 原图尺寸优先用入队时 probe 回填的 sourceWidth/Height，缺失才真去读文件。
    val sourceDims by produceState(
        ImageDims(job.sourceWidth, job.sourceHeight),
        job.id,
        job.sourceUri
    ) {
        if (!value.valid) value = readImageBounds(context, job.sourceUri)
    }
    val outputDims by produceState(
        ImageDims(0, 0),
        job.id,
        job.outputUri
    ) {
        value = readImageBounds(context, job.outputUri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("对比结果") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
        ) {
            // ===== 图片区：占满剩余高度（深色底突出成品） =====
            if (hasOutput) {
                BeforeAfterView(
                    job = job,
                    fraction = fraction,
                    onFractionChange = { fraction = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else {
                EmptyOutput(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }

            // ===== 底部信息条（尺寸 / 倍率） =====
            ResultInfoBar(job = job, source = sourceDims, output = outputDims, scale = scale)

            // ===== 操作区 =====
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = { shareOutput(context, job.outputUri) },
                    enabled = hasOutput,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("分享", style = MaterialTheme.typography.labelLarge)
                }
                FilledTonalButton(
                    onClick = { openOutput(context, job.outputUri) },
                    enabled = hasOutput,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("打开", style = MaterialTheme.typography.labelLarge)
                }
                Button(
                    onClick = onBack,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("完成", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * 前后对比滑杆（自研实现，不引入第三方库）。
 *
 * 图层顺序（Box 后画的在上）：
 * 1. 底层：成品 outputUri 铺满
 * 2. 上层：原图 sourceUri，用 clipToBounds 只露出左侧 fraction（0..1）
 * 3. 分割竖线 + 44dp 圆形手柄 + 左右标签
 *
 * 手势：
 * - 水平拖动改 fraction
 * - 点按直接跳到点击位置（detectTapGestures 与 drag 分属两个 pointerInput，互不抢事件）
 *
 * 关键对齐点：上层原图必须用 requiredWidth/requiredHeight 固定成"跟底层一样大"，
 * 否则 Clip 容器宽度只有 fraction 宽时，ContentScale.Fit 会按窄容器重新缩放原图，
 * 两张图取景错位（看起来像放大前后位置偏了）——这是这类滑杆最容易踩的坑。
 */
@Composable
private fun BeforeAfterView(
    job: ImageJob,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sourceModel = remember(job.sourceUri) {
        job.sourceUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
    }
    val outputModel = remember(job.outputUri) {
        job.outputUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
    }
    // 手势回调不会随重组重启（pointerInput key = Unit），必须拿"最新"的 fraction，
    // 否则第二次拖动会从第一次按下时的旧值开始（跳变）
    val latestFraction by rememberUpdatedState(fraction)
    val scale = job.upscalePlan.targetScale

    BoxWithConstraints(
        modifier = modifier
            .background(Color.Black)
            // [P0 2026-12-05] 点哪里跳哪里
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width
                    if (w > 0) onFractionChange((offset.x / w).coerceIn(0f, 1f))
                }
            }
            // [P0 2026-12-05] 水平拖动滑杆
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    val w = size.width
                    if (w > 0) {
                        onFractionChange((latestFraction + dragAmount / w).coerceIn(0f, 1f))
                    }
                }
            }
    ) {
        val fullW = maxWidth
        val fullH = maxHeight

        // ---- 1) 底层：成品 ----
        CompareImage(
            model = outputModel,
            contentDescription = "成品（AI 放大）",
            modifier = Modifier.fillMaxSize()
        )

        // ---- 2) 上层：原图，只显示左侧 fraction ----
        Box(
            modifier = Modifier
                .width(fullW * fraction)
                .fillMaxHeight()
                .clipToBounds()
        ) {
            CompareImage(
                model = sourceModel,
                contentDescription = "原图",
                modifier = Modifier
                    .requiredWidth(fullW)
                    .requiredHeight(fullH)
            )
        }

        // ---- 3) 分割竖线 ----
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = fullW * fraction - 1.dp)
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.9f))
            )
        }

        // ---- 4) 44dp 圆形手柄（白底 + 阴影 + 品牌色描边） ----
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(
                    x = fullW * fraction - HandleSize / 2,
                    y = (fullH - HandleSize) / 2
                )
                .size(HandleSize)
                .shadow(6.dp, CircleShape)
                .background(Color.White, CircleShape)
                .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            // 用两根小竖条当"拖动"提示（不依赖图标资源，避免缺图标的机型显示空白）
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(2) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(14.dp)
                            .background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                RoundedCornerShape(1.dp)
                            )
                    )
                }
            }
        }

        // ---- 5) 两侧标签 ----
        CompareChip(
            text = "原图",
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(Spacing.sm)
        )
        CompareChip(
            text = if (scale > 1) "AI 放大 ${scale}×" else "AI 放大",
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(Spacing.sm)
        )
    }
}

/** 单层图片：加载失败时给占位图标（不让整块变纯黑让人以为页面崩了） */
@Composable
private fun CompareImage(
    model: Any?,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    var failed by remember(model) { mutableStateOf(false) }
    Box(modifier = modifier.background(Color.Black)) {
        if (!failed) {
            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                onError = { failed = true }
            )
        }
        if (failed) {
            Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp)
            )
        }
    }
}

/** 半透明黑底白字的对比标签 */
@Composable
private fun CompareChip(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(percent = 50),
        color = Color.Black.copy(alpha = 0.55f)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White
        )
    }
}

/** 成品缺失（老任务 / 文件被清理）的空态 */
@Composable
private fun EmptyOutput(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(52.dp)
            )
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = "成品不可用",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = "该任务没有可展示的输出文件，可能已被清理",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * 底部信息条：「原图 1080×1920 → 放大 4× → 成品 4320×7680」
 * 任一端读不到尺寸就退化成只显示倍率（不显示 "0×0" 这种噪音）。
 */
@Composable
private fun ResultInfoBar(
    job: ImageJob,
    source: ImageDims,
    output: ImageDims,
    scale: Int,
) {
    val srcText = if (source.valid) "${source.width}×${source.height}" else ""
    val outText = if (output.valid) "${output.width}×${output.height}" else ""
    val summary = when {
        srcText.isNotEmpty() && outText.isNotEmpty() ->
            "原图 $srcText → 放大 ${scale}× → 成品 $outText"
        outText.isNotEmpty() -> "放大 ${scale}× → 成品 $outText"
        srcText.isNotEmpty() -> "原图 $srcText → 放大 ${scale}×"
        else -> "放大 ${scale}×"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = Spacing.sm)
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(Spacing.xxs))
        Text(
            text = job.sourceDisplayName.ifBlank { "未命名图片" },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/* ============================ 系统交互（分享 / 看图器） ============================ */

/**
 * 分享成品。用 EXTRA_STREAM + clipData 双写：
 * 部分 ROM（MIUI/ColorOS）只认 clipData 的临时读授权，只给 EXTRA_STREAM 会分享出空文件。
 */
private fun shareOutput(context: Context, uriString: String) {
    if (uriString.isBlank()) {
        toast(context, "成品不可用，无法分享")
        return
    }
    try {
        val uri = Uri.parse(uriString)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "分享成品"))
    } catch (t: Throwable) {
        toast(context, "分享失败：${t.message ?: "未知错误"}")
    }
}

/** 交给系统看图器/相册打开成品 */
private fun openOutput(context: Context, uriString: String) {
    if (uriString.isBlank()) {
        toast(context, "成品不可用，无法打开")
        return
    }
    try {
        val uri = Uri.parse(uriString)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/*")
            clipData = ClipData.newRawUri("image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(view)
    } catch (_: ActivityNotFoundException) {
        toast(context, "没有可打开图片的应用，可到相册查看")
    } catch (_: SecurityException) {
        toast(context, "无法读取成品文件，可到相册查看")
    } catch (t: Throwable) {
        toast(context, "打开失败：${t.message ?: "未知错误"}")
    }
}

private fun toast(context: Context, message: String) {
    runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
}

/* ============================ 尺寸读取 ============================ */

/** 图片尺寸（宽/高 <= 0 视为读取失败） */
private data class ImageDims(val width: Int, val height: Int) {
    val valid: Boolean get() = width > 0 && height > 0
}

/**
 * 只读文件头拿宽高（inJustDecodeBounds，不分配像素内存）。
 * 大图（4320×7680）也能瞬间返回；HEIC/AVIF/JXL 等平台解不了的格式返回 (0,0)。
 */
private suspend fun readImageBounds(context: Context, uriString: String): ImageDims =
    withContext(Dispatchers.IO) {
        if (uriString.isBlank()) return@withContext ImageDims(0, 0)
        runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
            ImageDims(options.outWidth, options.outHeight)
        }.getOrDefault(ImageDims(0, 0))
    }

/** 滑杆圆形手柄直径（§30.5 间距体系：44dp = 舒适触控目标） */
private val HandleSize = 44.dp
