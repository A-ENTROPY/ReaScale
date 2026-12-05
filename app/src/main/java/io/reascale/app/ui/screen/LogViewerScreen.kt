package io.reascale.app.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.reascale.app.core.diagnostics.CrashReporter
import io.reascale.app.debug.LogBus
import io.reascale.app.ui.components.AppDivider
import io.reascale.app.ui.components.ReaScaleCard
import io.reascale.app.ui.components.warningColor
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 调试日志查看器。
 *
 * [DS 2026-12-05] 无障碍与可读性整改：
 * 1. emoji（📋 / 📭）冒充图标 → Material 图标
 * 2. 硬编码 `.sp`（10/11sp）与裸 hex 色（#F59E0B / #EF4444）→ 语义色 + 字体令牌
 *    （原 WARN 色在浅色主题下对白底仅 2.15:1，远低于 WCAG AA 的 4.5:1）
 * 3. 固定列宽 width(86/14/110.dp) 在系统字体放大到 2.0 时必然截断
 *    → 改为「首行 元信息 + 次行 消息」两行自适应布局，不再按像素切列
 * 4. 复制原先只有长按一条手势路径（TalkBack 不可达）
 *    → 每行追加一个可聚焦的"复制"图标按钮，同时保留长按
 *
 * 功能与数据层未改动：仍是 LogBus.entries 的倒序展示 + 顶部复制/分享/清空。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogViewerScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entries by LogBus.entries.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    // [2026-12-06] 已落盘的崩溃报告份数（进入页面时读一次，避免每帧扫目录）
    val crashCount = remember(ctx) { CrashReporter.count(ctx) }

    // 倒序展示：最新在顶部
    val reversed by remember(entries) {
        derivedStateOf { entries.reversed() }
    }

    // 自动滚动到顶（最新的）—— 仅当用户仍停留在顶部附近时
    // [FIX] 原实现无条件 animateScrollToItem(0)：用户翻看历史日志时每次新日志都被拉回顶部
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty() && listState.firstVisibleItemIndex <= 1) {
            listState.scrollToItem(0)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("调试日志", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${entries.size} 条 · ${if (LogBus.sinkFilePath() != null) "已落盘" else "内存"}" +
                                if (crashCount > 0) " · 崩溃报告 $crashCount" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    // [2026-12-06] 崩溃报告：把落盘的未捕获异常（含崩溃前最后一段日志）
                    // 一键复制给开发者。此前线上崩溃全盲（只有 logcat）。
                    IconButton(onClick = {
                        val text = CrashReporter.snapshot(ctx)
                        copyToClipboard(ctx, text, "崩溃报告")
                        Toast.makeText(
                            ctx,
                            if (crashCount > 0) "已复制 $crashCount 份崩溃报告" else "没有崩溃报告",
                            Toast.LENGTH_SHORT
                        ).show()
                    }) {
                        Icon(
                            Icons.Outlined.BugReport,
                            contentDescription = "复制崩溃报告",
                            tint = if (crashCount > 0) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        val text = LogBus.snapshotText()
                        copyToClipboard(ctx, text, "调试日志全部内容")
                        Toast.makeText(ctx, "已复制 ${text.length} 字符到剪贴板", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "复制全部")
                    }
                    IconButton(onClick = {
                        val text = LogBus.snapshotText()
                        shareText(ctx, text)
                    }) {
                        Icon(Icons.Outlined.Share, contentDescription = "分享")
                    }
                    IconButton(onClick = {
                        LogBus.clear()
                        Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "清空")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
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
            // 操作提示卡（emoji → 图标）
            ReaScaleCard(
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(Sizes.IconRegular)
                    )
                    Spacer(Modifier.size(Spacing.sm))
                    Text(
                        "把这里的内容复制后发给开发者",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    "点右上角复制全部，或点单条右侧的复制按钮。路径：" +
                        (LogBus.sinkFilePath() ?: "（未落盘）"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            if (reversed.isEmpty()) {
                // 空态：图标 + 一句价值 + 说明（原来是 48sp 的 📭 emoji）
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Outlined.Terminal,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Sizes.IconLarge)
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Text(
                        "暂无日志",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "选一张图并开始放大，日志会实时显示在这里",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    // [FIX] key 改用索引：原 ts*31+hashCode 会碰撞（同毫秒多条相同消息）
                    // LogBus 是 FIFO 只增列表，索引在列表生命周期内稳定
                    itemsIndexed(reversed) { index, entry ->
                        LogRow(
                            entry = entry,
                            onLongClick = {
                                copyEntry(ctx, entry)
                            },
                            onCopyClick = {
                                copyEntry(ctx, entry)
                            }
                        )
                        if (index < reversed.lastIndex) AppDivider()
                    }
                }
            }
        }
    }
}

/** 复制单条日志（长按与显式按钮共用）。 */
private fun copyEntry(ctx: Context, entry: LogBus.Entry) {
    val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.ts))
    val text = "$ts ${entry.level.tag}/${entry.tag}: ${entry.message}"
    copyToClipboard(ctx, text, "单条日志")
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

/**
 * 单条日志：两行自适应布局。
 *
 * 第一行（元信息）：时间 · 等级 · tag —— 用 weight 分配，不写死像素宽度，
 *   因此 fontScale 放大后只会换行/省略，不会横向溢出截断。
 * 第二行：消息正文（占满整行，等宽字体便于对齐堆栈）。
 */
@Composable
private fun LogRow(
    entry: LogBus.Entry,
    onLongClick: () -> Unit,
    onCopyClick: () -> Unit,
) {
    // 等级色：走语义色（原裸 hex 在浅色主题下对比度不足）
    val levelColor = when (entry.level) {
        LogBus.Level.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
        LogBus.Level.INFO -> MaterialTheme.colorScheme.onSurface
        LogBus.Level.WARN -> warningColor()
        LogBus.Level.ERROR -> MaterialTheme.colorScheme.error
    }
    val ts = remember(entry.ts) {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.ts))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(entry.ts, entry.message) {
                detectTapGestures(onLongPress = { onLongClick() })
            }
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs + Spacing.xxs),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = ts,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = entry.level.tag,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = levelColor
                )
                Text(
                    text = entry.tag,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = levelColor
            )
        }
        // 显式复制按钮：给 TalkBack / 不便长按的用户一条可达路径
        IconButton(onClick = onCopyClick) {
            Icon(
                Icons.Outlined.ContentCopy,
                contentDescription = "复制这条日志",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Sizes.IconSmall)
            )
        }
    }
}

private fun copyToClipboard(ctx: Context, text: String, label: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun shareText(ctx: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(intent, "分享日志").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
}
