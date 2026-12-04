package io.reascale.app.ui.screen

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.data.ImageJob
import io.reascale.app.data.JobStatus
import io.reascale.app.ui.components.AppDivider
import io.reascale.app.ui.components.AppProgressBar
import io.reascale.app.ui.components.EmptyState
import io.reascale.app.ui.components.JobStatusPill
import io.reascale.app.ui.components.ReaScaleCard
import io.reascale.app.ui.components.SectionHeader
import io.reascale.app.ui.components.StatusPill
import io.reascale.app.ui.components.successColor
import io.reascale.app.ui.theme.ReaScaleMotion
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/** [PERF 2026-08-26] 单次遍历分组结果 */
private class JobGroups(
    val running: List<ImageJob>,
    val pending: List<ImageJob>,
    val done: List<ImageJob>,
    val failed: List<ImageJob>
)


/**
 * 队列页（§30.8.6）
 *
 * UI 一对一实现：
 * 1. "+ 新建批处理" → 调 onPickImages 触发 PhotoPicker
 * 2. "全部暂停" / "全部开始" → 切换 QueueRunner.isRunning
 * 3. "清空已完成" → QueueManager.clearFinished
 * 4. 单图"停止"按钮 → QueueManager.cancel(id)
 * 5. 真实 jobs StateFlow 驱动（运行/等待/完成/失败四态分组）
 * 6. [P0 2026-12-05] 已完成卡片点击 → onOpenResult(jobId) 进入应用内「前后对比页」
 *    （原先跳系统看图器，用户看不到"放大前后"的差异，等于白做）
 *
 * [DS 2026-12-05] 设计系统迁移（本轮）：
 * 7. 手搓 Card(...) 全替换为 components.ReaScaleCard
 * 8. "颜色圆点 / emoji / 纯文字"状态 → components.JobStatusPill（颜色 + 文案双表达）
 * 9. 私有 SectionHeader(title, count) → components.SectionHeader（数量走 subtitle）
 * 10. emoji 图标（📥 ✓ 等）→ Material Icons；进度条 → AppProgressBar；分隔线 → AppDivider
 * 业务逻辑、进度分母、二次确认、点击进对比页全部保持原样。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    jobs: kotlinx.coroutines.flow.StateFlow<List<ImageJob>>,
    onPickImages: () -> Unit,
    // [P0 2026-12-05] 打开处理结果对比页（由 ReaScaleApp 传入 navigate("result/{jobId}")）
    onOpenResult: (String) -> Unit = {}
) {
    val list by jobs.collectAsStateWithLifecycle()
    val app = ReaScaleApp.get()
    val scope = rememberCoroutineScope()
    // [P1-5 2026-12-05] "清空队列"不可撤销：先弹二次确认，确认后才真正 clearAll
    var showClearAllConfirm by remember { mutableStateOf(false) }

    // [PERF 2026-08-26] 单次遍历分组（旧实现 4 次全量 filter，万张时每次发射 4×N）
    val groups = remember(list) {
        val running = mutableListOf<ImageJob>()
        val pending = mutableListOf<ImageJob>()
        val done = mutableListOf<ImageJob>()
        val failed = mutableListOf<ImageJob>()
        for (j in list) {
            when (j.status) {
                JobStatus.RUNNING -> running.add(j)
                JobStatus.PENDING -> pending.add(j)
                JobStatus.COMPLETED -> done.add(j)
                else -> failed.add(j)
            }
        }
        JobGroups(running, pending, done, failed)
    }
    val running = groups.running
    val pending = groups.pending
    val done = groups.done
    val failed = groups.failed
    val isRunnerRunning by app.queueRunner.isRunning.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.queue_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                actions = {
                    IconButton(onClick = onPickImages) {
                        Icon(
                            Icons.Outlined.Add,
                            // [DS 2026-12-05] 原来直接拿 queue_new（"+ 新建批处理"，带 + 号）当读屏文案
                            contentDescription = "新建批处理"
                        )
                    }
                }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { inner ->
        if (list.isEmpty()) {
            // [DS 2026-12-05] 私有 EmptyQueue（emoji 📥 + 三行文字 + 按钮）→ 统一 EmptyState
            // 按钮语义不变：仍然触发 onPickImages
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .padding(horizontal = Spacing.md),
                contentAlignment = Alignment.Center
            ) {
                EmptyState(
                    icon = Icons.Outlined.Inbox,
                    title = stringResource(R.string.queue_empty),
                    description = stringResource(R.string.queue_empty_subtitle),
                    actionLabel = "新建批处理",
                    onAction = onPickImages
                )
            }
            return@Scaffold
        }

        // [UX-FIX 2026-08-29] 快速定位滚动条（数千上万张队列快速滑动/定位）
        val listState = rememberLazyListState()
        Box(modifier = Modifier.fillMaxSize().padding(inner)) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                contentPadding = PaddingValues(vertical = Spacing.md)
            ) {
            item {
                // [P1-4 2026-12-05] 进度分母排除"已取消"（含 RETRY_WAIT 视为会跑）：
                // 原来用 list.size 当分母，取消项永远完不成 → 进度卡死在 100% 以下
                val counted = list.count {
                    it.status == JobStatus.COMPLETED || it.status == JobStatus.FAILED ||
                        it.status == JobStatus.RETRY_WAIT || it.status == JobStatus.RUNNING ||
                        it.status == JobStatus.PENDING
                }
                QueueSummaryCard(
                    total = counted,
                    running = running.size,
                    pending = pending.size,
                    done = done.size
                )
            }

            // [UX-FIX 2026-08-30] 操作按钮移到列表顶部：数千张队列无需滚到底部操作
            item {
                GlobalActions(
                    canPause = isRunnerRunning,
                    canStart = !isRunnerRunning && pending.isNotEmpty(),
                    onPause = {
                        app.setProcessingEnabled(false)
                        scope.launch { app.queueRunner.pause() }
                    },
                    onStart = {
                        app.setProcessingEnabled(true)
                        app.queueRunner.start()
                    },
                    onClear = { scope.launch { app.queueManager.clearFinished() } },
                    // [P1-5 2026-12-05] 不再直接清空：先弹二次确认
                    onClearAll = { showClearAllConfirm = true }
                )
            }

            if (running.isNotEmpty()) {
                // [DS 2026-12-05] 数量从 "(N)" 右对齐文字 → SectionHeader 的 subtitle
                item {
                    SectionHeader(
                        title = stringResource(R.string.queue_running),
                        subtitle = "${running.size} 项"
                    )
                }
                items(running, key = { it.id }) { j ->
                    RunningJobCard(
                        j,
                        onCancel = { id -> app.queueRunner.cancelJob(id) },
                        onRemove = { id -> scope.launch { app.queueManager.remove(id) } }
                    )
                }
            }

            if (pending.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.queue_pending),
                        subtitle = "${pending.size} 项"
                    )
                }
                // [UX-FIX 2026-08-29] 全量渲染：有多少显示多少（LazyColumn 惰性组合，
                // 只布局可见项；万项列表实际成本 = 可见项，与折叠渲染无异）
                items(pending, key = { it.id }) { j ->
                    PendingJobCard(j, onRemove = { id -> scope.launch { app.queueManager.remove(id) } })
                }
            }

            if (done.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.queue_completed),
                        subtitle = "${done.size} 项"
                    )
                }
                items(done, key = { it.id }) { j ->
                    DoneJobCard(
                        j,
                        onOpen = onOpenResult,
                        onRemove = { id -> scope.launch { app.queueManager.remove(id) } }
                    )
                }
            }

            if (failed.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.queue_failed),
                        subtitle = "${failed.size} 项"
                    )
                }
                items(failed, key = { it.id }) { j ->
                    FailedJobCard(
                        j,
                        onRetry = { id -> scope.launch { app.queueManager.retry(id) } },
                        onRemove = { id -> scope.launch { app.queueManager.remove(id) } }
                    )
                }
            }

            } // LazyColumn end
            // [UX-FIX 2026-08-29] 右侧快速定位滚动条（拖动跳转，支持上万条）
            FastScrollBar(
                listState = listState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(14.dp)
            )
        } // Box end
    }

    // [P1-5 2026-12-05] 清空队列二次确认：红色确认按钮，取消/返回都不动数据
    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("清空全部任务？") },
            text = { Text("将删除队列中 ${list.size} 个任务（含未完成的），此操作不可撤销") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAllConfirm = false
                        scope.launch { app.queueManager.clearAll() }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) { Text("取消") }
            }
        )
    }
}

/**
 * [DS 2026-12-05] 列表项尺寸变化的统一动效（spatial 弹簧，见 ReaScaleMotion）。
 * 仅在既有 item 内部做尺寸过渡，不引入 LazyList 不支持的 UI 动画 API。
 */
private fun Modifier.jobCardAnimation(): Modifier =
    animateContentSize(animationSpec = ReaScaleMotion.spatialDefault<IntSize>())

/**
 * 队列总览卡：总数 / 运行 / 等待 + 总进度
 */
@Composable
private fun QueueSummaryCard(total: Int, running: Int, pending: Int, done: Int) {
    // [DS 2026-12-05] 手搓 Card → ReaScaleCard（内边距同为 Spacing.md）
    ReaScaleCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "总进度",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "$done / $total",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            // [DS 2026-12-05] 手搓 Surface(primaryContainer) 里塞两行小字 → 统一状态胶囊
            // （颜色 + 文案双表达，和列表里的 JobStatusPill 语言一致）
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                StatusPill(
                    text = "运行 $running",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                StatusPill(
                    text = "等待 $pending",
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        // [DS 2026-12-05] 分隔线统一走 AppDivider（不再裸画 1dp Box / HorizontalDivider）
        AppDivider()
        Spacer(Modifier.height(Spacing.sm))
        // [P1-4 2026-12-05] 分母为 0 时进度取 0，否则钳到 0..1（total 已排除取消项）
        val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        AppProgressBar(progress = fraction)
    }
}

/**
 * 运行中任务：状态胶囊 + 实时进度
 */
@Composable
private fun RunningJobCard(j: ImageJob, onCancel: (String) -> Unit, onRemove: (String) -> Unit) {
    ReaScaleCard(modifier = Modifier.jobCardAnimation()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // [DS 2026-12-05] 颜色圆点 → JobStatusPill（"处理中" 文案 + 语义色）
            JobStatusPill(j.status)
            Text(
                text = j.sourceDisplayName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { onCancel(j.id) }) {
                Icon(
                    Icons.Outlined.Stop,
                    contentDescription = "停止",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
            IconButton(onClick = { onRemove(j.id) }) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "移除",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        // [DS 2026-12-05] LinearProgressIndicator + height(4.dp) → AppProgressBar（统一 6dp 高度）
        AppProgressBar(progress = j.progress)
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = "${j.sourceWidth}×${j.sourceHeight} · ${j.upscalePlan.targetScale}× · ${(j.progress * 100).toInt()}%",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 待处理任务
 */
@Composable
private fun PendingJobCard(j: ImageJob, onRemove: (String) -> Unit) {
    ReaScaleCard(modifier = Modifier.jobCardAnimation()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // [DS 2026-12-05] 灰点 + 右侧"等待中"小字 → JobStatusPill（同一信息只表达一次）
            JobStatusPill(j.status)
            Text(
                text = j.sourceDisplayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { onRemove(j.id) }) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "移除",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
        }
    }
}

/**
 * 已完成任务（可点击进入前后对比页）
 */
@Composable
private fun DoneJobCard(j: ImageJob, onOpen: (String) -> Unit, onRemove: (String) -> Unit) {
    // [P0 2026-12-05] 成品可点开：outputUri 为空（老任务/未回填）时不响应点击；
    // id 为空时也无法拼出 result/{jobId} 路由，同样降级为不可点（避免 navigate 抛异常）
    val hasOutput = j.outputUri.isNotBlank() && j.id.isNotBlank()
    // [P0 2026-12-05] 点击进入应用内「前后对比页」（不再跳系统看图器：
    // 看图器只能看到成品，看不到"原图 vs 成品"的放大差异）
    val openResult: () -> Unit = { onOpen(j.id) }
    // [DS 2026-12-05] 手搓 Card + Modifier.clickable → ReaScaleCard(onClick)；
    // 无成品时传 null，卡片退回不可点（与原实现语义完全一致）
    val cardClick: (() -> Unit)? = if (hasOutput) openResult else null
    ReaScaleCard(modifier = Modifier.jobCardAnimation(), onClick = cardClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            JobStatusPill(j.status)
            Text(
                text = j.sourceDisplayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // [P0 2026-12-05] 可点的视觉暗示：有成品 → "查看对比 ›"；无成品 → 完成勾
            if (hasOutput) {
                Text(
                    text = "查看对比",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
                Icon(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(Sizes.IconSmall)
                )
            } else {
                // [DS 2026-12-05] 原来用字符 "✓" 冒充图标 → Material 图标（装饰性，状态已有胶囊表达）
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = null,
                    tint = successColor(),
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
            IconButton(onClick = { onRemove(j.id) }) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "移除",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
        }
    }
}

/**
 * 失败 / 取消 / 重试等待任务
 */
@Composable
private fun FailedJobCard(j: ImageJob, onRetry: (String) -> Unit, onRemove: (String) -> Unit) {
    // [DS 2026-12-05] 保留原视觉：淡 errorContainer 底（容器色由 ReaScaleCard 参数传入，不再手搓 Card）
    ReaScaleCard(
        modifier = Modifier.jobCardAnimation(),
        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // [DS 2026-12-05] 红点 → JobStatusPill（失败/已取消/重试等待 各自有色有字）
            JobStatusPill(j.status)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = j.sourceDisplayName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (j.lastError.isNotBlank()) {
                    Text(
                        text = j.lastError.take(50),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = { onRetry(j.id) }) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = "重试",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
            IconButton(onClick = { onRemove(j.id) }) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "移除",
                    modifier = Modifier.size(Sizes.IconRegular)
                )
            }
        }
    }
}

/**
 * 全局操作：暂停/开始 + 清空已完成 + 清空队列
 */
@Composable
private fun GlobalActions(
    canPause: Boolean,
    canStart: Boolean,
    onPause: () -> Unit,
    onStart: () -> Unit,
    onClear: () -> Unit,
    onClearAll: () -> Unit
) {
    // [DS 2026-12-05] 原来 4 个按钮挤在一行（360dp 上"图标 24dp + 中文标签"必然溢出/换行）；
    // 拆成「运行控制 + 清空已完成」一行、「清空队列」（破坏性操作）单独一行。
    // 回调与启用条件完全不变，只改排布。
    //
    // 注：strings.xml 的 queue_pause_all / queue_clear_done 里带 emoji（⏸ / 🗑），
    // 本轮禁止改 strings.xml，因此这里先用无 emoji 的字面文案 + Material 图标；
    // 待 lead 清理字符串后可直接换回 stringResource。
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (canPause) {
                FilledTonalButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                    Icon(
                        Icons.Outlined.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(Sizes.IconSmall)
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    Text("全部暂停", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            } else if (canStart) {
                FilledTonalButton(onClick = onStart, modifier = Modifier.weight(1f)) {
                    Icon(
                        Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(Sizes.IconSmall)
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    Text("全部开始", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
            FilledTonalButton(onClick = onClear, modifier = Modifier.weight(1f)) {
                Icon(
                    Icons.Outlined.DeleteSweep,
                    contentDescription = null,
                    modifier = Modifier.size(Sizes.IconSmall)
                )
                Spacer(Modifier.size(Spacing.xs))
                Text("清空已完成", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        FilledTonalButton(onClick = onClearAll, modifier = Modifier.fillMaxWidth()) {
            Icon(
                Icons.Outlined.DeleteForever,
                contentDescription = null,
                modifier = Modifier.size(Sizes.IconSmall)
            )
            Spacer(Modifier.size(Spacing.xs))
            Text("清空队列", style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/**
 * [UX-FIX 2026-08-29] 快速定位滚动条：拖动右侧条按比例跳转到对应列表位置。
 * 自研实现（Compose 1.10 已移除 built-in VerticalScrollbar），适用于上万条队列。
 */
@Composable
private fun FastScrollBar(listState: androidx.compose.foundation.lazy.LazyListState, modifier: Modifier = Modifier) {
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
    val thumbColor = MaterialTheme.colorScheme.primary
    val scope = rememberCoroutineScope()

    BoxWithConstraints(modifier = modifier) {
        val barH = constraints.maxHeight.toFloat()
        val totalItems = listState.layoutInfo.totalItemsCount.coerceAtLeast(1)
        // 估算每项高度 ~64dp → 总内容高度；thumb 高度 = 视口比例
        val itemH = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
        val contentH = totalItems * itemH
        val thumbH = (barH * (barH / contentH)).coerceIn(28f, barH)
        val track = barH - thumbH

        Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(totalItems, barH, thumbH, track) {
                        detectDragGestures { change, _ ->
                            change.consume()
                            val ratio = ((change.position.y - thumbH / 2f) / track).coerceIn(0f, 1f)
                            val target = (ratio * totalItems).toInt().coerceIn(0, totalItems - 1)
                            scope.launch { listState.scrollToItem(target) }
                        }
                    }
            ) {
                // 轨道
                // [DS 2026-12-05] 硬编码 4.dp 圆角 → 圆角令牌（数值相同）
                drawRoundRect(color = barColor, cornerRadius = androidx.compose.ui.geometry.CornerRadius(Sizes.RadiusChip.toPx()))
                // thumb：跟随当前首项位置
                val ratio = if (contentH > barH) {
                    (listState.firstVisibleItemIndex.toFloat() + listState.firstVisibleItemScrollOffset / itemH) / totalItems
                } else 0f
                val y = ratio * track
                drawRoundRect(
                    color = thumbColor,
                    topLeft = androidx.compose.ui.geometry.Offset(0f, y),
                    size = androidx.compose.ui.geometry.Size(size.width, thumbH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(Sizes.RadiusChip.toPx())
                )
            }
        }
    }
