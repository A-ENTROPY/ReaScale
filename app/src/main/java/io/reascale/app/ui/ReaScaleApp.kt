package io.reascale.app.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Queue
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.core.imageio.ImageProbe
import io.reascale.app.data.EncodeOptions
import io.reascale.app.data.ImageJob
import io.reascale.app.data.UpscalePlan
import io.reascale.app.ui.screen.EngineConfigScreen
import io.reascale.app.ui.screen.EnginePickerScreen
import io.reascale.app.ui.screen.HomeScreen
import io.reascale.app.ui.screen.LogViewerScreen
import io.reascale.app.ui.screen.QueueScreen
import io.reascale.app.ui.screen.ResultScreen
import io.reascale.app.ui.screen.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 4 Tab 根容器（Design.md §30.8.2 / §30.16：底部导航永远可见）。
 * M1: 接入 PhotoPicker 真实回调，把选中的图批量入队。
 */
private enum class Tab(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
) {
    Home("home",     R.string.nav_home,     Icons.Outlined.Home),
    Queue("queue",    R.string.nav_queue,    Icons.Outlined.Queue),
    Engines("engines", R.string.nav_engines, Icons.Outlined.Memory),
    Settings("settings", R.string.nav_settings, Icons.Outlined.Settings),
}

@Composable
fun ReaScaleApp(
    pickImages: () -> Unit,
    // [P0-B-fix 2026-12-05] 次级导入入口：首屏主 CTA 直达系统相册，
    // 批量场景（扫描文件夹 / 第三方文件管理器）挂到队列页「+ 新建批处理」，
    // 避免删掉三来源弹窗后"扫描文件夹"这个核心批量能力变成不可达的死代码。
    pickMore: () -> Unit = pickImages
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    // [P0 2026-12-05] 对比页要"全屏"看图：只在这一条路由隐藏底部导航
    // （route 是路由模板 "result/{jobId}"，所以按前缀判断；返回箭头仍可达，其他页行为不变）
    val isResultRoute = currentRoute?.startsWith("result/") == true

    val app = ReaScaleApp.get()
    val queueJobs = app.queueManager.jobs
    val scope = rememberCoroutineScope()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!isResultRoute) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp
                ) {
                    Tab.entries.forEach { tab ->
                        val selected = currentRoute == tab.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon  = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Tab.Home.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Tab.Home.route) {
                HomeScreen(
                    queueJobs = queueJobs,
                    onPickImages = pickImages,
                    onOpenQueue = { navController.navigate(Tab.Queue.route) },
                    onOpenEngines = { navController.navigate(Tab.Engines.route) },
                    onOpenSettings = { navController.navigate(Tab.Settings.route) }
                )
            }
            composable(Tab.Queue.route)    {
                QueueScreen(
                    jobs = queueJobs,
                    onPickImages = pickMore,
                    // [P0 2026-12-05] 已完成卡片 → 应用内「处理结果 · 前后对比页」
                    onOpenResult = { jobId -> navController.navigate("result/$jobId") }
                )
            }
            // [P0 2026-12-05] 处理结果 · 前后对比页（评审团 P0：处理完没有任何地方能看成品对比）
            // 只传 jobId，页面自己从 QueueManager 取快照：避免把整个 ImageJob 塞进路由参数。
            composable(
                route = "result/{jobId}",
                arguments = listOf(navArgument("jobId") { type = NavType.StringType })
            ) { entry ->
                val jobId = entry.arguments?.getString("jobId").orEmpty()
                val job = app.queueManager.findById(jobId)
                if (job == null) {
                    // 任务可能已被「清空已完成 / 清空队列」删掉：给可返回的占位文案，不要白屏
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "任务不存在或已被清理",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { navController.popBackStack() }) {
                            Text("返回")
                        }
                    }
                } else {
                    ResultScreen(
                        job = job,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable(Tab.Engines.route)  {
                EnginePickerScreen(
                    onOpenConfig = { engineId ->
                        navController.navigate("engine_config/$engineId")
                    }
                )
            }
            composable(
                route = "engine_config/{engineId}",
                arguments = listOf(navArgument("engineId") { type = NavType.StringType })
            ) { entry ->
                val engineId = entry.arguments?.getString("engineId") ?: ""
                EngineConfigScreen(
                    engineId = engineId,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Tab.Settings.route) {
                SettingsScreen(
                    onOpenDebugLog = { navController.navigate("debuglog") }
                )
            }
            composable("debuglog") {
                LogViewerScreen(onBack = { navController.popBackStack() })
            }
        }
    }

    // 让 lambda 在参数传入时实际触发 picker；这里不需要额外逻辑，
    // 因为 picker launcher 在 MainActivity 持有并通过 pickImages 触发。
    // 选完图后由 MainActivity 的回调把 uris 传给 handlePickedImages。
    // 提供一个隐式 side-effect-free 包装，调用方可直接传 lambda 进来。
    @Suppress("UNUSED_EXPRESSION") pickImages
}

/**
 * 处理 PhotoPicker 选中后的 Uri 列表
 * - 探测元数据
 * - 用默认设置构造 ImageJob
 * - 批量入队
 *
 * 闪退修复：
 * 1. 每张图单独 try-catch（SecurityException / IOException 不影响其他）
 * 2. displayName 安全取（避免 NPE）
 *
 * 暴露为顶层函数供 MainActivity 调用
 */
fun handlePickedImages(
    context: android.content.Context,
    uris: List<Uri>,
    engineId: String,
    targetScale: Int,
    settings: io.reascale.app.data.AppSettings = io.reascale.app.data.AppSettings()
) {
    try {
        val app = ReaScaleApp.get()
        val scope = app.appScope
        scope.launch(Dispatchers.IO) {
            try {
                // [CRASH-FIX 2026-08-29] 惰性入队：选图返回瞬间零重活（不 probe/不 query），
                // 只创建 ImageJob 对象 → 进程迅速恢复前台不被系统杀。
                // 尺寸/元数据由 QueueRunner worker 开始处理时补全（update job）。
                fun buildJob(uri: Uri): ImageJob {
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

                val batch = mutableListOf<ImageJob>()
                for (uri in uris) {
                    batch.add(buildJob(uri))
                    if (batch.size >= BATCH_SIZE) {
                        app.queueManager.enqueueAll(batch.toList())
                        batch.clear()
                    }
                }
                if (batch.isNotEmpty()) {
                    app.queueManager.enqueueAll(batch.toList())
                }

                // [P0-A 2026-12-05] 漏斗断裂修复：入队成功后自动开始处理 + 给用户可见反馈。
                // 原实现只 enqueueAll：既不打开 processingEnabled（默认 false），也不启动调度，
                // 用户必须自己切到"队列"页再点"全部开始" → 选完图"毫无反应"。
                if (uris.isNotEmpty()) {
                    // ① 打开处理开关（Application 门控：QueueScreen / QueueResumeWorker 共用同一开关）
                    runCatching { app.setProcessingEnabled(true) }
                        .onFailure { android.util.Log.e("handlePickedImages", "setProcessingEnabled failed", it) }
                    // ② 切主线程启动调度（start() 幂等，重复调用安全）
                    withContext(Dispatchers.Main) {
                        runCatching { app.queueRunner.start() }
                            .onFailure { android.util.Log.e("handlePickedImages", "queueRunner.start failed", it) }
                        // ③ 用户可见反馈（Toast 必须在有 Looper 的线程）
                        runCatching {
                            android.widget.Toast.makeText(
                                context.applicationContext,
                                "已加入 ${uris.size} 张，正在处理",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.e("handlePickedImages", "batch failed", t)
            }
        }
    } catch (t: Throwable) {
        android.util.Log.e("handlePickedImages", "launch failed", t)
    }
}

private const val BATCH_SIZE = 128