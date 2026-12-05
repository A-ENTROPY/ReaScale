package io.reascale.app.ui.screen

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.data.EngineDomain
import io.reascale.app.data.EngineProfile
import io.reascale.app.data.EngineSource
import io.reascale.app.data.ModelParameters
import io.reascale.app.ui.components.AppDivider
import io.reascale.app.ui.components.AppProgressBar
import io.reascale.app.ui.components.EmptyState
import io.reascale.app.ui.components.ReaScaleCard
import io.reascale.app.ui.components.SectionHeader
import io.reascale.app.ui.components.SettingsRow
import io.reascale.app.ui.components.StatusPill
import io.reascale.app.ui.components.TextAction
import io.reascale.app.ui.components.onSuccessContainerColor
import io.reascale.app.ui.components.onWarningContainerColor
import io.reascale.app.ui.components.successContainerColor
import io.reascale.app.ui.components.warningContainerColor
import io.reascale.app.ui.theme.ReaScaleMotion
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 引擎选择页（§30.8.3）
 *
 * UI 一对一实现：
 * 1. 搜索引擎（顶栏搜索图标 / 输入框）
 * 2. 导入 ONNX（FAB → SAF → 复制到内部 → Auto-Probe → 写入 profile）
 * 3. 引擎详情/编辑（点击卡片 → ModalBottomSheet → 改名/删/设为默认）
 * 4. 删除用户导入引擎
 * 5. 设默认引擎（影响 settings.defaultEngineId）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnginePickerScreen(
    onOpenConfig: (engineId: String) -> Unit = {},
) {
    val app = ReaScaleApp.get()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val profiles by app.engineRepository.profiles.collectAsStateWithLifecycle()
    val settings by app.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
        initialValue = io.reascale.app.data.AppSettings()
    )
    // 2026-08-04 修复 3：监听 params 变化，让卡片显示"已配置"角标
    val paramsMap by app.paramsRepository.params.collectAsStateWithLifecycle()

    // [DS 2026-12-05] 修复真实 bug：Repository 在协程里 initialize，首帧 profiles 必然是
    // emptyList()，旧实现把这一帧直接画成空态"还没有引擎"（用户看到的是"我什么都没有"）。
    // 现在用 loading 三态区分：加载中 / 真空 / 搜索无结果。只读 UI 状态，不碰数据层。
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(profiles) {
        // 数据首次非空 → 收起加载态（之后即使再变空也是"真空"，不会退回 loading）
        if (profiles.isNotEmpty()) loading = false
    }

    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedEngine by remember { mutableStateOf<EngineProfile?>(null) }
    var showDeleteConfirm by remember { mutableStateOf<EngineProfile?>(null) }

    val filtered = if (searchQuery.isBlank()) {
        profiles
    } else {
        profiles.filter { p ->
            p.displayName.contains(searchQuery, ignoreCase = true) ||
            p.domain.name.contains(searchQuery, ignoreCase = true)
        }
    }
    val builtin = filtered.filter { it.source == EngineSource.BUILTIN }
    val user = filtered.filter { it.source == EngineSource.USER }

    // SAF launcher：多选导入模型
    // [FIX 2026-08-17] 原单选 OpenDocument 只接受 .param：用户选 .bin 就被拒（"不支持格式"）。
    // 现支持多选：识别 .param（结构）与 .bin（权重），两者都选或只选 .param 均可导入；
    // 只选 .bin 时给出明确指引而不是笼统报错。
    // [FIX 2026-08-18] ONNX 后端恢复：.onnx 单文件直接导入（ORT 推理）。
    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var tmpFiles: List<File> = emptyList()
            try {
                // 1. 全部 SAF Uri → cacheDir/imports/
                tmpFiles = uris.mapNotNull { uri ->
                    withContext(Dispatchers.IO) { copySafToCache(context, uri) }
                }
                if (tmpFiles.isEmpty()) {
                    snackbarHostState.showSnackbar("读取文件失败")
                    return@launch
                }
                val onnxFile = tmpFiles.firstOrNull { it.name.endsWith(".onnx", ignoreCase = true) }
                val paramFile = tmpFiles.firstOrNull { it.name.endsWith(".param", ignoreCase = true) }
                val binFile = tmpFiles.firstOrNull { it.name.endsWith(".bin", ignoreCase = true) }
                val profile = when {
                    onnxFile != null -> app.engineRepository.importOnnx(onnxFile)
                    paramFile != null -> app.engineRepository.importOnnx(paramFile, binOverride = binFile)
                    binFile != null -> {
                        // 只有 .bin：给出明确指引，不再笼统报"不支持"
                        snackbarHostState.showSnackbar(
                            "已选择 .bin 权重文件，还需要 .param 结构文件——请同时选中两者（可多选）"
                        )
                        return@launch
                    }
                    else -> {
                        snackbarHostState.showSnackbar(
                            "未识别到模型文件（支持 .onnx 单文件，或 ncnn 的 .param+.bin 成对）"
                        )
                        return@launch
                    }
                }
                // 2. 导入完成
                snackbarHostState.showSnackbar("已导入：${profile.displayName}")
            } catch (t: Throwable) {
                snackbarHostState.showSnackbar("导入失败：${t.message ?: "未知错误"}")
            } finally {
                // [FIX] 无论成功/失败都清理 cache 临时文件，避免残留累积
                tmpFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searchOpen) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(R.string.engines_search)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(stringResource(R.string.engines_title))
                    }
                },
                actions = {
                    if (searchOpen) {
                        IconButton(onClick = {
                            searchOpen = false
                            searchQuery = ""
                        }) {
                            Icon(Icons.Outlined.Close, contentDescription = "关闭")
                        }
                    } else {
                        IconButton(onClick = { searchOpen = true }) {
                            Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.engines_search))
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.engines_import)) },
                icon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                onClick = {
                    modelPickerLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { inner ->
        // [DS 2026-12-05] 三态：加载中（首帧数据未到）/ 真空 / 搜索无结果。
        // 旧实现在 profiles.isEmpty() 时就画"还没有引擎"，首帧必然误报 → 已修复。
        if (loading) {
            Column(
                modifier = Modifier.fillMaxSize().padding(inner).padding(Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // progress = null：真的不知道进度，不造假进度条
                AppProgressBar(
                    progress = null,
                    modifier = Modifier.padding(horizontal = Spacing.xl)
                )
                Spacer(Modifier.height(Spacing.md))
                Text(
                    text = "正在加载引擎…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return@Scaffold
        }

        if (profiles.isEmpty()) {
            // 真空：真的一个引擎都没有（内置引擎被清空等异常情况）
            Column(
                modifier = Modifier.fillMaxSize().padding(inner),
                verticalArrangement = Arrangement.Center
            ) {
                EmptyState(
                    icon = Icons.Outlined.Memory,
                    title = stringResource(R.string.engines_empty),
                    description = "点右下角「导入」添加 .onnx，或成对的 .param + .bin（ncnn）模型"
                )
            }
            return@Scaffold
        }

        if (filtered.isEmpty()) {
            // 搜索无结果：给一条出路（清空搜索），不留死胡同
            Column(
                modifier = Modifier.fillMaxSize().padding(inner),
                verticalArrangement = Arrangement.Center
            ) {
                EmptyState(
                    icon = Icons.Outlined.Search,
                    title = "没有匹配的引擎",
                    description = "换个关键词试试，或清空搜索查看全部引擎",
                    actionLabel = "清空搜索",
                    onAction = { searchQuery = "" }
                )
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner).padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            contentPadding = PaddingValues(vertical = Spacing.md)
        ) {
            if (builtin.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.engines_builtin),
                        action = { GroupCount(builtin.size) }
                    )
                }
                items(builtin) { e ->
                    EngineCard(
                        engine = e,
                        isDefault = settings.defaultEngineId == e.id,
                        // 2026-08-04 修复 3：是否已配置（任一参数 enabled 即视为已配置）
                        isConfigured = isConfigured(paramsMap[e.id]),
                        onClick = { selectedEngine = e }
                    )
                }
            }
            if (user.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.engines_user),
                        action = { GroupCount(user.size) }
                    )
                }
                items(user) { e ->
                    EngineCard(
                        engine = e,
                        isDefault = settings.defaultEngineId == e.id,
                        isConfigured = isConfigured(paramsMap[e.id]),
                        onClick = { selectedEngine = e }
                    )
                }
            }
            // FAB 留空（48 + 32 = 80dp，用令牌表达，不留裸 dp）
            item { Spacer(Modifier.height(Spacing.xxl + Spacing.xl)) }
        }
    }

    // 详情/编辑底部弹层
    selectedEngine?.let { engine ->
        EngineEditorSheet(
            engine = engine,
            isDefault = settings.defaultEngineId == engine.id,
            onSetDefault = {
                scope.launch {
                    app.settingsRepository.update { it.copy(defaultEngineId = engine.id) }
                    snackbarHostState.showSnackbar("已设为默认引擎")
                }
            },
            onDelete = {
                showDeleteConfirm = engine
            },
            onOpenConfig = {
                onOpenConfig(engine.id)
            },
            onDismiss = { selectedEngine = null }
        )
    }

    // 删除确认对话框
    // [FIX 2026-08-17 v2] 恢复"删除即清理模型文件"（可选保留会产生幽灵文件，
    // 用户实测后确认该选项多余）
    showDeleteConfirm?.let { engine ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = null },
            title = { Text("删除引擎") },
            text = { Text("确定要删除 ${engine.displayName} 吗？模型文件也会一并删除。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val ok = app.engineRepository.delete(engine.id)
                        showDeleteConfirm = null
                        selectedEngine = null
                        snackbarHostState.showSnackbar(
                            if (ok) "已删除" else "内置引擎不可删除"
                        )
                    }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = null }) {
                    Text("取消")
                }
            }
        )
    }
}

/**
 * 复制 SAF Uri → cacheDir/imports/<ts>/<name>
 * [FIX 2026-08-17 v2] 时间戳改用目录层级（原为文件名前缀），
 * 避免导入后显示名/模型名带一串数字（如 "1234567890_model"）。
 * 不同批次导入在独立目录，同名文件不会互相覆盖；importOnnx 复制到
 * models/<id>/ 目录（id 唯一），最终模型名保持用户原文件名。
 */
private fun copySafToCache(context: Context, uri: Uri): File? {
    val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME))
        else null
    }?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.let {
        android.net.Uri.decode(it)?.substringAfterLast('/')?.substringAfterLast(':')
    }?.takeIf { it.isNotBlank() } ?: "imported.param"
    val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dest = File(context.cacheDir, "imports/${System.currentTimeMillis()}/$safeName").apply {
        parentFile?.mkdirs()
    }
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
        dest
    }.getOrNull()
}

/**
 * [DS 2026-12-05] 分组计数：填给设计系统 [SectionHeader] 的 action 槽。
 * 原来的手搓 SectionHeader(name, count) 已删除（图标/字号/间距统一由组件负责）。
 */
@Composable
private fun GroupCount(count: Int) {
    Text(
        text = "共 $count 个",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * [DS 2026-12-05] 作用域中文名（卡片 + 详情弹层共用，避免两处各写一份 when）。
 */
private fun domainLabel(domain: EngineDomain): String = when (domain) {
    EngineDomain.PHOTO -> "真人"
    EngineDomain.ANIME -> "动漫"
    EngineDomain.FACE -> "人脸"
    EngineDomain.GENERAL -> "通用"
}

/**
 * [DS 2026-12-05] 推理后端名（纯展示）：ncnn 前缀 / .param → NCNN，.onnx → ONNX，其余 null。
 * 原卡片上的"NCNN 原生推理" AssistChip 改为副标题里的后端名 + 详情里的独立行，信息不丢。
 */
private fun engineBackend(engine: EngineProfile): String? = when {
    engine.modelUri.startsWith("ncnn:") -> "NCNN"
    engine.modelUri.endsWith(".param", ignoreCase = true) -> "NCNN"
    engine.modelUri.endsWith(".onnx", ignoreCase = true) -> "ONNX"
    else -> null
}

/**
 * [DS 2026-12-05] 引擎可信度（纯展示，不参与任何业务判断）：
 * - 内置引擎 / Dry-Run 通过 → 已验证
 * - 用户导入且格式可识别 → 未验证（还没跑过 Dry-Run）
 * - 用户导入且格式无法识别 → 风险模型
 *
 * 注：data 层 dryRunPassed 目前恒为 false（M4 才真正回填），这里先按内置/格式兜底；
 * 等 Dry-Run 有了真实结果，该字段自动接管，不需要再改本页。
 */
private enum class EngineTrust { VERIFIED, UNVERIFIED, RISKY }

private fun engineTrust(engine: EngineProfile): EngineTrust = when {
    engine.dryRunPassed || engine.source == EngineSource.BUILTIN -> EngineTrust.VERIFIED
    engineBackend(engine) == null -> EngineTrust.RISKY
    else -> EngineTrust.UNVERIFIED
}

/** [DS 2026-12-05] 状态标签：颜色 + 文案 + 图标三重表达（不靠颜色单独传达） */
@Composable
private fun EngineTrustPill(engine: EngineProfile) {
    when (engineTrust(engine)) {
        EngineTrust.VERIFIED -> StatusPill(
            text = stringResource(R.string.engines_verified),
            containerColor = successContainerColor(),
            contentColor = onSuccessContainerColor(),
            icon = Icons.Outlined.CheckCircle
        )
        EngineTrust.UNVERIFIED -> StatusPill(
            text = stringResource(R.string.engines_unverified),
            containerColor = warningContainerColor(),
            contentColor = onWarningContainerColor(),
            icon = Icons.Outlined.HelpOutline
        )
        EngineTrust.RISKY -> StatusPill(
            text = stringResource(R.string.engines_risky),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            icon = Icons.Outlined.WarningAmber
        )
    }
}

/**
 * 2026-08-04 修复 3：判断引擎是否已配置（任一参数 enabled 即视为已配置）
 * - 用于卡片右上角显示"已配置"角标
 */
private fun isConfigured(params: ModelParameters?): Boolean {
    if (params == null) return false
    // 至少有 1 个参数 enabled
    return params.targetScale.enabled ||
        params.outputSuffix.enabled ||
        params.concurrencyOverride.enabled ||
        params.tileSize.enabled ||
        params.tilePad.enabled ||
        params.prePad.enabled ||
        params.useFp32.enabled ||
        params.ttaMode.enabled ||
        params.loadProcSaveThreads.enabled ||
        params.denoiseStrength.enabled ||
        params.faceEnhance.enabled ||
        params.gfpganVersion.enabled ||
        params.onlyCenterFace.enabled ||
        params.noiseLevel.enabled ||
        params.alphaUpsampler.enabled ||
        params.meanOverride.enabled ||
        params.stdOverride.enabled ||
        params.maxInputEdgeOverride.enabled
}

/**
 * 引擎卡片。
 * [DS 2026-12-05] 统一到 [ReaScaleCard] + [StatusPill]：不再手搓 Card/CardDefaults、
 * 不再用 RoundedCornerShape(8.dp) 小角标、不再用 AssistChip 假装标签。
 * 信息不减：后端名（NCNN/ONNX）进副标题，"已配置"/"默认"改为状态标签，
 * "内置"由分组标题 + 详情弹层"模型源"表达（原卡片上的"内置"chip 与分组标题重复）。
 */
@Composable
private fun EngineCard(
    engine: EngineProfile,
    isDefault: Boolean,
    isConfigured: Boolean = false,
    onClick: () -> Unit
) {
    val scale = engine.capabilities.baseScale
    val backend = engineBackend(engine) ?: "未知格式"
    // 默认引擎卡片底色是 primaryContainer → 头像必须换一组对比色，避免同色叠同色
    val avatarBg = if (isDefault) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val avatarFg = if (isDefault) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    ReaScaleCard(
        onClick = onClick,
        containerColor = if (isDefault) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Surface(
                shape = CircleShape,
                color = avatarBg,
                // 设计系统没有独立的"头像"尺寸令牌，复用 48dp 触控档（视觉尺寸与原实现一致）
                modifier = Modifier.size(Sizes.MinTouch)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = avatarFg,
                        modifier = Modifier.size(Sizes.IconMedium)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = engine.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isDefault) {
                        StatusPill(
                            text = "默认",
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            icon = Icons.Outlined.Star
                        )
                    }
                }
                Text(
                    text = "${scale}× · ${domainLabel(engine.domain)} · $backend",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (engine.note.isNotBlank()) {
                    Text(
                        text = engine.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(Spacing.sm))
                // 2026-08-04 修复 3：已配置角标 → 改为状态标签（语义化，不再手搓容器）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EngineTrustPill(engine)
                    if (isConfigured) {
                        StatusPill(
                            text = "已配置",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            icon = Icons.Outlined.Tune
                        )
                    }
                }
            }
        }
    }
}

/**
 * 引擎详情/编辑底部弹层。
 *
 * [DS 2026-12-05] 三处改动：
 * 1. 去掉渐变 Banner（"渐变横幅"正是设计系统要收敛的重复手搓样式），
 *    改为统一的"图标 + 名称 + 状态标签"头部；
 * 2. 键值行统一走 [SettingsRow]（原 CapabilityRow 删除，信息逐行保留）；
 * 3. 通道数 / 归一化均值 / 标准差 / 最大输入边长 / 推理后端这类技术参数
 *    默认收进「高级设置」，上方给一句人话——功能一个没删，只是不再默认糊用户一脸。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EngineEditorSheet(
    engine: EngineProfile,
    isDefault: Boolean,
    onSetDefault: () -> Unit,
    onDelete: () -> Unit,
    onOpenConfig: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // [FIX] name 只是展示用（无改名输入框），直接用 engine.displayName，去掉冗余 state
    // [DS 2026-12-05] 高级参数默认收起；切换引擎时重置（key = engine.id）
    var advancedOpen by remember(engine.id) { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // [DS 2026-12-05] 展开高级设置后内容可能超出一屏，原实现不可滚动 → 允许滚动
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.lg)
        ) {
            // 头部：图标 + 名称 + 状态标签
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(Sizes.MinTouch)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.Memory,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(Sizes.IconMedium)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = engine.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${engine.capabilities.baseScale}× · ${domainLabel(engine.domain)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                EngineTrustPill(engine)
            }

            Spacer(Modifier.height(Spacing.md))
            AppDivider()

            // 常规信息（人话层）
            InfoRow("模型源", if (engine.source == EngineSource.BUILTIN) "内置" else "用户导入")
            InfoRow("基础放大", "${engine.capabilities.baseScale}×")
            InfoRow("作用域", domainLabel(engine.domain))
            if (engine.note.isNotBlank()) {
                Column(modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
                    Text(
                        text = "备注",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = engine.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AppDivider()

            // 高级设置：默认收起，先给一句人话
            TextAction(
                text = if (advancedOpen) "收起高级设置" else "高级设置",
                onClick = { advancedOpen = !advancedOpen }
            )
            Text(
                text = "进阶信息，通常无需修改",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.md)
            )
            AnimatedVisibility(
                visible = advancedOpen,
                enter = expandVertically(
                    animationSpec = tween(
                        durationMillis = ReaScaleMotion.EXPAND_MS,
                        easing = ReaScaleMotion.EaseStandard
                    )
                ),
                exit = shrinkVertically(
                    animationSpec = tween(
                        durationMillis = ReaScaleMotion.EXPAND_MS,
                        easing = ReaScaleMotion.EaseStandard
                    )
                )
            ) {
                Column {
                    // 功能保留：原详情弹层的技术参数全部在这里，一个不少
                    InfoRow("推理后端", engineBackend(engine) ?: "未知格式")
                    InfoRow(
                        "最大输入边长",
                        engine.capabilities.maxInputEdge.let { if (it == 0) "不限" else "${it}px" }
                    )
                    InfoRow("通道数", "${engine.capabilities.channels}")
                    InfoRow("归一化均值", "${engine.capabilities.mean}")
                    InfoRow("归一化标准差", "${engine.capabilities.std}")
                }
            }

            AppDivider()

            // 操作区：参数配置 / 设为默认 走 SettingsRow；
            // 删除保持红色 TextButton（破坏性动作视觉上必须区别对待）
            // 参数配置（Phase B 2026-08-04）
            SettingsRow(
                title = "参数配置",
                icon = Icons.Outlined.Tune,
                onClick = {
                    onOpenConfig()
                    onDismiss()
                }
            )
            if (!isDefault) {
                SettingsRow(
                    title = "设为默认引擎",
                    icon = Icons.Outlined.Star,
                    onClick = onSetDefault
                )
            }
            if (engine.source == EngineSource.USER) {
                Spacer(Modifier.height(Spacing.xs))
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.size(Spacing.sm))
                    Text("删除引擎", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/**
 * [DS 2026-12-05] 键值行：统一走 [SettingsRow]（替代原手搓 CapabilityRow）。
 * 说明：原 `CapabilityRow` 是"裸 Row + SpaceBetween + 裸字号"，已删除；
 * 它不是功能，所有键值仍逐行渲染，只是换了统一容器。
 */
@Composable
private fun InfoRow(label: String, value: String) {
    SettingsRow(
        title = label,
        trailing = {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    )
}