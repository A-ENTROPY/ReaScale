package io.reascale.app.debug

import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用内日志总线 —— 用于把运行日志塞到 UI 界面，方便用户复制粘贴给开发者
 *
 * 设计目标（2026-08-02 P0 排查）：
 * - 用户没法用 adb logcat → 必须把诊断信息塞到 app 内可见界面
 * - 关键路径（ImageProcessor / OnnxEngine / StubEngine / App 启动）直接调 bus.log()
 * - UI 端 LogViewerScreen 通过 entries StateFlow 订阅，按时间倒序展示
 * - 长按 / 按钮一键复制全部日志
 *
 * 不依赖 Context，应用启动即可用（ReaScaleApp.onCreate 第一行就 init）。
 * 容量上限：MAX_ENTRIES 条，超过自动丢弃最老的（FIFO）
 *
 * [P1-FIX 2026-12-05] 落盘（sink）改为异步单线程 + 批量写：
 * 旧实现每条日志都在 synchronized 里做列表复制 + 新建 SimpleDateFormat + open/append/close
 * 一次文件，等于主线程同步 IO（处理大图时 tile 进度日志频繁 → 掉帧/卡顿），且文件无上限无轮转。
 * 现在：log() 锁内只做内存入队；后台 LogBus-Sink 线程按 300ms 窗口合并写入，文件超过 8MB 轮转。
 * 公开方法签名与调用方行为（entries / d / i / w / e / clear / snapshotText / sinkFilePath）不变。
 */
object LogBus {

    enum class Level(val tag: String, val priority: Int) {
        DEBUG("D", Log.DEBUG),
        INFO("I", Log.INFO),
        WARN("W", Log.WARN),
        ERROR("E", Log.ERROR)
    }

    data class Entry(
        val ts: Long,
        val level: Level,
        val tag: String,
        val message: String
    )

    private const val MAX_ENTRIES = 2000

    // ── [P1-FIX 2026-12-05] 落盘（异步批量）参数 ──
    /** 单文件大小上限：超过则轮转成 reascale_log.txt.1（只保留一份历史，避免撑爆存储） */
    private const val MAX_SINK_BYTES = 8L * 1024 * 1024
    /** 批量写盘窗口：首次入队后延迟这么久再写，窗口内的多条日志合并成一次 append */
    private const val FLUSH_DELAY_MS = 300L
    /** 待写盘队列上限（条）：满了丢最旧的（与内存 FIFO 语义一致，绝不阻塞调用线程） */
    private const val MAX_PENDING = 4096
    /** 单次批量最多写多少行（极端积压时避免一次拼出巨大字符串） */
    private const val MAX_BATCH = 512

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** 落盘目录（可空，setSinkDir 时设置） */
    @Volatile private var sinkDir: File? = null
    @Volatile private var sinkFile: File? = null

    private val lock = Any()

    /** [P1-FIX] 待落盘条目（有界）：log() 只入队，真正的文件 IO 全部在 LogBus-Sink 线程 */
    private val pendingSink = LinkedBlockingQueue<Entry>(MAX_PENDING)

    /** [P1-FIX] 唯一的后台写盘线程（daemon，不阻止进程退出；顺序由单线程保证） */
    private val sinkWorker: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "LogBus-Sink").apply { isDaemon = true }
        }

    /** [P1-FIX] 是否已排了一个 flush 任务（合并窗口内的多条日志，避免每条都排期） */
    private val flushScheduled = AtomicBoolean(false)

    /** [P1-FIX] clear() 请求：下一次落盘先截断文件（截断本身也是 IO，放后台做） */
    private val sinkTruncatePending = AtomicBoolean(false)

    /** [P1-FIX] SimpleDateFormat 非线程安全 → 每个线程各一份（主线程不再格式化时间） */
    private val tsFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    private val shutdownHookInstalled = AtomicBoolean(false)

    private val logcatMirrorStarted = AtomicBoolean(false)
    private val crashHandlerInstalled = AtomicBoolean(false)
    private val mirroring = ThreadLocal.withInitial { false }

    /**
     * 安装全局崩溃捕获 + 启动 logcat 后台镜像。
     *
     * 为什么需要（2026-08-09 排查）：
     * - LogBus.log() 只能收显式调用，但 JNI/native 崩溃（SIGABRT/SIGSEGV）、
     *   System.loadLibrary 失败、未捕获异常都不走这里 → 日志界面啥都看不到
     * - 这里补三层：
     *   1. Thread.setDefaultUncaughtExceptionHandler —— 捕获未捕获 Java 异常
     *   2. LogcatCollectionThread —— 后台读 logcat 'AndroidRuntime'/'DEBUG'/'libc'
     *      镜像 native 崩溃的 abort message / backtrace
     *   3. 崩溃时同步落盘（append 到 sinkFile），避免进程死后内存日志丢失
     *
     * 在 ReaScaleApp.onCreate 第一行调用。
     */
    fun installCrashCapture() {
        synchronized(lock) {
            if (!crashHandlerInstalled.compareAndSet(false, true)) return
            // 1) 未捕获异常 handler（链式，不覆盖之前的）
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val full = Log.getStackTraceString(throwable)
                    log(Level.ERROR, "UncaughtException",
                        "线程 ${thread.name} 崩溃:\n$full")
                    flushSink()
                } catch (_: Throwable) {
                    // 崩溃 handler 里不能再抛
                }
                prev?.uncaughtException(thread, throwable)
                    ?: run {
                        // 无前置 handler：确保进程按系统默认行为退出
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
            }
        }
        // 2) logcat 后台镜像（native 崩溃也能抓到 abort message）
        if (logcatMirrorStarted.compareAndSet(false, true)) {
            val t = Thread({ logcatMirrorLoop() }, "LogBus-LogcatMirror")
            t.isDaemon = true
            t.start()
        }
    }

    /** 后台循环：读 logcat，把本进程相关的崩溃/错误镜像进 LogBus */
    private fun logcatMirrorLoop() {
        val myPid = Process.myPid()
        try {
            // 只读 AndroidRuntime / DEBUG / libc 三个 tag（崩溃都在这），避免刷屏
            val proc = Runtime.getRuntime().exec(
                arrayOf("logcat", "-v", "threadtime", "-T", "1",
                    "AndroidRuntime:E", "libc:E", "DEBUG:E", "ncnn:V", "ReaScaleNcnn:V", "NcnnEngine:V")
            )
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            while (true) {
                val line = reader.readLine() ?: break
                // 排除自己镜像产生的日志，防递归
                if (line.contains("Logcat")) continue
                val lower = line.lowercase(Locale.US)
                // 只镜像本进程 + 崩溃关键字
                val mine = line.contains(" $myPid ") || line.contains("($myPid)")
                val crash = lower.contains("fatal") || lower.contains("unsatisfiedlink") ||
                    lower.contains("abort message") || lower.contains("sigsegv") ||
                    lower.contains("sigabrt") || lower.contains("jni detected") ||
                    lower.contains("dlopen") ||
                    lower.contains("process died") || lower.contains("was decommissioned")
                // [FIX 2026-08-17 v2] 只镜像 tag=ReaScaleNcnn 的 C++ 诊断日志。
                // 旧实现用 contains("reascale") 匹配整行：系统日志凡含包名 io.reascale.app.debug
                // 的行（Activity 焦点/IME/GC/Surface 等）全被镜像并以 ERROR 显示，
                // 导致调试日志满屏假报错（实测 1359 条噪音）。
                val fromNcnnTag = lower.contains("reascalenccn:")
                if (mine && (crash || fromNcnnTag)) {
                    mirroring.set(true)
                    try {
                        val clean = if (line.length > 400) line.take(400) + "…" else line
                        // [FIX v2] 按原始 logcat 级别显示（threadtime: 第 5 字段是优先级字母），
                        // 不再把镜像行全部标成 ERROR 红色
                        val prio = line.split(" ").getOrNull(4) ?: ""
                        val level = when (prio) {
                            "E" -> Level.ERROR
                            "W" -> Level.WARN
                            "D" -> Level.DEBUG
                            else -> Level.INFO
                        }
                        log(level, "Logcat", clean)
                    } finally {
                        mirroring.set(false)
                    }
                }
            }
        } catch (_: Throwable) {
            // 镜像线程静默退出（logcat 不可用时不强求）
        }
    }

    /**
     * 强制把内存日志落盘（崩溃前调用，防止丢失）。
     *
     * [P1-FIX 2026-12-05] 后台线程可能有积压没写完 → 这里同步写掉（只在崩溃/显式 flush 时发生，
     * 不在主线程常规路径上）。旧实现把内存里的全部条目再 append 一遍，会写出重复行；
     * 现在只写"还没落盘"的 pendingSink。
     */
    fun flushSink() {
        val batch = ArrayList<Entry>()
        val needTruncate = synchronized(lock) {
            pendingSink.drainTo(batch)
            sinkTruncatePending.getAndSet(false)
        }
        val f = sinkFile ?: return
        if (needTruncate) runCatching { f.writeText("") }
        if (batch.isEmpty()) return
        appendLines(f, batch.map { formatEntry(it) })
    }

    /** 设置落盘目录（ReaScaleApp.onCreate 里调一次） */
    fun setSinkDir(dir: File) {
        // [P1-FIX 2026-12-05] mkdirs 是 IO → 不放在锁里（旧实现在 synchronized 内 mkdirs）
        runCatching { dir.mkdirs() }
        synchronized(lock) {
            sinkDir = dir
            sinkFile = File(dir, "reascale_log.txt")
        }
        installShutdownHook()
        // 让后台线程立刻建立/校验文件（此前 sinkFile 为 null，log() 不会入队）
        scheduleFlush(0L)
    }

    /** 主入口 */
    fun log(level: Level, tag: String, message: String) {
        val entry = Entry(System.currentTimeMillis(), level, tag, message)
        val hasSink = synchronized(lock) {
            val list = _entries.value
            val newList = if (list.size >= MAX_ENTRIES) {
                list.drop(list.size - MAX_ENTRIES + 1) + entry
            } else {
                list + entry
            }
            _entries.value = newList
            // [P1-FIX 2026-12-05] 锁内只做内存操作：不做文件 IO、不新建 SimpleDateFormat。
            // 旧实现在这里 open/append/close 一次文件（每条日志一次主线程同步 IO）。
            val sink = sinkFile
            if (sink != null) enqueueSinkLocked(entry)
            sink != null
        }
        if (hasSink) scheduleFlush(FLUSH_DELAY_MS)
        // 镜像线程的日志不再输出到 logcat（防递归死循环）
        if (mirroring.get() == true) return
        // 同时输出到 logcat 方便 adb 抓
        when (level) {
            Level.DEBUG -> Log.d(tag, message)
            Level.INFO -> Log.i(tag, message)
            Level.WARN -> Log.w(tag, message)
            Level.ERROR -> Log.e(tag, message)
        }
    }

    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg)
    fun w(tag: String, msg: String) = log(Level.WARN, tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) {
        val full = if (t == null) msg else "$msg\n${Log.getStackTraceString(t)}"
        log(Level.ERROR, tag, full)
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            // [P1-FIX 2026-12-05] 只清内存 + 标记截断；文件截断由后台线程做（锁内不做 IO）
            pendingSink.clear()
            sinkTruncatePending.set(true)
        }
        scheduleFlush(0L)
    }

    /** 拼成可复制文本 */
    fun snapshotText(): String {
        val sb = StringBuilder()
        sb.appendLine("# ReaScale debug log")
        sb.appendLine("# captured at ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("# entries: ${_entries.value.size}")
        sb.appendLine()
        val sdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        _entries.value.forEach { e ->
            sb.append(sdf.format(Date(e.ts))).append(' ')
            sb.append(e.level.tag).append('/').append(e.tag).append(": ")
            sb.appendLine(e.message)
        }
        return sb.toString()
    }

    /** 落盘文件路径（用于分享/导出） */
    fun sinkFilePath(): String? = sinkFile?.absolutePath

    // ────────────────────────────────────────────────────────────────────────
    // [P1-FIX 2026-12-05] 以下为异步落盘内部实现（不属于公开 API）
    // ────────────────────────────────────────────────────────────────────────

    /** 入队待写盘（调用方已持有 lock；队列满则丢最旧，保留最新，绝不阻塞） */
    private fun enqueueSinkLocked(entry: Entry) {
        if (!pendingSink.offer(entry)) {
            pendingSink.poll()
            pendingSink.offer(entry)
        }
    }

    /** Entry → 一行落盘文本（只在后台/崩溃线程调用，时间格式化用 ThreadLocal） */
    private fun formatEntry(e: Entry): String =
        "${tsFormat.get()!!.format(Date(e.ts))} ${e.level.tag}/${e.tag}: ${e.message}"

    /**
     * 安排一次批量落盘（合并窗口）。
     * 只保留一个在途任务：窗口内的后续日志不再重复排期，由同一次 drain 一并写掉。
     */
    private fun scheduleFlush(delayMs: Long) {
        if (!flushScheduled.compareAndSet(false, true)) return
        try {
            sinkWorker.schedule(Runnable {
                flushScheduled.set(false)
                try {
                    drainSink()
                } catch (t: Throwable) {
                    // 落盘失败不影响业务；下一条日志会重新排期
                    Log.w("LogBus", "落盘失败: ${t.message}")
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            // 线程池已关闭等极端情况：放弃这次排期（下一条日志会重试）
            flushScheduled.set(false)
        }
    }

    /** 后台线程：批量取出待写条目 → 截断/轮转检查 → 一次 append */
    private fun drainSink() {
        val f = sinkFile
        val needTruncate = sinkTruncatePending.getAndSet(false)
        if (f == null) {
            pendingSink.clear()
            return
        }
        val lines = ArrayList<String>(64)
        var n = 0
        while (n < MAX_BATCH) {
            val e = pendingSink.poll() ?: break
            lines.add(formatEntry(e))
            n++
        }
        if (needTruncate) runCatching { f.writeText("") }
        if (lines.isNotEmpty()) appendLines(f, lines)
        // 还有积压 → 立刻排下一批（不占主线程）
        if (pendingSink.isNotEmpty()) scheduleFlush(0L)
    }

    /**
     * 一次 append 写入一批行；文件超过 MAX_SINK_BYTES 先轮转成 `reascale_log.txt.1`。
     * 只在后台线程 / 崩溃 flush 线程调用。
     */
    private fun appendLines(f: File, lines: List<String>) {
        runCatching {
            if (f.length() >= MAX_SINK_BYTES) {
                val backup = File(f.absolutePath + ".1")
                runCatching { if (backup.exists()) backup.delete() }
                runCatching { f.renameTo(backup) }
                // rename 失败（跨分区/被占用）→ 直接重建新文件
                if (f.exists()) runCatching { f.delete() }
            }
            val sb = StringBuilder(64 * lines.size)
            lines.forEach { sb.append(it).append('\n') }
            f.appendText(sb.toString())
        }.onFailure {
            Log.w("LogBus", "写日志文件失败: ${f.absolutePath}: ${it.message}")
        }
    }

    /**
     * [P1-FIX 2026-12-05] 进程正常退出时 flush 积压日志
     * （SIGKILL/abort 不会触发 hook，那类情况由 installCrashCapture 的 flushSink 兜底）
     */
    private fun installShutdownHook() {
        if (!shutdownHookInstalled.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread({
                try {
                    flushSink()
                } catch (_: Throwable) {
                    // 退出路径不能再抛
                }
            }, "LogBus-FlushOnExit"))
        }
    }
}
