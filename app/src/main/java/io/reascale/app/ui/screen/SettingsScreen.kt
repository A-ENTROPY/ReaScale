package io.reascale.app.ui.screen

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Help
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.reascale.app.R
import io.reascale.app.ReaScaleApp
import io.reascale.app.data.AppSettings
import io.reascale.app.data.OutputFormat
import io.reascale.app.data.ThemeMode
import io.reascale.app.debug.LogBus
import io.reascale.app.ui.components.AppDivider
import io.reascale.app.ui.components.ReaScaleCard
import io.reascale.app.ui.components.SectionHeader
import io.reascale.app.ui.components.SettingsRow
import io.reascale.app.ui.components.TextAction
import io.reascale.app.ui.theme.ReaScaleMotion
import io.reascale.app.ui.theme.Sizes
import io.reascale.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * 设置页（Design.md §30.8.7）：分组卡片 + 滚动 + DataStore 实时绑定
 *
 * 关键修复（vs M0 原版）：
 * 1. 整页可滚动（verticalScroll）
 * 2. 主题设置（SYSTEM / LIGHT / DARK）使用 SegmentedButton
 * 3. AMOLED 开关 / 动态取色 开关 写入 DataStore 立即生效
 * 4. 设置项分 4 组卡片：外观 / 处理 / 性能 / 关于
 * 5. 顶部品牌横幅
 *
 * [DS 2026-12-05] 设计系统迁移（只改本文件）：
 * - 高级项（同时处理数量 / 调试日志）收进默认收起的「高级设置」，功能不减；
 * - 字符图标 "✓" → RadioButton、"›" → 设计系统箭头、"📋" → Material 图标；
 * - 私有封装 SettingsGroup / SettingsSwitchItem / SettingsValueItem /
 *   SettingsClickableItem / SettingsLinkItem / SettingsDivider 签名不变，
 *   内部改为 SectionHeader / ReaScaleCard / SettingsRow / AppDivider；
 * - 裸圆角、裸间距、裸尺寸收敛到 MaterialTheme.shapes 与 Spacing / Sizes 令牌。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onOpenDebugLog: () -> Unit = {}) {
    val app = ReaScaleApp.get()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val engineRepository = app.engineRepository
    val settings by app.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
        initialValue = AppSettings()
    )
    // [FIX 2026-08-17] 设置对话框状态（默认引擎/格式/质量/许可/帮助）
    var showEnginePicker by remember { mutableStateOf(false) }
    var showFormatPicker by remember { mutableStateOf(false) }
    var showQualityPicker by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    // [DS 2026-12-05] 高级设置展开状态：技术类选项默认收起，功能一个不删
    var showAdvanced by remember { mutableStateOf(false) }

    // [FIX 2026-08-17] SAF 输出目录选择器（OpenDocumentTree）
    val dirPickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            scope.launch {
                app.settingsRepository.update { it.copy(outputDirUri = uri.toString()) }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Spacer(Modifier.height(Spacing.xs))
            BrandBanner()

            // === 外观 ===
            SettingsGroup(
                title = stringResource(R.string.settings_appearance),
                icon = Icons.Outlined.Palette,
                description = "主题、颜色、显示"
            ) {
                // 主题模式（SYSTEM / LIGHT / DARK）—— 核心
                ThemeModeSelector(
                    current = settings.themeMode,
                    onChange = { mode ->
                        scope.launch {
                            app.settingsRepository.update { it.copy(themeMode = mode) }
                        }
                    }
                )
                SettingsDivider()

                // 动态取色（Material You）—— 独立开关
                SettingsSwitchItem(
                    icon = Icons.Outlined.ColorLens,
                    title = stringResource(R.string.settings_dynamic_color),
                    subtitle = "Material You · 从壁纸取色（仅 Android 12+）",
                    checked = settings.useDynamicColor,
                    onCheckedChange = { v ->
                        scope.launch {
                            app.settingsRepository.update { it.copy(useDynamicColor = v) }
                        }
                    }
                )
                SettingsDivider()

                // AMOLED 纯黑 —— 独立开关（关键！）
                SettingsSwitchItem(
                    icon = Icons.Outlined.Brightness4,
                    title = stringResource(R.string.settings_amoled),
                    subtitle = "深色模式背景设为 #000000 纯黑",
                    checked = settings.amoled,
                    onCheckedChange = { v ->
                        scope.launch {
                            app.settingsRepository.update { it.copy(amoled = v) }
                        }
                    }
                )
            }

            // === 处理 ===
            SettingsGroup(
                title = stringResource(R.string.settings_processing),
                icon = Icons.Outlined.Tune,
                description = "默认引擎、输出格式、质量（新任务生效）"
            ) {
                // [FIX 2026-08-17] 默认引擎可点击修改（原来只读展示且 id 截断显示）
                val engineName = engineRepository.profiles.value.firstOrNull { it.id == settings.defaultEngineId }
                    ?.displayName ?: settings.defaultEngineId
                SettingsClickableItem(
                    icon = Icons.Outlined.Memory,
                    title = stringResource(R.string.settings_default_engine),
                    subtitle = engineName,
                    onClick = { showEnginePicker = true }
                )
                SettingsDivider()
                SettingsClickableItem(
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.settings_default_format),
                    subtitle = formatDisplayName(settings.encodeOptions.format) +
                        " · Q${settings.encodeOptions.quality}",
                    onClick = { showFormatPicker = true }
                )
                SettingsDivider()
                SettingsClickableItem(
                    icon = Icons.Outlined.ColorLens,
                    title = stringResource(R.string.settings_default_quality),
                    subtitle = "质量 ${settings.encodeOptions.quality}（1-100）",
                    onClick = { showQualityPicker = true }
                )
                SettingsDivider()
                // [FIX 2026-08-17] 输出目录：SAF 目录选择（原来只有字段没有 UI/实现）
                SettingsClickableItem(
                    icon = Icons.Outlined.FolderOpen,
                    title = "输出目录",
                    subtitle = if (settings.outputDirUri.isBlank()) {
                        "默认（相册 Pictures/ReaScale）"
                    } else {
                        "自定义目录（点按更换，长按恢复默认）"
                    },
                    onClick = { dirPickerLauncher.launch(null) },
                    onLongClick = {
                        scope.launch {
                            app.settingsRepository.update { it.copy(outputDirUri = "") }
                        }
                    }
                )
                SettingsDivider()
                SettingsSwitchItem(
                    icon = Icons.Outlined.PhotoCamera,
                    title = stringResource(R.string.settings_run_in_background),
                    subtitle = "队列运行中显示前台通知，锁屏也继续处理",
                    checked = settings.enableForegroundService,
                    onCheckedChange = { v ->
                        scope.launch {
                            app.settingsRepository.update { it.copy(enableForegroundService = v) }
                        }
                    }
                )
            }

            // === 高级设置（默认收起）===
            // [DS 2026-12-05] 术语去技术化 + 高级项折叠：
            // 「内存模式/并发策略」「调试日志」这类技术项不再默认占据视觉重心，
            // 收进可展开区域；**功能一个没删**，展开后与原来完全一致。
            SectionHeader(
                title = "高级设置",
                subtitle = "同时处理数量、调试日志",
                action = {
                    TextAction(
                        text = if (showAdvanced) "收起" else "展开",
                        onClick = { showAdvanced = !showAdvanced }
                    )
                }
            )
            AnimatedVisibility(
                visible = showAdvanced,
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
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    // 人话说明：告诉用户"不用管"比罗列参数更有用
                    Text(
                        text = "以下为进阶选项，默认值已适配大多数设备，通常无需修改。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.xs)
                    )

                    // === 性能 ===
                    SettingsGroup(
                        title = "同时处理数量",
                        icon = Icons.Outlined.Memory,
                        description = "影响处理速度、耗电与发热"
                    ) {
                        // [FIX 2026-08-17] 移除无效的"后端偏好"死项（实际统一走 ncnn CPU 推理）
                        ConcurrencySelector(
                            current = settings.concurrency,
                            onChange = { profile ->
                                scope.launch {
                                    app.settingsRepository.update { it.copy(concurrency = profile) }
                                }
                            }
                        )
                    }

                    // === 调试（2026-08-02 P0 排查专用）===
                    SettingsGroup(
                        title = "调试",
                        icon = Icons.Outlined.Code,
                        description = "诊断日志 —— 复制后发给开发者排查问题"
                    ) {
                        SettingsClickableItem(
                            icon = Icons.Outlined.Code,
                            // [DS 2026-12-05] 去掉 "📋" 字符图标，改用 Material 图标
                            title = "调试日志",
                            subtitle = "已收集 ${LogBus.entries.value.size} 条 · 路径: ${LogBus.sinkFilePath() ?: "（仅内存）"}",
                            onClick = { onOpenDebugLog() }
                        )
                    }
                }
            }

            // === 关于 ===
            SettingsGroup(
                title = stringResource(R.string.settings_about),
                icon = Icons.Outlined.Code,
                description = null
            ) {
                // [FIX 2026-08-17] 版本号动态读取（原硬编码 0.3.1-a15 已过时）
                SettingsValueItem(
                    icon = Icons.Outlined.Code,
                    title = stringResource(R.string.settings_version),
                    value = versionName(context)
                )
                SettingsDivider()
                // [FIX 2026-08-17] GitHub/License/Help 原来无 onClick（死链），现在可点击
                SettingsLinkItem(
                    icon = Icons.Outlined.Code,
                    title = stringResource(R.string.settings_github),
                    subtitle = "开源项目（查看源码）",
                    // [FIX 2026-12-05] 原链接是 github.com/search?q=reascale（搜索页，等于假链接），
                    // 换成真实仓库地址
                    onClick = { openUrl(context, "https://github.com/A-ENTROPY/ReaScale") }
                )
                SettingsDivider()
                // [COMPLIANCE 2026-12-05] Play 的 Data safety 表单强制要求隐私政策 URL，
                // 且要求应用内也能打开（"User Data policy → privacy policy in-app"）。
                // 本应用无网络权限、完全本地处理，政策内容与实现一致（见仓库 PRIVACY.md）。
                SettingsLinkItem(
                    icon = Icons.Outlined.Info,
                    title = "隐私政策",
                    subtitle = "完全离线 · 不收集任何数据",
                    onClick = {
                        openUrl(
                            context,
                            "https://github.com/A-ENTROPY/ReaScale/blob/master/PRIVACY.md"
                        )
                    }
                )
                SettingsDivider()
                SettingsLinkItem(
                    icon = Icons.Outlined.Code,
                    title = stringResource(R.string.settings_license),
                    subtitle = "模型：MIT / 代码：Apache-2.0",
                    onClick = { showLicenseDialog = true }
                )
                SettingsDivider()
                SettingsLinkItem(
                    icon = Icons.Outlined.Help,
                    title = stringResource(R.string.settings_help),
                    subtitle = "使用说明",
                    onClick = { showHelpDialog = true }
                )
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }

    // === [FIX 2026-08-17] 设置对话框 ===

    // 默认引擎选择
    if (showEnginePicker) {
        val profiles = engineRepository.profiles.value
        AlertDialog(
            onDismissRequest = { showEnginePicker = false },
            title = { Text("默认引擎") },
            text = {
                Column {
                    profiles.forEach { p ->
                        val selected = p.id == settings.defaultEngineId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                // [DS 2026-12-05] 可点击行触控目标 ≥48dp
                                .heightIn(min = Sizes.MinTouch)
                                .clickable {
                                    scope.launch {
                                        app.settingsRepository.update {
                                            it.copy(defaultEngineId = p.id)
                                        }
                                    }
                                    showEnginePicker = false
                                }
                                .padding(vertical = Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // [DS 2026-12-05] "✓" 字符 → RadioButton（单选语义准确，TalkBack 可识别）
                            RadioButton(
                                selected = selected,
                                onClick = null
                            )
                            Spacer(Modifier.size(Spacing.sm))
                            Text(
                                text = p.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showEnginePicker = false }) { Text("关闭") }
            }
        )
    }

    // 默认输出格式选择（[FIX 2026-08-17] 按设备能力动态标注 HEIC/AVIF 等次世代格式）
    if (showFormatPicker) {
        val allFormats = listOf(
            OutputFormat.JPEG, OutputFormat.PNG, OutputFormat.WEBP,
            OutputFormat.HEIC, OutputFormat.HEIF, OutputFormat.AVIF, OutputFormat.JXL
        )
        AlertDialog(
            onDismissRequest = { showFormatPicker = false },
            title = { Text("默认输出格式") },
            text = {
                Column {
                    allFormats.forEach { f ->
                        val ok = io.reascale.app.core.processing.MediaStoreWriter.isFormatSupported(f)
                        // [FIX 2026-08-17] AVIF 已内置软件编码，全设备可用；仅 HEIC/HEIF 需 Android 9+
                        val note = if (ok) "" else "（需 Android 9+）"
                        val selected = settings.encodeOptions.format == f
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                // [DS 2026-12-05] 可点击行触控目标 ≥48dp
                                .heightIn(min = Sizes.MinTouch)
                                .then(
                                    if (ok) Modifier.clickable {
                                        scope.launch {
                                            app.settingsRepository.update {
                                                it.copy(encodeOptions = it.encodeOptions.copy(format = f))
                                            }
                                        }
                                        showFormatPicker = false
                                    } else Modifier
                                )
                                .padding(vertical = Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // [DS 2026-12-05] "✓" 字符 → RadioButton；不支持的格式禁用选择（语义同原逻辑）
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                enabled = ok
                            )
                            Spacer(Modifier.size(Spacing.sm))
                            Text(
                                text = formatDisplayName(f) + note,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (ok) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFormatPicker = false }) { Text("关闭") }
            }
        )
    }

    // 默认质量滑块
    if (showQualityPicker) {
        var quality by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(settings.encodeOptions.quality)
        }
        AlertDialog(
            onDismissRequest = { showQualityPicker = false },
            title = { Text("默认质量：$quality") },
            text = {
                Column {
                    Slider(
                        value = quality.toFloat(),
                        onValueChange = { quality = it.toInt() },
                        valueRange = 1f..100f,
                        steps = 97
                    )
                    Text(
                        "100=无损/最高质量，1=最小文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        app.settingsRepository.update {
                            it.copy(encodeOptions = it.encodeOptions.copy(quality = quality))
                        }
                    }
                    showQualityPicker = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showQualityPicker = false }) { Text("取消") }
            }
        )
    }

    // 开源许可说明
    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text("开源许可") },
            text = {
                Text(
                    "ReaScale 代码：Apache-2.0\n\n" +
                    "内置模型：\n" +
                    "· Real-CUGAN（bilibili ailab）— MIT\n" +
                    "· waifu2x — MIT\n" +
                    "· ncnn 推理框架（Tencent）— BSD-3-Clause\n\n" +
                    "模型仅用于本地离线推理。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) { Text("知道了") }
            }
        )
    }

    // 帮助说明
    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("使用说明") },
            text = {
                Text(
                    "1. 主页点击「选择图片」批量添加\n" +
                    "2. 队列页查看处理进度，可暂停/取消\n" +
                    "3. 引擎页管理内置与导入模型（ncnn .param+.bin）\n" +
                    "4. 设置页调整默认引擎/格式/质量/并发\n" +
                    "5. 输出自动保存到相册 Pictures/ReaScale/\n" +
                    "6. 遇到问题：设置 → 调试日志，复制后发给开发者",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("知道了") }
            }
        )
    }
}

/**
 * 性能模式选择器（省电 / 平衡 / 性能）
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ConcurrencySelector(
    current: io.reascale.app.data.ConcurrencyProfile,
    onChange: (io.reascale.app.data.ConcurrencyProfile) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = Spacing.sm)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconItem(Icons.Outlined.Memory)
            Spacer(Modifier.size(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                // [DS 2026-12-05] 术语去技术化："内存模式" → "一次处理几张图"（含义不变，只是说人话）
                Text(
                    text = "一次处理几张图",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "数量越多越快，但更耗电、也更容易发热",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            val options = listOf(
                    io.reascale.app.data.ConcurrencyProfile.SAVER to "省电 (1)",
                    io.reascale.app.data.ConcurrencyProfile.BALANCED to "平衡 (2)",
                    io.reascale.app.data.ConcurrencyProfile.PERFORMANCE to "性能 (3)",
                    io.reascale.app.data.ConcurrencyProfile.ULTRA to "极速 (4)"
                )
            options.forEachIndexed { index, (profile, label) ->
                SegmentedButton(
                    selected = current == profile,
                    onClick = { onChange(profile) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * 主题模式选择器（SYSTEM / LIGHT / DARK）
 * 使用 Material 3 SegmentedButton —— 单选
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ThemeModeSelector(
    current: ThemeMode,
    onChange: (ThemeMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = Spacing.sm)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconItem(Icons.Outlined.Palette)
            Spacer(Modifier.size(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_theme),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "选择主题模式，立即生效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth()
        ) {
            val options = listOf(
                ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                ThemeMode.LIGHT  to stringResource(R.string.settings_theme_light),
                ThemeMode.DARK   to stringResource(R.string.settings_theme_dark)
            )
            options.forEachIndexed { index, (mode, label) ->
                SegmentedButton(
                    selected = current == mode,
                    onClick = { onChange(mode) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = options.size
                    ),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * 顶部品牌横幅
 */
@Composable
private fun BrandBanner() {
    Surface(
        // [DS 2026-12-05] 裸圆角 20dp → 主题形状令牌（与全局 shape 体系一致）
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 2.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary
                        )
                    )
                )
                .padding(Spacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.18f),
                    // [DS 2026-12-05] 裸尺寸 56dp → 尺寸令牌
                    modifier = Modifier.size(Sizes.Thumb)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "R",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                Spacer(Modifier.size(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Text(
                        text = stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

/**
 * 设置分组卡片
 *
 * [DS 2026-12-05] 签名保持不变，内部实现改为设计系统组合
 * （SectionHeader 出标题/副标题 + ReaScaleCard 出容器），从而自动继承统一视觉。
 */
@Composable
private fun SettingsGroup(
    title: String,
    icon: ImageVector,
    description: String? = null,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(Sizes.IconRegular)
            )
            Spacer(Modifier.size(Spacing.sm))
            SectionHeader(
                title = title,
                subtitle = description,
                modifier = Modifier.weight(1f)
            )
        }
        // 行内元素自带 16dp 内边距，卡片本身不再加内边距（保持原有排版）
        ReaScaleCard(
            contentPadding = PaddingValues(0.dp),
            content = { content() }
        )
    }
}

/** 开关型设置项 */
@Composable
private fun SettingsSwitchItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    // [DS 2026-12-05] 改用 SettingsRow：行高/字号/图标容器与其它页面统一，且 ≥48dp 触控
    SettingsRow(
        title = title,
        icon = icon,
        subtitle = subtitle,
        showArrow = false,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary
                )
            )
        }
    )
}

/** 值型设置项 */
@Composable
private fun SettingsValueItem(
    icon: ImageVector,
    title: String,
    value: String
) {
    // [DS 2026-12-05] 改用 SettingsRow：右侧数值走 trailing，不再手搓 Row
    SettingsRow(
        title = title,
        icon = icon,
        showArrow = false,
        trailing = {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    )
}

/** 可点击型设置项（带 ripple；[FIX] 支持可选长按） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingsClickableItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    // [DS 2026-12-05] 改用 SettingsRow（箭头由设计系统统一出，不再用 "›" 字符）；
    // 长按场景把 combinedClickable 挂在 modifier 上，因此不改变原有长按语义。
    if (onLongClick == null) {
        SettingsRow(
            title = title,
            icon = icon,
            subtitle = subtitle,
            onClick = onClick
        )
    } else {
        SettingsRow(
            title = title,
            modifier = Modifier.combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
            icon = icon,
            subtitle = subtitle,
            onClick = null,
            showArrow = true
        )
    }
}

/** 链接型设置项（[FIX 2026-08-17] 支持 onClick，原来是无响应死链） */
@Composable
private fun SettingsLinkItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit = {}
) {
    // [DS 2026-12-05] 改用 SettingsRow：默认 onClick 非空 → 自动出现统一箭头
    SettingsRow(
        title = title,
        icon = icon,
        subtitle = subtitle,
        onClick = onClick
    )
}

/** 输出格式显示名 */
private fun formatDisplayName(format: OutputFormat): String = when (format) {
    OutputFormat.JPEG -> "JPEG"
    OutputFormat.PNG -> "PNG"
    OutputFormat.WEBP -> "WebP"
    OutputFormat.HEIC -> "HEIC"
    OutputFormat.HEIF -> "HEIF"
    OutputFormat.AVIF -> "AVIF"
    OutputFormat.JXL -> "JPEG XL"
}

/** 动态读取版本号（原硬编码已过时） */
private fun versionName(context: android.content.Context): String {
    val vn = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"
    return "v$vn"
}

/** 打开外部链接 */
private fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        )
    }
}

/**
 * 统一的圆形图标容器
 *
 * [DS 2026-12-05] 配色/尺寸对齐 SettingsRow 的图标槽（surfaceContainerHigh 底 + primary 前景），
 * 使主题选择器、并发选择器与其它设置行的图标观感一致。
 */
@Composable
private fun IconItem(icon: ImageVector) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        // 36dp：与 SettingsRow 内部图标槽同宽（token 组合：32 + 4）
        modifier = Modifier.size(Sizes.IconLarge + Spacing.xs)
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(Sizes.IconRegular)
            )
        }
    }
}

/**
 * 分组卡片内的分隔线
 *
 * [DS 2026-12-05] 改用统一 AppDivider；左侧缩进与行内图标列对齐
 * （16 容器内边距 + 36 图标槽 + 8 行间距 = Spacing.md + (IconLarge + xs) + sm）。
 */
@Composable
private fun SettingsDivider() {
    val iconColumn = Sizes.IconLarge + Spacing.xs // 36dp 图标槽
    AppDivider(
        modifier = Modifier.padding(start = Spacing.md + iconColumn + Spacing.sm)
    )
}