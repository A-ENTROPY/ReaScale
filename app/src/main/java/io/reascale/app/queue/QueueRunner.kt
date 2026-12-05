package io.reascale.app.queue

import android.content.Context
import io.reascale.app.ReaScaleApp
import io.reascale.app.core.processing.ImageProcessor
import io.reascale.app.data.ConcurrencyProfile
import io.reascale.app.debug.LogBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 队列执行器。
 *
 * [2026-12-06] 驱动方式从「进程内常驻调度循环」迁移到 **WorkManager + CoroutineWorker**：
 *
 * 旧实现的问题（评审 E3 的 P0）：
 * - 调度循环活在进程内，进程被系统杀掉即消失；「被杀后自动恢复」靠一个 15 分钟的
 *   PeriodicWorker，而那个 Worker 的 doWork() 立刻 return success（等于什么都没做）；
 * - 前台服务由 QueueRunner 自己 `startForegroundService` 启动，Android 12+ 的后台启动限制
 *   会抛异常并被吞掉 → 锁屏长任务实际不保活；
 * - 「冷启动 1.5s 内不启前台服务」的冷却闸门会让恢复时的启动静默失败。
 *
 * 现在：WorkManager 负责生命周期与前台通知（`setForeground`），本类只保留**调度算法**：
 * 并发上限、内存预算、软启动、失败重试、取消语义（这些都经历过实际调试，全部保留）。
 *
 * 分工：
 * - [start]：入队唯一的 OneTimeWork（不是启动循环）
 * - [runUntilIdle]：由 [QueueProcessorWorker] 在 Worker 协程内驱动，返回即"本批处理结束"
 */
class QueueRunner(
    private val context: Context,
    @Suppress("unused") private val scope: CoroutineScope,
    private val queue: QueueManager,
    private val processor: ImageProcessor
) {

    /** 仅用于「取消单个任务」这类不依赖调度循环的轻量协程（写状态、取消 worker）。 */
    private val runnerScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
                android.util.Log.e("QueueRunner", "未捕获协程异常", e)
                LogBus.e("QueueRunner", "未捕获协程异常: ${e.message}")
            }
    )

    /** jobId → worker Job（取消单个任务时联动取消 worker） */
    private val activeWorkers = java.util.concurrent.ConcurrentHashMap<String, Job>()

    // [OOM-FIX 2026-08-26] 内存感知调度：活跃 worker 峰值内存总和（MB）
    private val activePeakMB = java.util.concurrent.atomic.AtomicLong(0L)

    // heap 预算 = 70% × 可用 heap（largeHeap 后典型 512MB → 预算 ~358MB）
    private val heapBudgetMB = (Runtime.getRuntime().maxMemory() * 0.7 / 1024L / 1024L).toLong()

    /** 本批 WorkManager 任务的启动时刻（软启动窗口用） */
    @Volatile
    private var batchStartedAt = 0L

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    /**
     * 开始/继续处理：入队一个唯一的 OneTimeWork（`KEEP` 语义 → 已在跑时不重复入队，
     * 避免两个调度器同时处理同一批任务产生重复输出）。
     */
    fun start() {
        QueueProcessorWorker.enqueue(context)
    }

    /** [CRASH-FIX 2026-08-29] 前台恢复：重置软启动窗口（从后台回到前台后的过渡期） */
    fun notifyForeground() {
        batchStartedAt = System.currentTimeMillis()
    }

    /** 由 Worker 调用：标记"是否正在处理"，供 UI 展示。 */
    internal fun markWorkerRunning(running: Boolean) {
        _isRunning.value = running
    }

    /** 暂停：取消 WorkManager 任务 + 保留 PENDING 任务（正在跑的原生推理会自然结束）。 */
    suspend fun pause() {
        QueueProcessorWorker.cancel(context)
        // 等运行中的 worker 收尾（它们挂在 Worker 协程下，取消后很快结束）
        var waited = 0
        while (activeWorkers.isNotEmpty() && waited < 5_000) {
            delay(100)
            waited += 100
        }
    }

    /**
     * 取消单个任务：取消 worker 协程 + 状态置 CANCELLED。
     * 正在执行的原生推理会跑完，但后续状态写入被守卫拦截，任务保持 CANCELLED。
     */
    fun cancelJob(jobId: String) {
        activeWorkers.remove(jobId)?.cancel()
        runnerScope.launch { queue.cancel(jobId) }
    }

    /** 全部取消：取消所有 worker + 状态全部置 CANCELLED */
    fun cancelAll() {
        activeWorkers.values.forEach { it.cancel() }
        activeWorkers.clear()
        runnerScope.launch { queue.cancelAll() }
    }

    /**
     * 驱动队列直到没有待处理任务、或 [shouldStop] 返回 true（Worker 被系统停止）。
     *
     * 由 [QueueProcessorWorker.doWork] 在 Worker 协程内调用：
     * - 子 worker 以 [coroutineScope] 的子协程启动 → Worker 被取消时一起取消
     * - 返回时所有已启动的任务都已收尾（原生推理不可中断，最多多跑完当前一张）
     */
    suspend fun runUntilIdle(shouldStop: () -> Boolean) = coroutineScope {
        val app = ReaScaleApp.get()
        batchStartedAt = System.currentTimeMillis()

        // 等 EngineRepository 初始化完成（否则 findById 全 null → 任务被误标失败）
        while (!app.isReady && !shouldStop()) {
            delay(200)
        }

        while (!shouldStop() && queue.hasOutstanding()) {
            try {
                // 读一次当前 concurrency 设置（避免持续 collect 阻塞循环）
                val settings = app.settingsRepository.settingsFlow.first()
                val maxConcurrent = when (settings.concurrency) {
                    ConcurrencyProfile.SAVER -> 1
                    ConcurrencyProfile.BALANCED -> 2
                    ConcurrencyProfile.PERFORMANCE -> 3
                    ConcurrencyProfile.ULTRA -> 4
                }

                // 清理已结束的 worker 引用
                activeWorkers.entries.removeAll { !it.value.isActive }

                // 软启动：批处理启动后的 8s 内只允许 1 个 worker，摊平 CPU/内存尖峰
                val rampUp = System.currentTimeMillis() - batchStartedAt < SOFT_START_WINDOW_MS
                val effectiveConcurrent = if (rampUp) 1 else maxConcurrent

                // 内存感知调度：并发峰值总和 ≤ heap 预算
                val available = effectiveConcurrent - activeWorkers.size
                if (available <= 0) {
                    delay(300)
                    continue
                }

                val job = queue.peekPending()
                if (job == null) {
                    delay(500)
                    continue
                }

                // 惰性 job 尺寸为 0：先 probe 补全再估算内存（否则估算偏保守会死锁）
                var sizedJob = job
                if (job.sourceWidth <= 0 || job.sourceHeight <= 0) {
                    val meta = io.reascale.app.core.imageio.ImageProbe.probe(
                        context, android.net.Uri.parse(job.sourceUri)
                    )
                    if (meta == null) {
                        queue.markFailed(job.id, "无法读取图片")
                        continue
                    }
                    sizedJob = job.copy(
                        sourceWidth = meta.width,
                        sourceHeight = meta.height,
                        sourceSizeBytes = meta.fileSizeBytes
                    )
                    // 只补尺寸，不覆盖状态（防 RUNNING 被覆盖回 PENDING 双跑）
                    queue.updateMeta(job.id, meta.width, meta.height, meta.fileSizeBytes)
                }

                val peakMB = io.reascale.app.core.MemoryBudget.estimatePeakMB(sizedJob, context)
                if (activePeakMB.get() + peakMB > heapBudgetMB) {
                    delay(600)  // 内存不足：等待高占用 worker 释放
                    continue
                }

                activePeakMB.addAndGet(peakMB)
                val jobId = job.id
                val w = launch {
                    try {
                        runOneJobSafe(jobId)
                    } finally {
                        activePeakMB.addAndGet(-peakMB)
                        activeWorkers.remove(jobId)
                    }
                }
                activeWorkers[jobId] = w

                // 软启动窗口内启动间隔 1.5s（摊平尖峰），正常后 100ms
                delay(if (rampUp) 1500 else 100)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                android.util.Log.e("QueueRunner", "scheduler loop error", t)
                delay(1000)
            }
        }
    }

    /**
     * 跑单个 Job，全程包 try-catch
     * 闪退防护：Worker 抛任何异常都不能让 app crash
     * [FIX] CancellationException 直接向上传播（取消不是失败，不标记 FAILED）
     */
    private suspend fun runOneJobSafe(jobId: String) {
        LogBus.i("QueueRunner", "▶️ runOneJobSafe: $jobId")
        try {
            runOneJob(jobId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            failWithRetry(jobId, "内存不足: ${oom.message}")
            LogBus.e("QueueRunner", "❌ OOM on $jobId", oom)
        } catch (t: Throwable) {
            failWithRetry(jobId, t.message ?: "未知异常")
            LogBus.e("QueueRunner", "❌ job $jobId failed", t)
        }
    }

    /**
     * [RELIABILITY-FIX 2026-08-29] 失败自动重试：瞬时错误（IO/OOM/枚举）重试最多
     * MAX_AUTO_RETRY 次（每次重试置回 PENDING 由调度器重新调度，带递增 retryCount），
     * 超过后标记 FAILED。确保"处理绝大多数成功"而非一盘散沙的失败任务。
     */
    private suspend fun failWithRetry(jobId: String, error: String) {
        val rc = queue.findById(jobId)?.retryCount ?: 0
        if (rc < MAX_AUTO_RETRY) {
            queue.markFailed(jobId, error)   // 记录本次错误（守卫允许 PENDING/RUNNING→FAILED）
            val ok = queue.retry(jobId)      // FAILED→PENDING，retryCount+1
            if (ok) {
                LogBus.w("QueueRunner", "🔄 job $jobId 失败自动重试 #${rc + 1}: $error")
            } else {
                queue.markFailed(jobId, error) // retry 守卫未过（状态异常）→ 保持失败
            }
        } else {
            queue.markFailed(jobId, error)
        }
    }

    private suspend fun runOneJob(jobId: String) {
        val app = ReaScaleApp.get()
        var job = app.queueManager.jobs.value.firstOrNull { it.id == jobId } ?: return

        // 惰性元数据补全：入队时未 probe，处理前补宽高（调度内存估算用）
        if (job.sourceWidth <= 0 || job.sourceHeight <= 0) {
            val meta = io.reascale.app.core.imageio.ImageProbe.probe(
                app, android.net.Uri.parse(job.sourceUri)
            )
            if (meta != null) {
                job = job.copy(
                    sourceWidth = meta.width,
                    sourceHeight = meta.height,
                    sourceSizeBytes = meta.fileSizeBytes
                )
                queue.updateMeta(job.id, meta.width, meta.height, meta.fileSizeBytes)
            }
        }

        // 防御：EngineRepository 尚未初始化完（race）时短暂重试
        var profile = app.engineRepository.findById(job.engineId)
        var retries = 0
        while (profile == null && retries < 10) {
            delay(100)
            profile = app.engineRepository.findById(job.engineId)
            retries++
        }
        if (profile == null) {
            queue.markFailed(jobId, "引擎不存在: ${job.engineId}")
            return
        }

        // markRunning 有状态守卫：若任务在等待期间已被取消/移除则不再启动
        if (!queue.markRunning(jobId)) return
        try {
            val result = processor.process(
                job = job,
                profile = profile,
                progress = { p ->
                    runnerScope.launch { queue.updateProgress(jobId, p) }
                }
            )
            result.fold(
                onSuccess = { outUri -> queue.markCompleted(jobId, outUri.toString()) },
                onFailure = { err -> queue.markFailed(jobId, err.message ?: "未知错误") }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            queue.markFailed(jobId, t.message ?: "未知异常")
            android.util.Log.e("QueueRunner", "runOneJob failed", t)
        }
    }

    companion object {
        /** 软启动窗口 8s：批处理开始后的过渡期串行，之后恢复全并发 */
        private const val SOFT_START_WINDOW_MS = 8_000L

        /** [RELIABILITY-FIX] 失败自动重试次数上限 */
        private const val MAX_AUTO_RETRY = 2
    }
}
