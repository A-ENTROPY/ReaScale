package io.reascale.app.ui

import io.reascale.app.data.ImageJob
import io.reascale.app.data.JobStatus

/**
 * 队列页/首页的 UI 状态（单一数据源）。
 *
 * [2026-12-06] 评审 E4 的结论：项目原本「没有状态容器层」——
 * UI 直接 `ReaScaleApp.get()` 拿单例、各自 `collectAsState` 后自己算派生统计，
 * 同一件事（比如"有多少在跑"）在不同页面用三种写法算过。
 *
 * 现在：队列相关的可变状态统一由 [io.reascale.app.ui.viewmodel.QueueViewModel] 产出
 * 一个 [QueueUiState]，页面只读、只发事件，不再直接访问单例。
 *
 * 注意：这里预计算常用计数，避免 Composable 里每次重组都全量遍历（评审 E4 的 Compose 反模式）。
 */
data class QueueUiState(
    val jobs: List<ImageJob> = emptyList(),
    val isRunning: Boolean = false,
) {
    /** 正在处理 */
    val running: List<ImageJob> = jobs.filter { it.status == JobStatus.RUNNING }

    /** 等待中 */
    val pending: List<ImageJob> = jobs.filter { it.status == JobStatus.PENDING }

    /** 已完成 */
    val done: List<ImageJob> = jobs.filter { it.status == JobStatus.COMPLETED }

    /** 失败 */
    val failed: List<ImageJob> = jobs.filter { it.status == JobStatus.FAILED }

    /** 重试等待 */
    val retryWait: List<ImageJob> = jobs.filter { it.status == JobStatus.RETRY_WAIT }

    /**
     * 进度分母：排除「已取消」（否则分母含永远完不成的项 → 进度到不了 100%）。
     */
    val progressTotal: Int = jobs.count {
        it.status == JobStatus.COMPLETED || it.status == JobStatus.FAILED ||
            it.status == JobStatus.RETRY_WAIT || it.status == JobStatus.RUNNING ||
            it.status == JobStatus.PENDING
    }

    /** 进度分子：完成 + 失败（都算"已结束"） */
    val progressDone: Int = done.size + failed.size

    /** 0f..1f 的总进度 */
    val progressFraction: Float =
        if (progressTotal > 0) (progressDone.toFloat() / progressTotal).coerceIn(0f, 1f) else 0f

    val hasOutstanding: Boolean
        get() = running.isNotEmpty() || pending.isNotEmpty() || retryWait.isNotEmpty()

    /** 首页「最近」使用的精简列表（最新 8 条，倒序） */
    val recent: List<ImageJob> get() = jobs.takeLast(8).reversed()
}
