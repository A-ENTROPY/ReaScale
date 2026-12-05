package io.reascale.app.data

import android.content.Context
import android.net.Uri
import io.reascale.app.ReaScaleApp
import io.reascale.app.debug.LogBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 入队用例（data 层）。
 *
 * [2026-12-06] 从 `ui/ReaScaleApp.kt` 的顶层函数 `handlePickedImages` 里搬出来。
 * 原因（评审 E4 的 P0-2）：那段是**业务逻辑**（构造 Job、批量入队、打开处理开关、启动调度），
 * 却放在 UI 包里、靠 `ReaScaleApp.get()` 拿单例，导致：
 * - Activity 里 4 处重复「读设置 → 解析引擎参数 → 算倍率 → 入队」
 * - 无法单测（UI 包 + 全局单例）
 * - 新入口只能再复制一份
 *
 * 现在：业务逻辑在 data 层，UI 只负责"拿到 Uri → 调用本用例 → Toast 反馈"。
 */
object JobEnqueuer {

    /** 分批入队，避免一次性构造过多对象阻塞（惰性入队：不 probe、不 query）。 */
    private const val BATCH_SIZE = 128

    /**
     * 把选中的图片批量入队，并自动开始处理。
     *
     * 说明：
     * - **惰性入队**：选图返回瞬间不做 probe/尺寸查询，只建对象 → 进程尽快回到前台；
     *   宽高等元数据由 QueueRunner 在真正处理前补全。
     * - 入队后自动 `setProcessingEnabled(true)` + 启动处理，避免"选完图毫无反应"。
     *
     * @return 入队数量
     */
    suspend fun enqueueUris(
        context: Context,
        uris: List<Uri>,
        engineId: String,
        targetScale: Int,
        settings: AppSettings,
    ): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val app = ReaScaleApp.get()

        fun buildJob(uri: Uri): ImageJob {
            // displayName 安全取（避免 NPE / 无 lastPathSegment 的 Uri）
            val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "image"
            return ImageJob(
                id = "",
                sourceUri = uri.toString(),
                sourceDisplayName = displayName,
                sourceSizeBytes = 0L,
                sourceWidth = 0,
                sourceHeight = 0,
                engineId = engineId,
                upscalePlan = UpscalePlan(targetScale = targetScale),
                encodeOptions = settings.encodeOptions
            )
        }

        var enqueued = 0
        val batch = mutableListOf<ImageJob>()
        for (uri in uris) {
            batch.add(buildJob(uri))
            if (batch.size >= BATCH_SIZE) {
                enqueued += app.queueManager.enqueueAll(batch.toList()).size
                batch.clear()
            }
        }
        if (batch.isNotEmpty()) {
            enqueued += app.queueManager.enqueueAll(batch.toList()).size
        }

        // 打开处理开关（Application 门控：队列页 / 恢复 Worker 共用同一开关）
        runCatching { app.setProcessingEnabled(true) }
            .onFailure { LogBus.w("JobEnqueuer", "setProcessingEnabled 失败: ${it.message}") }

        // 启动处理（WorkManager 入队，幂等；需主线程）
        withContext(Dispatchers.Main) {
            runCatching { app.queueRunner.start() }
                .onFailure { LogBus.w("JobEnqueuer", "queueRunner.start 失败: ${it.message}") }
        }

        LogBus.i("JobEnqueuer", "已入队 $enqueued 张（engine=$engineId, scale=${targetScale}x）")
        enqueued
    }
}
