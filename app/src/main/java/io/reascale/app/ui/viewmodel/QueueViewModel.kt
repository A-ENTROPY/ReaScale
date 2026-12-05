package io.reascale.app.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.reascale.app.ReaScaleApp
import io.reascale.app.ui.QueueUiState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 队列状态容器（单向数据流）。
 *
 * [2026-12-06] 评审 E4 的 P0-4：UI 直连 4 个单例、Composable 里同时调三个不同职责的对象。
 * 现在把「队列状态」收进这里：
 * - 页面只读 [uiState]
 * - 所有动作走本类方法（页面不再 import ReaScaleApp）
 *
 * 生产姿势用官方推荐的 `stateIn(viewModelScope, WhileSubscribed(5000), initial)`：
 * 订阅者离开 5 秒后自动停止上游收集，回来时立即重放最新值。
 */
class QueueViewModel(application: Application) : AndroidViewModel(application) {

    private val app: ReaScaleApp = getApplication()

    val uiState: StateFlow<QueueUiState> = combine(
        app.queueManager.jobs,
        app.queueRunner.isRunning,
    ) { jobs, running ->
        QueueUiState(jobs = jobs, isRunning = running)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = QueueUiState(
            jobs = app.queueManager.jobs.value,
            isRunning = app.queueRunner.isRunning.value,
        ),
    )

    // === 事件 ===

    /** 开始/继续处理（打开 Application 门控开关 + 入队 WorkManager 任务） */
    fun startProcessing() {
        app.setProcessingEnabled(true)
        app.queueRunner.start()
    }

    /** 暂停：取消 WorkManager 任务，正在跑的原生推理自然收尾 */
    fun pause() {
        app.setProcessingEnabled(false)
        viewModelScope.launch { app.queueRunner.pause() }
    }

    fun cancelJob(jobId: String) = app.queueRunner.cancelJob(jobId)

    fun cancelAll() {
        app.setProcessingEnabled(false)
        app.queueRunner.cancelAll()
    }

    fun removeJob(jobId: String) = viewModelScope.launch { app.queueManager.remove(jobId) }

    fun retryJob(jobId: String) = viewModelScope.launch { app.queueManager.retry(jobId) }

    fun clearFinished() = viewModelScope.launch { app.queueManager.clearFinished() }

    fun clearAll() = viewModelScope.launch { app.queueManager.clearAll() }
}
