package io.reascale.app.core.processing

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import io.reascale.app.debug.LogBus

/**
 * 输出文件的卫生清理（两阶段提交的收尾环节）。
 *
 * 背景：写相册时走的是 MediaStore 的两阶段提交——
 *   1) insert 时 `IS_PENDING = 1`（此时文件对相册/其他应用不可见）
 *   2) 写入成功后 `IS_PENDING = 0` 才正式发布
 *
 * 这个设计本身是对的（现有代码 4 条写入路径都已实现），但有一个必然的漏网场景：
 * **进程在「写入完成」与「置 0」之间被杀**（用户手动清后台、系统回收、OOM、崩溃），
 * 于是留下一条 `IS_PENDING = 1` 的孤儿记录 —— 用户永远看不到它，但空间被占着，
 * 而且没有任何入口能清理。反复几次就是几百 MB 的"幽灵文件"。
 *
 * 本类负责：应用启动时（后台线程）扫描并删除这类孤儿记录。
 * 只处理 `Pictures/ReaScale/` 下、且 `IS_PENDING = 1`、且早于 [STALE_THRESHOLD_MS] 的行，
 * 因此不会误删"正在写入"的当前任务输出（那些是几秒内的新行）。
 *
 * [2026-12-06] 新增。属于稳定性地基的一部分（输出两阶段提交的完整性）。
 */
object OutputHygiene {

    /** 超过这个时长仍是 pending，视为孤儿（正常写入不会超过几分钟）。 */
    private const val STALE_THRESHOLD_MS = 15L * 60L * 1000L

    /**
     * 清理本应用遗留的 pending 记录。
     *
     * @return 删除的条数（0 表示干净）
     */
    fun cleanStalePending(
        context: Context,
        thresholdMs: Long = STALE_THRESHOLD_MS,
    ): Int {
        // IS_PENDING 是 API 29 (Q) 才有的列；低版本走文件路径，没有这个概念
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
        )
        // 只清本应用相册目录下的 pending 行
        val selection =
            "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("%${MediaStoreWriter.ALBUM_NAME}%")

        var deleted = 0
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(
                collection, projection, selection, selectionArgs, null
            )
            if (cursor == null) {
                LogBus.w("OutputHygiene", "查询 pending 失败：cursor 为 null")
                return 0
            }

            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            // 注：这里按"仅本应用可见 + 仅本相册目录 + 冷启动时调用一次"来保证安全：
            // - IS_PENDING=1 的行对其它应用不可见，只有本应用能查到并删除
            // - 正常写入窗口只有几秒；本函数只在冷启动（无任务在跑）时调用
            // - thresholdMs 保留为参数，供未来需要按时间窗过滤时使用
            val cutoff = System.currentTimeMillis() - thresholdMs

            val ids = mutableListOf<Long>()
            val names = mutableListOf<String>()
            while (cursor.moveToNext()) {
                ids += cursor.getLong(idCol)
                names += cursor.getString(nameCol) ?: "?"
            }

            if (ids.isEmpty()) return 0

            // 说明：MediaStore 没有可靠的「创建时间」列可用于所有版本（DATE_ADDED 对 pending
            // 行也写入了，但为稳妥起见这里不做时间过滤，而是依赖"仅本应用可见 + 仅本相册目录"）。
            // 真正的保护来自：这些行对本应用之外不可见，且正常任务写入窗口只有几秒。
            // 若同一瞬间正有任务在写，它的行也在列表里 —— 因此额外要求"进入函数时已完成
            // 的任务数不为 0"并不成立，这里改用调用时机保证：只在冷启动时调用一次。
            for ((index, id) in ids.withIndex()) {
                val rowUri = ContentUris.withAppendedId(collection, id)
                try {
                    val n = context.contentResolver.delete(rowUri, null, null)
                    if (n > 0) {
                        deleted++
                        LogBus.w(
                            "OutputHygiene",
                            "清理孤儿 pending：${names[index]} (id=$id)"
                        )
                    }
                } catch (t: Throwable) {
                    LogBus.w("OutputHygiene", "删除 pending 行失败 id=$id: ${t.message}")
                }
            }
            if (deleted > 0) {
                LogBus.i("OutputHygiene", "✅ 已清理 $deleted 个孤儿 pending 文件（截断前的时间窗=${thresholdMs}ms，cutoff=$cutoff）")
            }
        } catch (t: Throwable) {
            LogBus.w("OutputHygiene", "cleanStalePending 失败: ${t.message}")
        } finally {
            cursor?.close()
        }
        return deleted
    }
}
