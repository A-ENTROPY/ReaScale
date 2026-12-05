package io.reascale.app.ui

import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.reascale.app.ReaScaleApp
import io.reascale.app.core.imageio.PhotoPicker
import io.reascale.app.data.AppSettings
import io.reascale.app.ui.theme.ReaScaleTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * ReaScale 唯一 Activity。
 *
 * 2026-08-01 systematic-debugging 闪退根治：
 * - PhotoPicker.registerMultiPicker(maxItems=500) 在某些设备上 launch 时崩
 *   改为使用 Activity 直接注册（更安全）+ maxItems=30
 * - 全链路 try-catch 把任何崩溃转为 log
 */
class MainActivity : ComponentActivity() {

    /**
     * [P0-B 2026-12-05] 主 CTA 直连系统相册选择器。
     *
     * 原实现：点主按钮 → AlertDialog「选择图片来源」三选一（扫描文件夹 / 文件管理器 / 相册），
     * 最常用的"相册"被塞进 confirmButton 槽位，普通用户看不懂 → 主漏斗断裂。
     * 现在主 CTA 一步直达 PhotoPicker（系统相册选择器）。
     *
     * [P0-B 2026-12-05] 同时移除 KeepAliveService（保活型前台服务，Play 政策不允许）：
     * 选图前不再启动前台服务，所有 startKeepAlive/stopKeepAlive 调用点已删除。
     */
    private fun startPickFromGallery() {
        try {
            pickImagesLauncher?.launch(
                androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                )
            ) ?: Log.e("MainActivity", "launcher null!")
        } catch (t: Throwable) {
            Log.e("MainActivity", "picker launch failed", t)
        }
    }

    private var pickImagesLauncher: androidx.activity.result.ActivityResultLauncher<androidx.activity.result.PickVisualMediaRequest>? = null
    // [FIX 2026-08-25] 文件管理器：显式调起用户安装的第三方文件管理器 app
    // （GET_CONTENT 在 ColorOS 被 PhotoPicker 劫持、SAF DocumentsUI 限制多）
    private var filePickerLauncher: androidx.activity.result.ActivityResultLauncher<android.content.Intent>? = null
    // [BATCH-FIX 2026-08-29] 文件夹选择器（SAF tree）
    private var treePickerLauncher: androidx.activity.result.ActivityResultLauncher<Uri?>? = null
    // 待启动的第三方文件管理器列表（点"文件管理器"后填充，弹选择框）
    private var fmCandidates by androidx.compose.runtime.mutableStateOf<List<android.content.pm.ResolveInfo>>(emptyList())
    // [BATCH-FIX 2026-08-29] 文件夹扫描状态（类成员：treePicker 回调与 Compose 共用）
    private var showFolderInputDialog by androidx.compose.runtime.mutableStateOf(false)
    private var folderScanBusy by androidx.compose.runtime.mutableStateOf(false)
    private var folderScanResult by androidx.compose.runtime.mutableStateOf("")
    /** 已选目录（SAF tree，持久授权后保存；重启后从 SharedPreferences 恢复） */
    private var scanTreeUri: Uri? by androidx.compose.runtime.mutableStateOf(null)
    /** 扫描结果（待用户确认后添加） */
    private var scanFoundUris: List<Uri> by androidx.compose.runtime.mutableStateOf(emptyList())

    /** [RELIABILITY-FIX] 目录授权持久化：重启后无需重新授权，扫描数量稳定 */
    private fun persistScanTree(uri: Uri) {
        getSharedPreferences("reascale_prefs", MODE_PRIVATE)
            .edit().putString("scan_tree_uri", uri.toString()).apply()
    }

    private fun loadScanTree() {
        val s = getSharedPreferences("reascale_prefs", MODE_PRIVATE)
            .getString("scan_tree_uri", null)
        if (s != null) {
            runCatching {
                val uri = Uri.parse(s)
                // 校验授权仍有效
                contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            }.getOrNull()?.let {
                if (it) scanTreeUri = Uri.parse(s)
            }
        }
    }

    /** [CRASH-FIX 2026-08-29] 返回前台（含选图返回）重置软启动窗口，摊平处理峰值 */
    override fun onResume() {
        super.onResume()
        runCatching {
            ReaScaleApp.get().queueRunner.notifyForeground()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        installCrashLogger()

        Log.i("MainActivity", "onCreate start")

        // [FIX 2026-08-17] Android 13+ 通知权限（前台服务通知需要）
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        // 直接在 Activity 上注册 launcher（不通过 PhotoPicker 封装）—— 更稳
        try {
            pickImagesLauncher = registerForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(
                    maxItems = 30  // 系统 PhotoPicker 实际硬上限 30
                )
            ) { uris ->
                Log.i("MainActivity", "picker result: ${uris.size} uris")
                if (uris.isEmpty()) return@registerForActivityResult
                try {
                    val app = ReaScaleApp.get()
                    lifecycleScope.launch {
                        try {
                            val settings = app.settingsRepository.settingsFlow.first()
                            // [FIX 2026-08-16] 放大倍数从引擎参数读取（用户可调）
                            val engineParams = app.paramsRepository.get(settings.defaultEngineId)
                            val targetScale = if (engineParams.targetScale.enabled) {
                                engineParams.targetScale.value
                            } else {
                                engineParams.targetScale.effective()
                            }
                            handlePickedImages(
                                context = this@MainActivity,
                                uris = uris,
                                engineId = settings.defaultEngineId,
                                targetScale = targetScale,
                                settings = settings
                            )
                        } catch (t: Throwable) {
                            Log.e("MainActivity", "picker handler inner failed", t)
                        }
                    }
                } catch (t: Throwable) {
                    Log.e("MainActivity", "picker handler outer failed", t)
                }
            }
            Log.i("MainActivity", "launcher registered")
        } catch (t: Throwable) {
            Log.e("MainActivity", "register launcher failed", t)
        }

        // [BATCH-FIX 2026-08-29] 文件夹选择器（SAF tree 一次性授权，之后 app 内扫描）
        try {
            treePickerLauncher = registerForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
            ) { treeUri ->
                if (treeUri == null) return@registerForActivityResult
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (t: Throwable) {
                    Log.w("MainActivity", "takePersistableUriPermission failed", t)
                }
                // [MANUAL-FIX 2026-08-29] 只保存目录，不自动扫描/入队（用户手动点"扫描"/"添加"）
                scanTreeUri = treeUri
                scanFoundUris = emptyList()
                folderScanResult = "已选择文件夹，点「扫描」查找图片"
                showFolderInputDialog = true
            }
            Log.i("MainActivity", "tree picker launcher registered")
            loadScanTree() // [RELIABILITY-FIX] 恢复上次授权的扫描目录
        } catch (t: Throwable) {
            Log.e("MainActivity", "register tree picker failed", t)
        }

                // [FIX 2026-08-25] 文件管理器：通用 StartActivityForResult launcher。
        // 点"文件管理器"时查询设备上能处理 image/* 的第三方文件管理器
        // （排除系统 DocumentsUI/PhotoPicker），弹选择框显式调起。
        try {
            filePickerLauncher = registerForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
            ) { res ->
                val uris = mutableListOf<android.net.Uri>()
                res.data?.let { data ->
                    // 多选：clipData；单选：data
                    val clip = data.clipData
                    if (clip != null) {
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i).uri?.let { uris.add(it) }
                        }
                    } else {
                        data.data?.let { uris.add(it) }
                    }
                }
                if (uris.isEmpty()) return@registerForActivityResult
                // 第三方管理器返回的 URI 是临时读权限：复制到内部缓存防丢失
                lifecycleScope.launch(Dispatchers.IO) {
                    val fileUris = uris.mapIndexedNotNull { i, uri ->
                        runCatching {
                            val mime = contentResolver.getType(uri)
                            val ext = when {
                                mime == null -> "jpg"
                                mime.contains("png", true) -> "png"
                                mime.contains("webp", true) -> "webp"
                                else -> "jpg"
                            }
                            val dest = java.io.File(cacheDir, "picked/${System.currentTimeMillis()}_$i.$ext").apply {
                                parentFile?.mkdirs()
                            }
                            contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { output -> input.copyTo(output) }
                            }
                            android.net.Uri.fromFile(dest)
                        }.getOrNull().also { if (it == null) Log.w("MainActivity", "copy failed for uri=$i") }
                    }
                    if (fileUris.isNotEmpty()) {
                        try {
                            val app = ReaScaleApp.get()
                            val settings = app.settingsRepository.settingsFlow.first()
                            val engineParams = app.paramsRepository.get(settings.defaultEngineId)
                            val targetScale = if (engineParams.targetScale.enabled) {
                                engineParams.targetScale.value
                            } else {
                                engineParams.targetScale.effective()
                            }
                            handlePickedImages(
                                context = this@MainActivity,
                                uris = fileUris,
                                engineId = settings.defaultEngineId,
                                targetScale = targetScale,
                                settings = settings
                            )
                        } catch (t: Throwable) {
                            Log.e("MainActivity", "file picker handler failed", t)
                        }
                    }
                }
            }
            Log.i("MainActivity", "file picker launcher registered (StartActivityForResult)")
        } catch (t: Throwable) {
            Log.e("MainActivity", "register file picker failed", t)
        }

        // [2026-12-06] 输出卫生：清理上次进程被杀时遗留的 MediaStore 孤儿 pending 记录。
        // 那些文件对用户不可见却占空间（IS_PENDING=1 永远没被置 0）。只在本应用可见范围内操作，
        // 且放在冷启动、后台线程执行，不影响首帧。
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                io.reascale.app.core.processing.OutputHygiene.cleanStalePending(this@MainActivity)
            }.onFailure { Log.w("MainActivity", "pending cleanup failed", it) }
        }

        // [P0-A 2026-12-05] 冷启动续跑：进程被杀/重启后，若上次处于"处理中"状态
        // (processingEnabled == true) 且队列仍有未完成任务，自动恢复调度，
        // 不必等用户切到"队列"页手点"全部开始"。
        // （另有 QueueResumeWorker 每 15min 的系统级兜底，二者同源同语义）
        lifecycleScope.launch {
            try {
                val app = ReaScaleApp.get()
                // 等 Application 异步初始化（引擎档案）就绪，最多 8s；QueueRunner 内部也会等，这里避免空转
                var waited = 0
                while (!app.isReady && waited < 8_000) {
                    kotlinx.coroutines.delay(100)
                    waited += 100
                }
                if (app.isReady && app.processingEnabled && app.queueManager.hasOutstanding()) {
                    app.queueRunner.start()
                    Log.i("MainActivity", "cold-start resume: 队列仍有未完成任务，已恢复处理")
                }
            } catch (t: Throwable) {
                Log.w("MainActivity", "cold-start resume failed", t)
            }
        }

        setContent {
            // ⚠️ 注意：ReaScaleApp.get() 不在这里直接调，挪到 lambda 里 + try-catch
            // 防止极小概率 instance 未初始化时闪退
            val settingsFlow = remember {
                try {
                    ReaScaleApp.get().settingsRepository.settingsFlow
                } catch (t: Throwable) {
                    Log.e("MainActivity", "ReaScaleApp.get() failed in composition", t)
                    kotlinx.coroutines.flow.flowOf(AppSettings())
                }
            }
            val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
            var showSourceDialog by remember { mutableStateOf(false) }
            var showFmPickerDialog by remember { mutableStateOf(false) }

            // 查询第三方文件管理器（排除系统 DocumentsUI / PhotoPicker）
            fun queryFileManagers(): List<android.content.pm.ResolveInfo> {
                val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                    type = "image/*"
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                }
                val pm = packageManager
                val resolvers = pm.queryIntentActivities(intent, 0)
                return resolvers.filter {
                    val pkg = it.activityInfo.packageName
                    // 排除系统 SAF/PhotoPicker/图库
                    !pkg.contains("documentsui") &&
                        !pkg.contains("photopicker") &&
                        !pkg.contains("com.google.android.photos") &&
                        !(pkg == "com.android.systemui") &&
                        !pkg.contains("gallery") &&
                        !(pkg == packageName)
                }.distinctBy { it.activityInfo.packageName }
            }

            // [P0-B 2026-12-05] 调起第三方文件管理器（选图前不再启动保活前台服务）
            fun launchFileManager(ri: android.content.pm.ResolveInfo) {
                val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                    type = "image/*"
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                    setClassName(ri.activityInfo.packageName, ri.activityInfo.name)
                }
                try {
                    filePickerLauncher?.launch(intent)
                } catch (t: Throwable) {
                    Log.e("MainActivity", "launch fm failed: ${ri.activityInfo.packageName}", t)
                }
            }

            ReaScaleTheme(settings = settings) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ReaScaleApp(
                        // [P0-B 2026-12-05] 主 CTA 直连系统相册：不再弹「选择图片来源」三选一
                        pickImages = { startPickFromGallery() },
                        // [P0-B-fix 2026-12-05] 队列页「+ 新建批处理」= 批量导入入口
                        // （扫描文件夹 / 第三方文件管理器），保住批量能力不被删成死代码
                        pickMore = { showSourceDialog = true }
                    )

                    // 来源选择对话框
                    if (showSourceDialog) {
                        AlertDialog(
                            onDismissRequest = { showSourceDialog = false },
                            title = { Text("选择图片来源") },
                            text = {
                                androidx.compose.foundation.layout.Column {
                                    Text(
                                        "批量来源：",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    // 扫描文件夹（推荐）：app 内 MediaStore 扫描，无系统选择器
                                    TextButton(onClick = {
                                        showSourceDialog = false
                                        showFolderInputDialog = true
                                    }) {
                                        Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(4.dp))
                                        Text("扫描文件夹（目录路径，推荐）")
                                    }
                                    TextButton(onClick = {
                                        showSourceDialog = false
                                        val fms = queryFileManagers()
                                        if (fms.isEmpty()) {
                                            // 无第三方文件管理器：回退 SAF
                                            try {
                                                filePickerLauncher?.launch(
                                                    android.content.Intent(
                                                        android.content.Intent.ACTION_OPEN_DOCUMENT
                                                    ).apply {
                                                        type = "image/*"
                                                        putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                                                    }
                                                )
                                            } catch (t: Throwable) {
                                                Log.e("MainActivity", "saf fallback failed", t)
                                            }
                                        } else {
                                            fmCandidates = fms
                                            showFmPickerDialog = true
                                        }
                                    }) {
                                        Text("文件管理器（第三方选择器）")
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    showSourceDialog = false
                                    startPickFromGallery()
                                }) {
                                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("相册")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showSourceDialog = false }) { Text("取消") }
                            }
                        )
                    }

                    // [BATCH-FIX 2026-08-29] 文件夹扫描输入框（app 内扫描，无系统选择器）
                    if (showFolderInputDialog) {
                        AlertDialog(
                            onDismissRequest = { if (!folderScanBusy) showFolderInputDialog = false },
                            title = { Text("扫描文件夹") },
                            text = {
                                androidx.compose.foundation.layout.Column {
                                    Text(
                                        "三步操作：① 选择文件夹 → ② 扫描 → ③ 添加到队列。\n" +
                                            "扫描与后续处理全程在应用内进行（含子目录）。",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    // ① 选择文件夹
                                    TextButton(
                                        onClick = {
                                            if (folderScanBusy) return@TextButton
                                            showFolderInputDialog = false
                                            treePickerLauncher?.launch(null)
                                        },
                                        enabled = !folderScanBusy
                                    ) { Text("① 选择文件夹…") }
                                    // ② 扫描
                                    TextButton(
                                        onClick = {
                                            if (folderScanBusy) return@TextButton
                                            val tree = scanTreeUri ?: return@TextButton
                                            folderScanBusy = true
                                            folderScanResult = "正在扫描…"
                                            lifecycleScope.launch(Dispatchers.IO) {
                                                try {
                                                    val uris = io.reascale.app.core.imageio.FolderScanner.scanTree(
                                                        this@MainActivity, tree
                                                    )
                                                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                                                        scanFoundUris = uris
                                                        folderScanResult = "找到 ${uris.size} 张图片，点「添加」入队"
                                                    }
                                                } catch (t: Throwable) {
                                                    Log.e("MainActivity", "scan failed", t)
                                                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                                                        folderScanResult = "扫描失败: ${t.message}"
                                                    }
                                                } finally {
                                                    kotlinx.coroutines.withContext(Dispatchers.Main) { folderScanBusy = false }
                                                }
                                            }
                                        },
                                        enabled = !folderScanBusy && scanTreeUri != null
                                    ) { Text(if (folderScanBusy) "扫描中…" else "② 扫描该文件夹") }
                                    // ③ 添加到队列
                                    TextButton(
                                        onClick = {
                                            val uris = scanFoundUris
                                            if (uris.isEmpty()) return@TextButton
                                            showFolderInputDialog = false
                                            lifecycleScope.launch {
                                                val settingsNow = runCatching {
                                                    ReaScaleApp.get().settingsRepository.settingsFlow.first()
                                                }.getOrNull()
                                                val engineId = settingsNow?.defaultEngineId ?: "builtin_realesrgan_x2plus"
                                                val targetScale = settingsNow?.let { s ->
                                                    val ep = runCatching { ReaScaleApp.get().paramsRepository.get(s.defaultEngineId) }.getOrNull()
                                                    val ts = ep?.targetScale
                                                    if (ts != null && ts.enabled) ts.value else ts?.effective()
                                                } ?: 4
                                                handlePickedImages(
                                                    context = this@MainActivity,
                                                    uris = uris,
                                                    engineId = engineId,
                                                    targetScale = targetScale,
                                                    settings = settingsNow ?: io.reascale.app.data.AppSettings()
                                                )
                                            }
                                        },
                                        enabled = scanFoundUris.isNotEmpty() && !folderScanBusy
                                    ) { Text("③ 添加到队列（${scanFoundUris.size} 张）") }
                                    if (folderScanResult.isNotEmpty()) {
                                        Spacer(Modifier.height(8.dp))
                                        Text(folderScanResult, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            },
                            confirmButton = {},
                            dismissButton = {
                                TextButton(onClick = { if (!folderScanBusy) showFolderInputDialog = false }) { Text("取消") }
                            }
                        )
                    }

                    // [KILL-LOOP-FIX 2026-08-29] 被杀循环引导（系统反复清理后台进程）
                    var showKillGuide by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        runCatching {
                            if (ReaScaleApp.get().killLoopDetected) showKillGuide = true
                        }
                    }
                    if (showKillGuide) {
                        AlertDialog(
                            onDismissRequest = { showKillGuide = false },
                            title = { Text("系统正在反复清理 ReaScale") },
                            text = {
                                Text(
                                    "检测到手机系统在清理本应用进程（常见于 MIUI/ZUI 省电策略）。\n\n" +
                                        "请按以下步骤让批量处理稳定运行（一次设置永久生效）：\n" +
                                        "1. 打开最近任务，向下拉住 ReaScale 卡片（出现锁图标 🔒）\n" +
                                        "2. 设置 → 应用 → ReaScale → 后台运行权限：允许\n" +
                                        "3. 设置 → 省电与电池 → ReaScale → 无限制\n\n" +
                                        "设置后未完成的任务仍会自动恢复（系统调度兜底已开启）。"
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = { showKillGuide = false }) { Text("知道了") }
                            }
                        )
                    }

                    // 第三方文件管理器选择框
                    if (showFmPickerDialog) {
                        AlertDialog(
                            onDismissRequest = { showFmPickerDialog = false },
                            title = { Text("选择文件管理器") },
                            text = {
                                androidx.compose.foundation.lazy.LazyColumn {
                                    items(fmCandidates.size) { i ->
                                        val ri = fmCandidates[i]
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    showFmPickerDialog = false
                                                    launchFileManager(ri)
                                                }
                                                .padding(vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                ri.loadLabel(packageManager).toString(),
                                                style = MaterialTheme.typography.bodyLarge
                                            )
                                        }
                                    }
                                }
                            },
                            confirmButton = {},
                            dismissButton = {
                                TextButton(onClick = { showFmPickerDialog = false }) { Text("取消") }
                            }
                        )
                    }
                }
            }
        }
    }

    /**
     * 顶层 appScope 由 ReaScaleApp 持有，但 Compose 重组可能频繁触发访问。
     * 用 try-catch 包了一层：如果 ReaScaleApp instance 异常未初始化，这里吞掉。
     */
    private fun appScopeDummyFlow() = try {
        ReaScaleApp.get().settingsRepository.settingsFlow
    } catch (t: Throwable) {
        Log.e("MainActivity", "ReaScaleApp.get() failed in composition", t)
        kotlinx.coroutines.flow.flowOf(AppSettings())
    }

    /**
     * 全局未捕获异常兜底：把崩溃打到 logcat，避免 ANR 静默
     */
    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.e("ReaScaleCrash", "uncaught exception on thread ${t.name}", e)
            prev?.uncaughtException(t, e)
        }
    }
}
