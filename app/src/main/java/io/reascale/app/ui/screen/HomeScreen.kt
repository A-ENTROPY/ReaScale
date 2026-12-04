package io.reascale.app.ui.screen

import android.net.Uri

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueuePlayNext
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.data.ImageJob
import io.reascale.app.data.JobStatus
import io.reascale.app.ui.components.AppProgressBar
import io.reascale.app.ui.components.EmptyState
import io.reascale.app.ui.components.ReaScaleCard
import io.reascale.app.ui.components.SectionHeader
import io.reascale.app.ui.components.StatusPill
import io.reascale.app.ui.components.jobStatusVisual
import io.reascale.app.ui.components.successColor
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing

/**
 * 主页面（Design.md §30.8.2）
 * M1: 接入 PhotoPicker + QueueManager
 *
 * UI 升级（vs M0 原版）：
 * 1. 整页可滚动，避免内容溢出
 * 2. 顶部品牌横幅（渐变 + Logo + tagline）
 * 3. 大按钮 + 阴影 + 渐变背景（主操作）
 * 4. 队列进度卡 = 圆角卡 + 渐变背景
 * 5. 快捷操作用统一卡片而非裸 ListItem
 *
 * [DS 2026-12-05] 设计系统迁移（本轮）：
 * 6. 删除本文件私有的 SectionTitle → 统一用 components.SectionHeader
 * 7. 手搓 Card(shape=..., colors=CardDefaults...) → components.ReaScaleCard
 * 8. 手搓 Surface(surfaceContainer, tonalElevation=1.dp) 快捷按钮 → ReaScaleCard(onClick=...)
 * 9. LinearProgressIndicator + 6dp 硬编码高度 + RoundedCornerShape(3.dp) → AppProgressBar
 * 10. 硬编码圆角（24/12/8/3dp）→ MaterialTheme.shapes.*；图标尺寸 → Sizes.Icon*
 * 11. jobs 为空时不再"整段消失"，改用 EmptyState 给出下一步动作
 * 业务逻辑、状态流与事件语义一律未改动。
 */
@Composable
fun HomeScreen(
    queueJobs: kotlinx.coroutines.flow.StateFlow<List<io.reascale.app.data.ImageJob>>,
    onPickImages: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEngines: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val jobs by queueJobs.collectAsStateWithLifecycle()
    val app = ReaScaleApp.get()
    // [P0-FIX 2026-12-05] 原先 PENDING 与 RUNNING 合并成一个 pending，只排队也显示"运行中"（说谎）
    val running = jobs.count { it.status == JobStatus.RUNNING }
    val pending = jobs.count { it.status == JobStatus.PENDING }
    val total = jobs.size
    val completed = jobs.count { it.status == JobStatus.COMPLETED }
    // [P1-4 2026-12-05] 进度分母排除"已取消"，否则分母永远含不吃掉的任务 → 到不了 100%
    val progressTotal = jobs.count { it.status != JobStatus.CANCELLED }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Spacer(Modifier.height(Spacing.sm))

        // 品牌横幅
        BrandHero(
            pendingCount = pending,
            totalCount = total
        )

        // 主操作：选择图片
        PrimaryActionButton(
            onClick = onPickImages,
            title = stringResource(R.string.home_pick_image),
            subtitle = stringResource(R.string.home_pick_subtitle)
        )

        // 队列进度卡
        if (total > 0) {
            QueueProgressCard(
                total = progressTotal,
                completed = completed,
                running = running,
                pending = pending,
                // [P0-FIX 2026-12-05] 与队列页"全部开始"一致：先打开处理开关再启动执行器
                onStartProcessing = {
                    app.setProcessingEnabled(true)
                    app.queueRunner.start()
                }
            )
        }

        // 最近
        // [DS 2026-12-05] 手搓 SectionTitle → 统一 SectionHeader
        SectionHeader(title = stringResource(R.string.home_recent))
        // [DS 2026-12-05] 队列为空时，"最近"原先整段消失（首页留下一块空洞）。
        // 现在用统一 EmptyState 给出「下一步做什么」，而不是死路。
        if (jobs.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.PhotoLibrary,
                title = stringResource(R.string.home_no_recent),
                description = "选择一张模糊照片，几秒后就能看到清晰版",
                actionLabel = "选择图片",
                onAction = onPickImages
            )
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                contentPadding = PaddingValues(vertical = Spacing.xs)
            ) {
                // [FIX] 用 job.id 做稳定 key，任务重排/删除时缩略图不错位复用
                items(jobs.takeLast(8).reversed(), key = { it.id }) { job ->
                    // [P0-FIX 2026-12-05] 真实缩略图 + 点击跳队列页
                    RecentThumbnail(job = job, onClick = onOpenQueue)
                }
            }
        }

        // 快捷操作
        SectionHeader(title = stringResource(R.string.home_quick_actions))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            QuickAction(
                icon = Icons.Outlined.QueuePlayNext,
                label = stringResource(R.string.home_action_batch),
                onClick = onOpenQueue,
                modifier = Modifier.weight(1f)
            )
            QuickAction(
                icon = Icons.Outlined.Memory,
                label = stringResource(R.string.home_action_engines),
                onClick = onOpenEngines,
                modifier = Modifier.weight(1f)
            )
            QuickAction(
                icon = Icons.Outlined.Settings,
                label = stringResource(R.string.home_action_settings),
                onClick = onOpenSettings,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(Spacing.lg))
    }
}

/**
 * 顶部品牌区（Design.md §30.8.2 hero）
 * - 渐变背景（primary → tertiary）
 * - 大 Logo + 应用名 + tagline
 * - 右上角显示待处理数量徽章
 */
@Composable
private fun BrandHero(pendingCount: Int, totalCount: Int) {
    Surface(
        // [DS 2026-12-05] 硬编码 RoundedCornerShape(24.dp) → 形状令牌
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 3.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary
                        )
                    )
                )
                .padding(Spacing.lg)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.18f),
                    modifier = Modifier.size(Sizes.Thumb)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(Sizes.IconLarge)
                        )
                    }
                }
                Spacer(Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Text(
                        text = stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                    )
                }
                if (pendingCount > 0 || totalCount > 0) {
                    // [DS 2026-12-05] 手搓 Surface(RoundedCornerShape(12.dp)) 徽章 → 统一 StatusPill
                    StatusPill(
                        text = "$totalCount",
                        containerColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f),
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}

/**
 * 主操作按钮：渐变 + 阴影 + 大图标
 * （主 CTA 保持"高对比渐变"这一品牌特征，不属于要收敛的通用卡片样式）
 */
@Composable
private fun PrimaryActionButton(
    onClick: () -> Unit,
    title: String,
    subtitle: String
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.primary
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        )
                    )
                )
                .padding(Spacing.md)
                .clickable(onClick = onClick),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.18f),
                // [DS 2026-12-05] 48dp = Sizes.MinTouch（正好是无障碍最小触控尺寸）
                modifier = Modifier.size(Sizes.MinTouch)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(Sizes.IconMedium)
                    )
                }
            }
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                )
            }
            // [DS 2026-12-05] 原来用字符 "›" 冒充图标 → 换成 Material 图标（AutoMirrored，支持 RTL）
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f),
                modifier = Modifier.size(Sizes.IconMedium)
            )
        }
    }
}

/**
 * 队列进度卡：完成比例 + 一键开始
 */
@Composable
private fun QueueProgressCard(
    total: Int,
    completed: Int,
    running: Int,
    pending: Int,
    onStartProcessing: () -> Unit
) {
    // [DS 2026-12-05] 手搓 Card(shape/colors/elevation) → ReaScaleCard（内边距同为 Spacing.md）
    ReaScaleCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    // [P0-FIX 2026-12-05] 真实三态：真在跑 / 只排队 / 空闲（原先排队也叫"运行中"）
                    text = when {
                        running > 0 -> "正在处理"
                        pending > 0 -> "$pending 项等待开始"
                        else -> stringResource(R.string.queue_idle)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "$completed / $total",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Surface(
                // [DS 2026-12-05] 硬编码 RoundedCornerShape(12.dp) → 形状令牌
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "${(completed.toFloat() / total.coerceAtLeast(1) * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        // [DS 2026-12-05] LinearProgressIndicator + height(6.dp) + clip(RoundedCornerShape(3.dp))
        // → AppProgressBar（高度/圆角/缓动都由组件与令牌决定）
        AppProgressBar(progress = completed.toFloat() / total.coerceAtLeast(1))
        // [P0-FIX 2026-12-05] 只有排队、没有在跑 → 给一个"开始处理"主按钮（原先只能干等）
        if (running == 0 && pending > 0) {
            Spacer(Modifier.height(Spacing.sm))
            FilledTonalButton(onClick = onStartProcessing, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(Sizes.IconMedium)
                )
                Spacer(Modifier.width(Spacing.xs))
                Text("开始处理", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * 最近任务缩略图（Coil 真图 + 状态角标）
 */
@Composable
private fun RecentThumbnail(job: ImageJob, onClick: () -> Unit) {
    // [DS 2026-12-05] "完成"改用语义 successColor（原先借用 tertiary 橙色，语义错配）
    val color = when (job.status) {
        JobStatus.COMPLETED -> successColor()
        JobStatus.RUNNING -> MaterialTheme.colorScheme.primary
        JobStatus.FAILED, JobStatus.CANCELLED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }
    // [DS 2026-12-05] 状态不再只靠颜色传达：状态文案并入可访问描述（色盲 / TalkBack 都可用）
    val statusLabel = jobStatusVisual(job.status).third
    // [P0-FIX 2026-12-05] 原实现只画 name.take(6) 文字 + 色点（假缩略图）；
    // 现用 Coil3 加载 sourceUri 真图，加载失败显示 BrokenImage 图标占位
    var loadFailed by remember(job.id) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            // [DS 2026-12-05] 硬编码 size(80.dp)/RoundedCornerShape(8.dp) → Sizes.ThumbLarge / shapes.small
            // （80dp ≥ MinTouch，点击目标达标）
            .size(Sizes.ThumbLarge)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = job.sourceUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
            contentDescription = "${job.sourceDisplayName}，$statusLabel",
            contentScale = ContentScale.Crop,
            onError = { loadFailed = true },
            modifier = Modifier.fillMaxSize()
        )
        if (loadFailed) {
            Icon(
                Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center).size(Sizes.IconMedium)
            )
        }
        // 状态角标（右下角，描边保证压在图上也看得清）
        Surface(
            shape = CircleShape,
            color = color,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.xs)
                .size(Sizes.Dot)
                .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
        ) {}
    }
}

/**
 * 快捷操作按钮：统一可点击卡片（图标 + 文案居中）
 */
@Composable
private fun QuickAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // [DS 2026-12-05] 手搓 Surface(surfaceContainer, tonalElevation=1.dp) + clickable
    // → ReaScaleCard(onClick=...)（水波纹、圆角、相机语义都交给设计系统）
    ReaScaleCard(
        modifier = modifier,
        onClick = onClick,
        contentPadding = PaddingValues(vertical = Spacing.md, horizontal = Spacing.xs)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                // [DS 2026-12-05] 原 28dp → Sizes.IconMedium（图标只允许四档）
                modifier = Modifier.size(Sizes.IconMedium)
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
