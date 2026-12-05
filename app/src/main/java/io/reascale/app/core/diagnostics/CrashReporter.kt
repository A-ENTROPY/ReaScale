package io.reascale.app.core.diagnostics

import android.content.Context
import android.os.Build
import android.util.Log
import io.reascale.app.debug.LogBus
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地崩溃捕获（可观测性的最小可用形态）。
 *
 * 为什么需要它：此前全项目只有一个往 logcat 打日志的 handler —— 用户手机上的崩溃
 * **完全不可见**：开发者拿不到栈，用户只能口头说"闪退了"。这在商业级标准下是不可接受的
 * （Google Play vitals 的用户感知崩溃率、ANR 率都无从度量）。
 *
 * 本类在**不引入任何第三方 SDK、不联网**的前提下做到三件事：
 * 1. 未捕获异常落盘到 `filesDir/crash/crash_<时间戳>.txt`
 * 2. 报告里附带**崩溃前最后一段应用日志**（LogBus 快照）—— 这是排查的关键上下文
 * 3. 只保留最近 [MAX_REPORTS] 份，用户可在「调试日志」页一键复制/分享给开发者
 *
 * 升级路径：接入 Crashlytics / Sentry 时，把 [install] 里的写文件保留，另加一条上报即可；
 * 崩溃报告的字段（时间/版本/机型/栈/日志）已经是对齐各家的最小集合。
 *
 * [2026-12-06] 新增，属稳定性地基「崩溃可见性」。
 */
object CrashReporter {

    private const val TAG = "CrashReporter"
    private const val DIR_NAME = "crash"
    private const val MAX_REPORTS = 10

    @Volatile
    private var installed = false

    /** 在 Application.onCreate 尽早调用（越早越能覆盖启动期崩溃）。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeReport(appContext, thread, throwable)
            } catch (t: Throwable) {
                Log.e(TAG, "write crash report failed", t)
            }
            // 交回原 handler（系统默认行为：弹崩溃对话框 / 结束进程）
            try {
                previous?.uncaughtException(thread, throwable)
            } catch (t: Throwable) {
                Log.e(TAG, "previous handler failed", t)
            }
        }
        Log.i(TAG, "crash reporter installed")
    }

    private fun crashDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun writeReport(context: Context, thread: Thread, throwable: Throwable) {
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("=== ReaScale crash report ===")
        sb.appendLine("time      : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}")
        sb.appendLine("thread    : ${thread.name}")
        sb.appendLine("device    : ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT}, ${Build.VERSION.RELEASE})")
        sb.appendLine("abi       : ${Build.SUPPORTED_ABIS.joinToString(",")}")
        sb.appendLine("app       : ${appVersion(context)}")
        sb.appendLine()
        sb.appendLine("--- stacktrace ---")
        sb.appendLine(throwable.stackTraceToString())
        sb.appendLine("--- cause chain ---")
        var cause = throwable.cause
        var depth = 0
        while (cause != null && depth < 8) {
            sb.appendLine("cause[$depth]: ${cause::class.java.name}: ${cause.message}")
            cause = cause.cause
            depth++
        }
        sb.appendLine()
        sb.appendLine("--- recent app logs (crash includes last lines) ---")
        sb.appendLine(runCatching { LogBus.snapshotText() }.getOrElse { "(log snapshot unavailable: ${it.message})" })

        val file = File(crashDir(context), "crash_$ts.txt")
        file.writeText(sb.toString())
        trimOldReports(context)
        Log.e(TAG, "crash report saved: ${file.name}")
    }

    private fun trimOldReports(context: Context) {
        runCatching {
            val reports = list(context)
            if (reports.size > MAX_REPORTS) {
                reports.drop(MAX_REPORTS).forEach { it.delete() }
            }
        }
    }

    /** 最新在前 */
    fun list(context: Context): List<File> =
        crashDir(context).listFiles()?.sortedByDescending { it.name } ?: emptyList()

    fun count(context: Context): Int = list(context).size

    /** 打包所有报告为一段文本（用于复制/分享给开发者）。 */
    fun snapshot(context: Context): String {
        val files = list(context)
        if (files.isEmpty()) return "(没有崩溃报告)"
        return files.joinToString("\n\n") { f ->
            runCatching { f.readText() }.getOrElse { "(读取失败 ${f.name}: ${it.message})" }
        }
    }

    fun clear(context: Context): Int {
        var n = 0
        list(context).forEach { if (it.delete()) n++ }
        return n
    }

    private fun appVersion(context: Context): String = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    }.getOrElse { "unknown" }
}
