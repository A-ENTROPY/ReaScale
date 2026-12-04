package io.reascale.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp

/**
 * 动效令牌（Motion tokens）。
 *
 * [2026-12-05] 评审团一致认定当前 UI "0 动效" → 状态切换靠硬跳，是"廉价感"的主要来源之一。
 *
 * 说明：Material 3 Expressive 的 `MotionScheme` 需要 material3 1.5.0，而 1.5.0 的 AAR 元数据
 * 要求 AGP 9.1.0+（本项目 AGP 8.5.2）→ 暂不可用。但 Expressive 的"弹簧感"本质上就是
 * `androidx.compose.animation.core.spring` 的一组参数预设，因此这里直接按 M3E 的公开参数
 * 复刻同样的手感，不依赖任何新依赖：
 *
 * | 用途 | 预设 | ζ(阻尼比) | k(刚度) | 近似时长 |
 * |------|------|-----------|---------|----------|
 * | 位移/尺寸/圆角（spatial fast）   | spatialFast   | 0.6 | 800  | ~150ms |
 * | 位移/尺寸（spatial default）     | spatialDefault| 0.8 | 380  | ~250ms |
 * | 位移/尺寸（spatial slow）        | spatialSlow   | 0.8 | 200  | ~350ms |
 * | 颜色/透明度/高度（effects fast） | effectsFast   | 1.0 | 3800 | ~150ms |
 * | 颜色/透明度（effects default）   | effectsDefault| 1.0 | 1600 | ~250ms |
 *
 * 使用原则：
 * - 位移、缩放、尺寸、圆角变化 → 用 spatial*（允许轻微回弹，是"贵感"来源）
 * - 颜色、透明度、高度、进度数值 → 用 effects*（不允许回弹，回弹会显得廉价）
 * - 列表项进出用 [itemEnter]/[itemExit]；进度数值用 [progress]
 */
object ReaScaleMotion {

    // ===== spatial：允许回弹，用于位移/尺寸 =====
    fun <T> spatialFast(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.6f,
        stiffness = 800f
    )

    fun <T> spatialDefault(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.8f,
        stiffness = 380f
    )

    fun <T> spatialSlow(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.8f,
        stiffness = 200f
    )

    // ===== effects：不回弹，用于颜色/透明度 =====
    fun <T> effectsFast(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 3800f
    )

    fun <T> effectsDefault(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 1600f
    )

    // ===== 具名语义 =====

    /** 按钮按压缩放 */
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.55f, stiffness = 1200f)

    /** 颜色/选中态切换 */
    fun <T> color(): FiniteAnimationSpec<T> = effectsFast()

    /** 进度条数值追赶（避免硬跳） */
    fun progress(): FiniteAnimationSpec<Float> = tween(durationMillis = 220)

    /** 列表项进入（位移 + 淡入） */
    fun enterOffset(): FiniteAnimationSpec<IntOffset> = spatialDefault()
    fun enterAlpha(): FiniteAnimationSpec<Float> = effectsDefault()

    /** 列表项尺寸变化 */
    fun itemSize(): FiniteAnimationSpec<IntSize> = spatialDefault()

    // ===== 标准缓动（用于 tween 场景：页面转场、展开折叠）=====
    val EaseStandard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EaseEmphasized = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EaseExit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** 页面转场时长（进/出） */
    const val SCREEN_ENTER_MS = 320
    const val SCREEN_EXIT_MS = 220

    /** 展开/折叠（BottomSheet、参数区） */
    const val EXPAND_MS = 260

    /** 内容淡入 */
    const val FADE_MS = 180
}

/**
 * 交互尺寸与节奏常量（避免各页面散落 magic number）。
 *
 * [2026-12-05] 评审指出：84 处裸 dp、圆角随手写 24/20/12/8/3、图标尺寸 7 档混用。
 * 这里先收敛"交互相关"的数值；布局间距继续用 [Spacing]，圆角继续用 `MaterialTheme.shapes`。
 */
object Sizes {
    /** 最小触控目标（Android 无障碍要求 ≥48dp） */
    val MinTouch = Dp(48f)

    /** 列表缩略图 */
    val Thumb = Dp(64f)
    val ThumbLarge = Dp(80f)

    /** 状态点 / 角标 */
    val Dot = Dp(10f)
    val Badge = Dp(18f)

    /** 进度条高度（统一，不再 4/6dp 混用） */
    val ProgressThin = Dp(4f)
    val ProgressRegular = Dp(6f)

    /** 图标尺寸档位（只允许这四档） */
    val IconSmall = Dp(16f)
    val IconRegular = Dp(20f)
    val IconMedium = Dp(24f)
    val IconLarge = Dp(32f)

    /** 圆角档位（只允许这五档，与 ReaScaleShapes 对齐） */
    val RadiusChip = Dp(4f)
    val RadiusThumb = Dp(8f)
    val RadiusCard = Dp(12f)
    val RadiusSheet = Dp(20f)
    val RadiusFull = Dp(28f)
}
