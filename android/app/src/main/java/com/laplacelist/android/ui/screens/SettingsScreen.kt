package com.laplacelist.android.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessAlarm
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.laplace.ui.chrome.LaPlaceEmblem
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.components.LaPlaceListRow
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceRadioDialog
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSectionLabel
import com.laplace.ui.components.LaPlaceSwitchRow
import com.laplace.ui.patterns.LaPlaceSettingsAccentPicker
import com.laplace.ui.patterns.LaPlaceSettingsCategory
import com.laplace.ui.patterns.LaPlaceSettingsScaffold
import com.laplace.ui.patterns.LaPlaceSettingsSearchEntry
import com.laplace.ui.theme.LaPlacePalettes
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LaPlaceThemeMode
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.BuildConfig
import com.laplacelist.android.background.LaPlaceDaemonService
import com.laplacelist.android.background.NotificationHelper
import com.laplacelist.android.data.AppPreferences
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.ScheduleReminderMode
import com.laplacelist.android.data.ScheduleReminderPlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class ListSettingsCategory {
    APPEARANCE,
    CALENDAR_REMINDERS,
    SERVER_BACKUP,
    AI_MODEL,
    ABOUT
}

private val LIST_SETTINGS_SEARCH_ENTRIES: List<LaPlaceSettingsSearchEntry<ListSettingsCategory>> = listOf(
    LaPlaceSettingsSearchEntry("主题", ListSettingsCategory.APPEARANCE, "浅色 深色 跟随系统 夜间"),
    LaPlaceSettingsSearchEntry("纯黑背景", ListSettingsCategory.APPEARANCE, "oled 纯黑 深黑"),
    LaPlaceSettingsSearchEntry("强调色", ListSettingsCategory.APPEARANCE, "配色 主题色 翡翠绿 墨韵靛"),
    LaPlaceSettingsSearchEntry("每周起始日", ListSettingsCategory.CALENDAR_REMINDERS, "周一 周日 日历"),
    LaPlaceSettingsSearchEntry("显示农历", ListSettingsCategory.CALENDAR_REMINDERS, "中国农历 日历"),
    LaPlaceSettingsSearchEntry("日程提醒", ListSettingsCategory.CALENDAR_REMINDERS, "通知 提前 准点 闹钟"),
    LaPlaceSettingsSearchEntry("后台提醒服务", ListSettingsCategory.CALENDAR_REMINDERS, "通知权限 电池优化 自启动"),
    LaPlaceSettingsSearchEntry("当前节点", ListSettingsCategory.SERVER_BACKUP, "服务器 同步 断开"),
    LaPlaceSettingsSearchEntry("导出与导入", ListSettingsCategory.SERVER_BACKUP, "备份 恢复 json"),
    LaPlaceSettingsSearchEntry("CalDAV 与 ICS", ListSettingsCategory.SERVER_BACKUP, "日历订阅 链接"),
    LaPlaceSettingsSearchEntry("AI 模型", ListSettingsCategory.AI_MODEL, "openai api key 模型 思考"),
    LaPlaceSettingsSearchEntry("关于", ListSettingsCategory.ABOUT, "版本")
)

/**
 * Pixel / Android 15 hierarchical drill-down Settings powered by shared [LaPlaceSettingsScaffold].
 */
@Composable
fun SettingsScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val prefs = uiState.data?.preferences ?: AppPreferences()
    val themeMode = LaPlaceThemeMode.fromRaw(prefs.effectiveTheme)

    var selectedCategory by rememberSaveable { mutableStateOf(ListSettingsCategory.APPEARANCE) }
    var phoneActiveCategory by rememberSaveable { mutableStateOf<ListSettingsCategory?>(null) }

    val categories = remember(
        themeMode,
        prefs.defaultSummaryLabel,
        uiState.activeProfile?.label,
        uiState.aiConfig.model
    ) {
        listOf(
            LaPlaceSettingsCategory(
                id = ListSettingsCategory.APPEARANCE,
                title = "外观",
                icon = Icons.Rounded.Palette,
                badgeColor = Color(0xFF7B4FC4),
                groupIndex = 0,
                subtitle = themeMode.labelZh
            ),
            LaPlaceSettingsCategory(
                id = ListSettingsCategory.CALENDAR_REMINDERS,
                title = "日历与提醒",
                icon = Icons.Rounded.NotificationsActive,
                badgeColor = Color(0xFF0F8A7E),
                groupIndex = 0,
                subtitle = prefs.defaultSummaryLabel
            ),
            LaPlaceSettingsCategory(
                id = ListSettingsCategory.SERVER_BACKUP,
                title = "服务器与备份",
                icon = Icons.Rounded.CloudSync,
                badgeColor = Color(0xFF2563EB),
                groupIndex = 1,
                subtitle = uiState.activeProfile?.label ?: "未连接"
            ),
            LaPlaceSettingsCategory(
                id = ListSettingsCategory.AI_MODEL,
                title = "AI 模型",
                icon = Icons.Rounded.AutoAwesome,
                badgeColor = Color(0xFF4E4DC4),
                groupIndex = 1,
                subtitle = uiState.aiConfig.model.ifBlank { "未配置" }
            ),
            LaPlaceSettingsCategory(
                id = ListSettingsCategory.ABOUT,
                title = "关于",
                icon = Icons.Rounded.Info,
                badgeColor = Color(0xFF5A5972),
                groupIndex = 2,
                subtitle = "v${BuildConfig.VERSION_NAME}"
            )
        )
    }

    LaPlaceSettingsScaffold(
        categories = categories,
        selectedCategoryId = selectedCategory,
        onSelectCategory = { selectedCategory = it },
        phoneActiveCategoryId = phoneActiveCategory,
        onPhoneActiveCategoryChange = { phoneActiveCategory = it },
        title = "设置",
        searchEntries = LIST_SETTINGS_SEARCH_ENTRIES,
        searchPlaceholder = "搜索设置",
        modifier = Modifier.fillMaxSize()
    ) { category ->
        when (category) {
            ListSettingsCategory.APPEARANCE -> AppearanceSettingsPane(repo = repo, uiState = uiState)
            ListSettingsCategory.CALENDAR_REMINDERS -> CalendarAndRemindersPane(repo = repo, uiState = uiState)
            ListSettingsCategory.SERVER_BACKUP -> ServerAndBackupPane(repo = repo, uiState = uiState)
            ListSettingsCategory.AI_MODEL -> {
                Box(modifier = Modifier.padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm)) {
                    AiModelConfigPanel(repo = repo, uiState = uiState, onSaved = {})
                }
            }

            ListSettingsCategory.ABOUT -> AboutSettingsPane(uiState = uiState)
        }
    }
}

@Composable
private fun AppearanceSettingsPane(
    repo: AppRepository,
    uiState: AppUiState
) {
    val scope = rememberCoroutineScope()
    val prefs = uiState.data?.preferences ?: AppPreferences()
    val currentTheme = LaPlaceThemeMode.fromRaw(prefs.effectiveTheme)
    var showThemeDialog by remember { mutableStateOf(false) }

    LaPlaceSectionLabel(title = "显示")

    LaPlaceListRow(
        title = "主题",
        subtitle = currentTheme.labelZh,
        onClick = { showThemeDialog = true }
    )

    LaPlaceSwitchRow(
        title = "纯黑背景",
        checked = uiState.oledTrueDark,
        onCheckedChange = { repo.setOledTrueDark(it) }
    )

    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.sm))

    LaPlaceSettingsAccentPicker(
        selectedAccent = prefs.effectiveAccent,
        defaultAccentHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX,
        onSelectHex = { hex ->
            val persistedValue = LaPlacePalettes.accentPresets
                .firstOrNull { it.hex.equals(hex, ignoreCase = true) }
                ?.key
                ?: hex
            scope.launch { repo.updatePreferences(mapOf("accent" to persistedValue)) }
        }
    )

    if (showThemeDialog) {
        LaPlaceRadioDialog(
            title = "主题",
            options = LaPlaceThemeMode.entries,
            selected = currentTheme,
            labelOf = { it.labelZh },
            onSelect = { mode ->
                scope.launch { repo.updatePreferences(mapOf("theme" to mode.rawValue)) }
            },
            onDismiss = { showThemeDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalendarAndRemindersPane(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = uiState.data?.preferences ?: AppPreferences()

    val upcoming = remember(uiState.data) {
        val snap = uiState.data ?: return@remember emptyList()
        ScheduleReminderPlanner.computeUpcomingReminders(snap, System.currentTimeMillis(), horizonDays = 7).take(12)
    }

    var hasNotifPerm by remember { mutableStateOf(NotificationHelper.hasPostNotificationPermission(context)) }
    var ignoringBattery by remember { mutableStateOf(NotificationHelper.isIgnoringBatteryOptimizations(context)) }
    var daemonNotifHidden by remember { mutableStateOf(NotificationHelper.isDaemonChannelHidden(context)) }
    var daemonAlive by remember { mutableStateOf(LaPlaceDaemonService.isDaemonAlive(context)) }

    var showWeekStartDialog by remember { mutableStateOf(false) }
    var showReminderModeDialog by remember { mutableStateOf(false) }
    var showLeadMinutesDialog by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPerm = NotificationHelper.hasPostNotificationPermission(context)
                ignoringBattery = NotificationHelper.isIgnoringBatteryOptimizations(context)
                daemonNotifHidden = NotificationHelper.isDaemonChannelHidden(context)
                daemonAlive = LaPlaceDaemonService.isDaemonAlive(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotifPerm = granted || NotificationHelper.hasPostNotificationPermission(context)
        if (granted) {
            LaPlaceDaemonService.start(context)
            daemonAlive = LaPlaceDaemonService.isDaemonAlive(context)
        }
    }

    val previewFmt = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm") }

    // Calendar preferences
    LaPlaceSectionLabel(title = "日历")
    LaPlaceListRow(
        title = "每周起始日",
        subtitle = if (prefs.effectiveWeekStart == 0) "周日" else "周一",
        onClick = { showWeekStartDialog = true }
    )
    LaPlaceSwitchRow(
        title = "显示农历",
        checked = prefs.effectiveShowLunar,
        onCheckedChange = { v -> scope.launch { repo.updatePreferences(mapOf("showLunar" to v)) } }
    )

    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))

    // Reminder rules
    LaPlaceSectionLabel(title = "提醒")
    LaPlaceSwitchRow(
        title = "日程提醒",
        checked = prefs.effectiveNotifyEnabled,
        onCheckedChange = { v -> scope.launch { repo.updatePreferences(mapOf("scheduleNotifyEnabled" to v)) } }
    )

    if (prefs.effectiveNotifyEnabled) {
        LaPlaceListRow(
            title = "提醒方式",
            subtitle = prefs.effectiveNotifyMode.label,
            onClick = { showReminderModeDialog = true }
        )

        if (prefs.effectiveNotifyMode == ScheduleReminderMode.BOTH ||
            prefs.effectiveNotifyMode == ScheduleReminderMode.LEAD_ONLY
        ) {
            LaPlaceListRow(
                title = "提前时间",
                subtitle = "${prefs.effectiveLeadMinutes} 分钟",
                onClick = { showLeadMinutesDialog = true }
            )
        }

        LaPlaceSwitchRow(
            title = "提醒提示音",
            checked = prefs.effectiveNotifySound,
            onCheckedChange = { v -> scope.launch { repo.updatePreferences(mapOf("scheduleNotifySound" to v)) } }
        )

        LaPlaceSwitchRow(
            title = "待办定时提醒",
            checked = prefs.effectiveTaskNotifyEnabled,
            onCheckedChange = { v -> scope.launch { repo.updatePreferences(mapOf("taskNotifyEnabled" to v)) } }
        )
    }

    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))

    // Permissions & background delivery
    LaPlaceSectionLabel(title = "通知权限")
    LaPlaceListRow(
        title = "后台提醒服务",
        subtitle = if (daemonAlive) "运行中" else "启动中",
        trailing = {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (daemonAlive) tokens.success else tokens.warning)
            )
        }
    )

    LaPlaceListRow(
        title = "系统通知",
        subtitle = if (hasNotifPerm) "已授权" else "未开启",
        trailing = {
            if (!hasNotifPerm) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
            }
        },
        onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPerm) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openAppNotificationSettings(context)
            }
        }
    )

    LaPlaceListRow(
        title = "电池优化",
        subtitle = if (ignoringBattery) "已放行" else "未放行",
        trailing = {
            if (!ignoringBattery) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
            }
        },
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                )
            }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
    )

    LaPlaceListRow(
        title = "自启动管理",
        trailing = {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
        },
        onClick = { openOemAutoStartSettings(context) }
    )

    LaPlaceListRow(
        title = "常驻通知栏",
        subtitle = if (daemonNotifHidden) "已隐藏" else "显示中",
        trailing = {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
        },
        onClick = { openDaemonChannelSettings(context) }
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
    ) {
        LaPlaceSecondaryButton(
            label = "应用信息",
            onClick = {
                LaPlaceDaemonService.start(context)
                openAppDetailsSettings(context)
            },
            modifier = Modifier.weight(1f)
        )
        LaPlacePrimaryButton(
            label = "测试通知",
            onClick = {
                if (!NotificationHelper.hasPostNotificationPermission(context) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    repo.sendTestNotification()
                }
            },
            modifier = Modifier.weight(1f)
        )
    }

    // Only render upcoming preview when there are actual scheduled reminders
    if (prefs.effectiveNotifyEnabled && upcoming.isNotEmpty()) {
        LaPlaceSectionLabel(title = "即将提醒")
        Box(modifier = Modifier.padding(horizontal = LaPlaceSpacing.lg)) {
            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                upcoming.take(8).forEachIndexed { idx, item ->
                    if (idx > 0) {
                        LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.sm))
                    }
                    val fireStr = Instant.ofEpochMilli(item.fireAtMillis)
                        .atZone(ZoneId.systemDefault())
                        .format(previewFmt)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                    ) {
                        Icon(
                            imageVector = if (item.offsetMinutes == 0) Icons.Rounded.NotificationsActive else Icons.Rounded.AccessAlarm,
                            contentDescription = null,
                            tint = if (item.offsetMinutes == 0) tokens.accent else tokens.warning,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.eventTitle,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (item.offsetMinutes == 0) "准点 · ${item.subtitle}" else "提前 ${item.offsetMinutes} 分钟 · ${item.subtitle}",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = fireStr,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = tokens.textSecondary
                        )
                    }
                }
            }
        }
    }

    if (showWeekStartDialog) {
        LaPlaceRadioDialog(
            title = "每周起始日",
            options = listOf(1, 0),
            selected = prefs.effectiveWeekStart,
            labelOf = { if (it == 0) "周日" else "周一" },
            onSelect = { v -> scope.launch { repo.updatePreferences(mapOf("weekStart" to v)) } },
            onDismiss = { showWeekStartDialog = false }
        )
    }

    if (showReminderModeDialog) {
        LaPlaceRadioDialog(
            title = "提醒方式",
            options = ScheduleReminderMode.entries,
            selected = prefs.effectiveNotifyMode,
            labelOf = { it.label },
            onSelect = { mode ->
                scope.launch { repo.updatePreferences(mapOf("scheduleNotifyMode" to mode.rawValue)) }
            },
            onDismiss = { showReminderModeDialog = false }
        )
    }

    if (showLeadMinutesDialog) {
        var customLead by remember(prefs.scheduleLeadMinutes) { mutableStateOf(prefs.effectiveLeadMinutes.toString()) }
        AlertDialog(
            onDismissRequest = { showLeadMinutesDialog = false },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = {
                Text(
                    text = "提前时间",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                    ) {
                        listOf(5, 10, 15, 30, 60).forEach { m ->
                            LaPlaceFilterChip(
                                label = "${m} 分钟",
                                selected = customLead == m.toString(),
                                onClick = { customLead = m.toString() }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customLead,
                        onValueChange = { s -> customLead = s.filter { it.isDigit() }.take(4) },
                        label = { Text("自定义（分钟）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val value = (customLead.toIntOrNull() ?: 10).coerceIn(1, 1440)
                        scope.launch { repo.updatePreferences(mapOf("scheduleLeadMinutes" to value)) }
                        showLeadMinutesDialog = false
                    }
                ) {
                    Text("确定", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeadMinutesDialog = false }) {
                    Text("取消", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun ServerAndBackupPane(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val rawJson = repo.fetchBackupExportJson() ?: return@launch
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(rawJson.toByteArray(Charsets.UTF_8))
                    }
                }.isSuccess
            }
            repo.showToast(if (ok) "已导出备份" else "导出失败")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val rawText = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            if (rawText.isNullOrBlank()) {
                repo.showToast("读取备份失败")
            } else {
                val fname = uri.lastPathSegment?.substringAfterLast('/') ?: "backup.json"
                repo.stageBackupImport(rawText, fname)
            }
        }
    }

    // Active server card (no memoryMB telemetry)
    LaPlaceSectionLabel(title = "当前节点")
    Box(modifier = Modifier.padding(horizontal = LaPlaceSpacing.lg)) {
        LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = uiState.activeProfile?.label ?: "未连接",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (uiState.syncState == "online") "已连接" else "重连中",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (uiState.syncState == "online") tokens.success else tokens.warning
                    )
                }

                Text(
                    text = uiState.activeProfile?.serverUrl ?: "—",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(LaPlaceSpacing.xs))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LaPlaceSecondaryButton(
                        label = "立即同步",
                        onClick = { scope.launch { repo.refresh() } },
                        modifier = Modifier.weight(1f)
                    )
                    LaPlaceSecondaryButton(
                        label = "断开连接",
                        destructive = true,
                        onClick = { repo.disconnect() },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    // Backup export / import
    LaPlaceSectionLabel(title = "数据备份")
    LaPlaceListRow(
        title = "导出备份",
        subtitle = if (uiState.isBackupBusy) "处理中…" else null,
        enabled = !uiState.isBackupBusy,
        trailing = {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
        },
        onClick = {
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))
            exportLauncher.launch("LaPlace-List-备份-$stamp.json")
        }
    )
    LaPlaceListRow(
        title = "导入备份",
        enabled = !uiState.isBackupBusy,
        trailing = {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
        },
        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
    )

    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))

    // Calendar feeds
    LaPlaceSectionLabel(title = "日历同步")
    LaPlaceListRow(
        title = "CalDAV 地址",
        subtitle = repo.api?.caldavUrl() ?: "—",
        trailing = {
            Text("复制", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
        },
        onClick = {
            repo.api?.caldavUrl()?.let {
                copyToClipboard(context, "CalDAV", it)
                repo.showToast("已复制")
            }
        }
    )
    LaPlaceListRow(
        title = "ICS 订阅链接",
        subtitle = repo.api?.icsFeedUrl() ?: "—",
        trailing = {
            Text("复制", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
        },
        onClick = {
            repo.api?.icsFeedUrl()?.let {
                copyToClipboard(context, "ICS", it)
                repo.showToast("已复制")
            }
        }
    )

    // Saved server profiles
    if (uiState.profiles.size > 1) {
        LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))
        LaPlaceSectionLabel(title = "已保存节点")
        uiState.profiles.forEach { profile ->
            val isActive = profile.id == uiState.activeProfile?.id
            LaPlaceListRow(
                title = profile.label,
                subtitle = profile.serverUrl,
                trailing = {
                    Text(
                        text = if (isActive) "当前" else "切换",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isActive) tokens.accent else tokens.textSecondary
                    )
                },
                onClick = if (isActive) null else {
                    { scope.launch { repo.switchProfile(profile) } }
                }
            )
        }
    }
}

@Composable
private fun AboutSettingsPane(uiState: AppUiState) {
    val tokens = LocalLaPlaceTokens.current
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LaPlaceSpacing.xl, vertical = LaPlaceSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
    ) {
        LaPlaceEmblem(
            size = 64.dp,
            showContainer = true,
            tint = tokens.accent
        )
        Spacer(modifier = Modifier.height(LaPlaceSpacing.xs))
        Text(
            text = "LaPlace List",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = tokens.textPrimary
        )
        Text(
            text = "v${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = tokens.textSecondary
        )
    }

    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))

    uiState.data?.server?.version?.takeIf { it.isNotBlank() }?.let { srvVer ->
        LaPlaceListRow(
            title = "服务端版本",
            subtitle = "v$srvVer"
        )
    }
    LaPlaceListRow(
        title = "应用信息",
        trailing = {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
        },
        onClick = { openAppDetailsSettings(context) }
    )
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun openDaemonChannelSettings(context: Context) {
    NotificationHelper.ensureChannels(context)
    runCatching {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, NotificationHelper.CHANNEL_DAEMON_STATUS)
        }
        context.startActivity(intent)
    }.onFailure { openAppNotificationSettings(context) }
}

private fun openOemAutoStartSettings(context: Context) {
    val candidates = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
    )
    for (cn in candidates) {
        val ok = runCatching {
            context.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (ok) return
    }
    openAppDetailsSettings(context)
}

private fun openAppNotificationSettings(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        context.startActivity(intent)
    }.onFailure { openAppDetailsSettings(context) }
}

private fun openAppDetailsSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        )
    }
}
