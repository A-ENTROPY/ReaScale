package io.reascale.app.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.reascale.app.data.JobStatus
import io.reascale.app.ui.theme.DarkOnSuccessContainer
import io.reascale.app.ui.theme.DarkOnWarningContainer
import io.reascale.app.ui.theme.DarkSuccess
import io.reascale.app.ui.theme.DarkSuccessContainer
import io.reascale.app.ui.theme.DarkWarning
import io.reascale.app.ui.theme.DarkWarningContainer
import io.reascale.app.ui.theme.LightOnSuccessContainer
import io.reascale.app.ui.theme.LightOnWarningContainer
import io.reascale.app.ui.theme.LightSuccess
import io.reascale.app.ui.theme.LightSuccessContainer
import io.reascale.app.ui.theme.LightWarning
import io.reascale.app.ui.theme.LightWarningContainer
import io.reascale.app.ui.theme.ReaScaleMotion
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing

/**
 * 统一组件库（design system 的"应用层"）。
 *
 * [2026-12-05] 评审 E2/E4 的核心结论：
 * - 主题层（Color/Type/Shape/Spacing）**已成体系**，但组件层**没有任何封装**；
 * - 结果是 6 个 Screen 各自手搓：渐变横幅 ×3、SectionHeader ×3、键值行 ×2、
 *   Card+surfaceContainer+0dp 手写 14 处、裸 dp 84 处、emoji 冒充图标 12 处。
 *
 * 本文件是唯一的"组件真相源"。新增页面必须从这里取组件，不允许再手搓 Card/标题行。
 *
 * 约定：
 * - 间距只用 [Spacing] / [Sizes]，字号只用 MaterialTheme.typography，圆角只用 MaterialTheme.shapes
 * - 状态一律"颜色 + 文案 + 图标"三重表达（不靠颜色单独传达 → 无障碍要求）
 * - 动效只用 [ReaScaleMotion]
 */

// ============================================================
// 语义状态色
// ============================================================

/** 是否处于深色主题（按背景亮度判断，兼容动态取色与 AMOLED）。 */
@Composable
internal fun isDarkTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** 成功色（完成） */
@Composable
fun successColor(): Color = if (isDarkTheme()) DarkSuccess else LightSuccess

/** 成功容器色 */
@Composable
fun successContainerColor(): Color = if (isDarkTheme()) DarkSuccessContainer else LightSuccessContainer

/** 成功容器上的前景色 */
@Composable
fun onSuccessContainerColor(): Color = if (isDarkTheme()) DarkOnSuccessContainer else LightOnSuccessContainer

/** 警告色（重试等待） */
@Composable
fun warningColor(): Color = if (isDarkTheme()) DarkWarning else LightWarning

@Composable
fun warningContainerColor(): Color = if (isDarkTheme()) DarkWarningContainer else LightWarningContainer

@Composable
fun onWarningContainerColor(): Color = if (isDarkTheme()) DarkOnWarningContainer else LightOnWarningContainer

/** 任务状态 → (容器色, 前景色, 中文文案) */
@Composable
fun jobStatusVisual(status: JobStatus): Triple<Color, Color, String> = when (status) {
    // 用语义 success，而不是把 tertiary(橙) 当"完成"（评审 E2 指出的语义错配）
    JobStatus.COMPLETED -> Triple(successContainerColor(), onSuccessContainerColor(), "已完成")
    JobStatus.RUNNING -> Triple(
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.onPrimaryContainer,
        "处理中"
    )
    JobStatus.PENDING -> Triple(
        MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.onSurfaceVariant,
        "等待中"
    )
    JobStatus.RETRY_WAIT -> Triple(warningContainerColor(), onWarningContainerColor(), "重试等待")
    JobStatus.FAILED -> Triple(
        MaterialTheme.colorScheme.errorContainer,
        MaterialTheme.colorScheme.onErrorContainer,
        "失败"
    )
    JobStatus.CANCELLED -> Triple(
        MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.onSurfaceVariant,
        "已取消"
    )
}

// ============================================================
// 卡片
// ============================================================

/**
 * 统一卡片：surfaceContainer 底 + shapes.medium 圆角 + 无阴影（靠色阶分层，不堆阴影）。
 *
 * @param onClick 非空时可点击（带水波纹）
 */
@Composable
fun ReaScaleCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(Spacing.md),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    val elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            elevation = elevation,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            elevation = elevation,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

// ============================================================
// 段落标题
// ============================================================

/**
 * 段落标题（替代 3 处各自实现的 SectionHeader）。
 *
 * @param action 右侧可选动作（例如"全部重试"）
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Spacing.sm, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (action != null) action()
    }
}

// ============================================================
// 状态标签
// ============================================================

/** 通用胶囊标签：容器色 + 前景色 + 文案（必要时带图标）。 */
@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(Sizes.IconSmall),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

/** 任务状态标签：颜色 + 文案双表达（对色盲与 TalkBack 都可用）。 */
@Composable
fun JobStatusPill(status: JobStatus, modifier: Modifier = Modifier) {
    val (container, content, label) = jobStatusVisual(status)
    StatusPill(text = label, containerColor = container, contentColor = content, modifier = modifier)
}

// ============================================================
// 空状态
// ============================================================

/**
 * 空状态：图标 + 一句"未来这里会有什么" + 恰好一个主 CTA。
 * （评审 E1/E2：当前空态是 emoji + "暂无内容"，是死路。）
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Sizes.IconLarge),
                )
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.xs))
            androidx.compose.material3.FilledTonalButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

// ============================================================
// 设置行
// ============================================================

/**
 * 设置行：左图标 + 标题/副标题 + 右侧自定义尾随 + 可选箭头。
 * 替代 SettingsScreen / EnginePickerScreen 各自手搓的 Row 布局。
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    showArrow: Boolean = onClick != null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm + Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (icon != null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(Sizes.IconRegular),
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
        if (showArrow) {
            Icon(
                Icons.Outlined.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Sizes.IconSmall),
            )
        }
    }
}

// ============================================================
// 进度
// ============================================================

/**
 * 统一进度条：数值变化用缓动追赶（不硬跳），高度固定 [Sizes.ProgressRegular]。
 *
 * [M3E 2026-12-05] material3 1.5.0 起改用波浪形进度条（WavyProgressIndicator）：
 * 波纹是"应用仍在工作"的连续视觉信号，比静止的实心条更明确，也更有品牌感。
 * 注意：只在"用户正在等待的真实进度"上用波浪；列表行内的高频进度仍应保持克制，
 * 因此组件默认用波浪，调用方可用 [wavy] = false 退回实心条。
 *
 * @param progress null = 不定态（真的不知道进度时用它，不要造假进度）
 * @param wavy 是否使用波浪样式（默认 true）
 */
@Composable
fun AppProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    wavy: Boolean = true,
) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val base = modifier
        .fillMaxWidth()
        .height(Sizes.ProgressRegular)
        .clip(CircleShape)

    if (progress == null) {
        if (wavy) {
            LinearWavyProgressIndicator(
                modifier = base,
                color = color,
                trackColor = track,
            )
        } else {
            LinearProgressIndicator(
                modifier = base,
                color = color,
                trackColor = track,
            )
        }
    } else {
        val animated by animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = ReaScaleMotion.progress(),
        )
        if (wavy) {
            LinearWavyProgressIndicator(
                progress = { animated },
                modifier = base,
                color = color,
                trackColor = track,
            )
        } else {
            LinearProgressIndicator(
                progress = { animated },
                modifier = base,
                color = color,
                trackColor = track,
            )
        }
    }
}

/**
 * 短时等待的加载指示器（M3E 的形态变换 LoadingIndicator）。
 *
 * 适用：首次进入某页、切换数据源等"1 秒左右、说不出百分比"的等待。
 * 不适用：长任务（应给真实进度条 + 阶段文案）。
 *
 * 说明：`LoadingIndicator` 在 material3 1.5.0 仍标注 @ExperimentalMaterial3ExpressiveApi，
 * 因此把 opt-in 收敛在这一个组件里，业务代码不再各自标注。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExpressiveLoading(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    androidx.compose.material3.LoadingIndicator(
        modifier = modifier,
        color = color,
    )
}

// ============================================================
// 分隔线
// ============================================================

/** 统一分隔线（不再各屏裸用 HorizontalDivider + alpha 硬救）。 */
@Composable
fun AppDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}

// ============================================================
// 文本动作
// ============================================================

/** 统一的"更多/查看全部"文本按钮。 */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(onClick = onClick, modifier = modifier.animateContentSize()) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}
