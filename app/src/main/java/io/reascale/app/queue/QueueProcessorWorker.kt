package io.reascale.app.queue

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.data.JobStatus
import io.reascale.app.debug.LogBus
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 队列处理 Worker（WorkManager 驱动的长任务）。
 *
 * [2026-12-06] 替换「进程内常驻调度循环 + 手写 startForegroundService」的组合：
 * - 旧链路：QueueRunner 在进程内 while(true) 调度；前台服务由自己 start，Android 12+ 后台
 *   启动限制会抛异常并被吞掉；被杀后靠 15min PeriodicWorker 兜底，而那个 Worker 直接 return
 *   成功 → 「自动恢复」是假的。
 * - 新链路：WorkManager 持有任务与前台服务（[setForeground]），进程被杀后由系统重建并重跑；
 *   [QueueRunner.runUntilIdle] 只负责调度算法，返回即本批结束。
 *
 * 语义：
 * - 唯一工作名 [WORK_NAME] + [ExistingWorkPolicy.KEEP]：同一时刻只有一个处理器，避免双调度
 * - 被系统停止（isStopped）→ 返回 retry，剩余任务保持 PENDING，下次继续
 * - 全部跑完 → success，并发一条「完成」通知（评审 E1/E3 都指出完成无感知）
 */
class QueueProcessorWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = ReaScaleApp.get()
        LogBus.i(TAG, "worker start (runAttemptCount=$runAttemptCount, stopped=$isStopped)")

        if (!app.queueManager.hasOutstanding()) {
            LogBus.i(TAG, "worker: 队列无待处理任务，直接结束")
            return Result.success()
        }

        // 等 Application 初始化（引擎档案），最多 10s
        var waited = 0
        while (!app.isReady && waited < 10_000 && !isStopped) {
            delay(200)
            waited += 200
        }

        val settings = runCatching { app.settingsRepository.settingsFlow.first() }.getOrNull()
        // 「锁屏也跑」开关：开启时以 Worker 前台服务保活（Android 14+ 需 specialUse 类型声明）；
        // 关闭时不 setForeground（系统可能在长任务中途停止它，这是用户的选择）
        if (settings?.enableForegroundService != false) {
            runCatching { setForeground(buildForegroundInfo(app, done = 0, total = 0)) }
                .onFailure { LogBus.w(TAG, "setForeground 失败（通知权限/系统限制）: ${it.message}") }
        }

        app.queueRunner.markWorkerRunning(true)

        return coroutineScope {
            // 真实进度通知：每 1.5s 把「已完成/总数」刷进通知栏
            val progressJob = launch {
                while (isActive && !isStopped) {
                    delay(1_500)
                    val (done, total) = counts(app)
                    runCatching {
                        notificationManager().notify(NOTIFY_ID, buildNotification(app, done, total))
                    }
                }
            }

            try {
                app.queueRunner.runUntilIdle { isStopped }
                val (done, total) = counts(app)
                LogBus.i(TAG, "worker finish: done=$done total=$total stopped=$isStopped")
                if (isStopped) {
                    // 被系统停止：剩余任务保持 PENDING，由下次调度继续
                    Result.retry()
                } else {
                    notifyCompleted(done, total)
                    Result.success()
                }
            } catch (t: Throwable) {
                LogBus.e(TAG, "worker 异常: ${t.message}", t)
                if (runAttemptCount < MAX_RETRY) Result.retry() else Result.failure()
            } finally {
                progressJob.cancel()
                app.queueRunner.markWorkerRunning(false)
            }
        }
    }

    /** 前台通知（Android 14+ 要求声明 FGS 类型；specialUse 已在 manifest 绑定用途说明）。 */
    private fun buildForegroundInfo(app: ReaScaleApp, done: Int, total: Int): ForegroundInfo {
        val notification = buildNotification(app, done, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFY_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            ForegroundInfo(NOTIFY_ID, notification)
        }
    }

    private fun buildNotification(app: ReaScaleApp, done: Int, total: Int): Notification {
        ensureChannel()
        val openIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, io.reascale.app.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getBroadcast(
            applicationContext,
            1,
            Intent(applicationContext, StopProcessingReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val running = app.queueManager.jobs.value.count { it.status == JobStatus.RUNNING }
        val title = when {
            total <= 0 -> "正在处理图片…"
            done >= total -> "处理完成（$done/$total）"
            else -> "正在处理 $done/$total"
        }
        val text = if (running > 0) "$running 张同时处理中" else "准备下一张…"

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .apply {
                if (total > 0) {
                    setProgress(total, done, false)
                } else {
                    setProgress(0, 0, true)
                }
            }
            .addAction(0, "停止", stopIntent)
            .build()
    }

    private fun notifyCompleted(done: Int, total: Int) {
        runCatching {
            ensureChannel()
            val openIntent = PendingIntent.getActivity(
                applicationContext,
                0,
                Intent(applicationContext, io.reascale.app.ui.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val failed = ReaScaleApp.get().queueManager.jobs.value
                .count { it.status == JobStatus.FAILED }
            val text = if (failed > 0) "成功 $done 张，失败 $failed 张 · 点击查看" else "成功 $done 张 · 点击查看"
            val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("处理完成")
                .setContentText(text)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            notificationManager().notify(NOTIFY_ID_DONE, n)
        }.onFailure { LogBus.w(TAG, "完成通知失败: ${it.message}") }
    }

    private fun counts(app: ReaScaleApp): Pair<Int, Int> {
        val jobs = app.queueManager.jobs.value
        val total = jobs.count {
            it.status == JobStatus.COMPLETED || it.status == JobStatus.FAILED ||
                it.status == JobStatus.RUNNING || it.status == JobStatus.PENDING ||
                it.status == JobStatus.RETRY_WAIT
        }
        val done = jobs.count { it.status == JobStatus.COMPLETED || it.status == JobStatus.FAILED }
        return done to total
    }

    private fun notificationManager(): NotificationManager =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = notificationManager()
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "图片处理",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "批量处理进度与完成提醒" }
        )
    }

    companion object {
        private const val TAG = "QueueWorker"
        const val WORK_NAME = "queue_process"
        private const val CHANNEL_ID = "reascale_processing"
        private const val NOTIFY_ID = 1001
        private const val NOTIFY_ID_DONE = 1002
        private const val MAX_RETRY = 3

        /** 入队唯一的处理器（KEEP：已在跑就不重复入队，防双调度重复处理）。 */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<QueueProcessorWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

/**
 * 通知栏「停止」按钮：取消 WorkManager 任务 + 取消全部任务 + 关闭处理开关。
 *
 * [2026-12-06] 新增：长任务必须有可感知的停止入口，否则用户只能杀进程。
 */
class StopProcessingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            QueueProcessorWorker.cancel(context)
            val app = ReaScaleApp.get()
            app.setProcessingEnabled(false)
            app.queueRunner.cancelAll()
        }.onFailure { LogBus.w("StopProcessing", "停止失败: ${it.message}") }
    }
}
