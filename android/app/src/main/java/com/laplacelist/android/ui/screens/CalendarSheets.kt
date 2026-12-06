package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceColorSwatchRow
import com.laplace.ui.components.LaPlaceDatePickerDialog
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceSwitchRow
import com.laplace.ui.components.LaPlaceTimePickerDialog
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppPreferences
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.CalendarBookItem
import com.laplacelist.android.data.CalendarBookType
import com.laplacelist.android.data.CalendarEventHelper
import com.laplacelist.android.data.CalendarEventItem
import com.laplacelist.android.data.CalendarPresetItem
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.EventReminderCodec
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

data class CalendarEventDraft(
    val editing: CalendarEventItem? = null,
    val initialDate: LocalDate = LocalDate.now(),
    val initialHour: Int? = null,
    val initialAllDay: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalendarEventEditorSheet(
    draft: CalendarEventDraft,
    repo: AppRepository,
    uiState: AppUiState,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val calendars = remember(uiState.data?.calendars) { CalendarEventHelper.activeCalendars(uiState.data?.calendars) }
    val prefs = uiState.data?.preferences ?: AppPreferences()
    val editing = draft.editing

    var title by remember(editing?.id) { mutableStateOf(editing?.title ?: "") }
    var calendarId by remember(editing?.id) { mutableStateOf(editing?.calendar_id ?: calendars.firstOrNull()?.id ?: "cal_default") }
    var isAllDay by remember(editing?.id) { mutableStateOf(editing?.is_all_day ?: draft.initialAllDay) }

    val initStartDt = remember(draft) {
        if (editing != null) {
            DateHelper.parseDateTime(editing.start_at) ?: LocalDateTime.of(draft.initialDate, LocalTime.of(9, 0))
        } else {
            val h = draft.initialHour ?: (LocalTime.now().hour + 1).coerceIn(8, 22)
            LocalDateTime.of(draft.initialDate, LocalTime.of(h, 0))
        }
    }
    val initEndDt = remember(draft) {
        if (editing != null) {
            DateHelper.parseDateTime(editing.end_at) ?: initStartDt.plusHours(1)
        } else {
            initStartDt.plusHours(1)
        }
    }

    var startDate by remember(editing?.id) { mutableStateOf(initStartDt.toLocalDate()) }
    var startHour by remember(editing?.id) { mutableStateOf(initStartDt.hour) }
    var startMinute by remember(editing?.id) { mutableStateOf(initStartDt.minute) }

    var endDate by remember(editing?.id) { mutableStateOf(initEndDt.toLocalDate()) }
    var endHour by remember(editing?.id) { mutableStateOf(initEndDt.hour) }
    var endMinute by remember(editing?.id) { mutableStateOf(initEndDt.minute) }

    var repeatType by remember(editing?.id) { mutableStateOf(editing?.repeatRule?.type ?: "") }
    var hasRepeatUntil by remember(editing?.id) { mutableStateOf(!editing?.repeatRule?.until.isNullOrBlank()) }
    var repeatUntilDate by remember(editing?.id) {
        mutableStateOf(DateHelper.parseYmd(editing?.repeatRule?.until) ?: startDate.plusDays(30))
    }

    val decodedRem = remember(editing?.id) {
        EventReminderCodec.decode(editing?.reminders.orEmpty(), prefs.effectiveLeadMinutes)
    }
    var reminderChoice by remember(editing?.id) { mutableStateOf(decodedRem.choice) }
    var reminderLeadText by remember(editing?.id) { mutableStateOf(decodedRem.leadMinutes.toString()) }

    var location by remember(editing?.id) { mutableStateOf(editing?.location ?: "") }
    var notes by remember(editing?.id) { mutableStateOf(editing?.notes ?: "") }

    var showCalMenu by remember { mutableStateOf(false) }
    var showCreateCalendarDialog by remember { mutableStateOf(false) }
    var recentlyCreatedCalendars by remember(editing?.id) { mutableStateOf<List<CalendarBookItem>>(emptyList()) }
    var showRepeatMenu by remember { mutableStateOf(false) }
    var showRemMenu by remember { mutableStateOf(false) }
    var pickingDateTarget by remember { mutableStateOf<String?>(null) } // start | end | until
    var pickingTimeTarget by remember { mutableStateOf<String?>(null) } // start | end

    val availableCalendars = remember(calendars, recentlyCreatedCalendars) {
        val existingIds = calendars.map { it.id }.toSet()
        val extras = recentlyCreatedCalendars.filter { it.id !in existingIds }
        if (extras.isEmpty()) calendars else calendars + extras
    }

    fun commit() {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val sDt = LocalDateTime.of(startDate, LocalTime.of(startHour, startMinute))
        val rawEDt = LocalDateTime.of(endDate, LocalTime.of(endHour, endMinute))
        val eDt = if (rawEDt.isBefore(sDt)) sDt else rawEDt

        val startStr = if (isAllDay) DateHelper.formatYmd(startDate) else DateHelper.formatLocalDateTime(sDt)
        val endStr = if (isAllDay) {
            DateHelper.formatYmd(if (endDate.isBefore(startDate)) startDate else endDate)
        } else {
            DateHelper.formatLocalDateTime(eDt)
        }
        val leadMins = (reminderLeadText.toIntOrNull() ?: prefs.effectiveLeadMinutes).coerceIn(1, 1440)
        val remArr = if (isAllDay) emptyList() else EventReminderCodec.encode(reminderChoice, leadMins)
        val untilStr = if (repeatType.isNotEmpty() && hasRepeatUntil) DateHelper.formatYmd(repeatUntilDate) else ""

        scope.launch {
            if (editing != null) {
                val repVal: Any? = if (repeatType.isEmpty()) null else buildMap<String, Any> {
                    put("type", repeatType)
                    put("interval", 1)
                    if (untilStr.length >= 10) put("until", untilStr)
                }
                repo.updateCalendarEvent(
                    editing.id,
                    mapOf(
                        "title" to clean,
                        "calendar_id" to calendarId,
                        "is_all_day" to isAllDay,
                        "start_at" to startStr,
                        "end_at" to endStr,
                        "repeatRule" to repVal,
                        "reminders" to remArr,
                        "location" to location,
                        "notes" to notes
                    ),
                    toast = "已保存日程修改"
                )
            } else {
                repo.createCalendarEvent(
                    title = clean,
                    calendarId = calendarId,
                    startAt = startStr,
                    endAt = endStr,
                    isAllDay = isAllDay,
                    location = location,
                    notes = notes,
                    repeatType = repeatType,
                    repeatUntil = untilStr,
                    reminders = remArr
                )
            }
            onDismiss()
        }
    }

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (editing == null) "新建日程" else "编辑日程",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                if (editing != null) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                repo.deleteCalendarEvent(editing.id)
                                onDismiss()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "删除日程",
                            tint = tokens.danger
                        )
                    }
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                placeholder = { Text("输入日程标题") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Calendar Book Picker
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                Text(
                    text = "日历",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Box {
                    val curCal = availableCalendars.firstOrNull { it.id == calendarId }
                    LaPlaceSecondaryButton(
                        label = curCal?.name ?: "默认日历",
                        onClick = { showCalMenu = true },
                        modifier = Modifier.widthIn(max = 230.dp)
                    )
                    DropdownMenu(expanded = showCalMenu, onDismissRequest = { showCalMenu = false }) {
                        availableCalendars.forEach { cal ->
                            val isSelected = cal.id == calendarId
                            val calColor = LPColors.parseHex(cal.color, tokens.accent)
                            DropdownMenuItem(
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(calColor)
                                    )
                                },
                                text = {
                                    Text(
                                        text = cal.name,
                                        color = if (isSelected) tokens.accent else tokens.textPrimary,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已选",
                                            tint = tokens.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    calendarId = cal.id
                                    showCalMenu = false
                                }
                            )
                        }
                        LaPlaceDivider(modifier = Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = tokens.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            text = {
                                Text(
                                    text = "新建日历",
                                    color = tokens.accent,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            onClick = {
                                showCalMenu = false
                                showCreateCalendarDialog = true
                            }
                        )
                    }
                }
            }

            LaPlaceSwitchRow(
                title = "全天",
                checked = isAllDay,
                onCheckedChange = { isAllDay = it }
            )

            // Start & End Date/Time
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                Text("开始", style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary, modifier = Modifier.width(42.dp))
                LaPlaceSecondaryButton(
                    label = DateHelper.formatYmd(startDate),
                    onClick = { pickingDateTarget = "start" },
                    modifier = Modifier.weight(1f)
                )
                if (!isAllDay) {
                    LaPlaceSecondaryButton(
                        label = String.format("%02d:%02d", startHour, startMinute),
                        onClick = { pickingTimeTarget = "start" },
                        modifier = Modifier.weight(0.75f)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                Text("结束", style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary, modifier = Modifier.width(42.dp))
                LaPlaceSecondaryButton(
                    label = DateHelper.formatYmd(endDate),
                    onClick = { pickingDateTarget = "end" },
                    modifier = Modifier.weight(1f)
                )
                if (!isAllDay) {
                    LaPlaceSecondaryButton(
                        label = String.format("%02d:%02d", endHour, endMinute),
                        onClick = { pickingTimeTarget = "end" },
                        modifier = Modifier.weight(0.75f)
                    )
                }
            }

            // Repeat Rule
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("重复", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                Box {
                    val repLabel = mapOf(
                        "" to "不重复",
                        "daily" to "每天",
                        "workday" to "工作日",
                        "weekly" to "每周",
                        "monthly" to "每月",
                        "yearly" to "每年"
                    )[repeatType] ?: "不重复"
                    LaPlaceSecondaryButton(
                        label = repLabel,
                        onClick = { showRepeatMenu = true }
                    )
                    DropdownMenu(expanded = showRepeatMenu, onDismissRequest = { showRepeatMenu = false }) {
                        listOf(
                            "" to "不重复",
                            "daily" to "每天",
                            "workday" to "工作日",
                            "weekly" to "每周",
                            "monthly" to "每月",
                            "yearly" to "每年"
                        ).forEach { (k, lbl) ->
                            DropdownMenuItem(
                                text = { Text(lbl) },
                                onClick = {
                                    repeatType = k
                                    if (k.isEmpty()) hasRepeatUntil = false
                                    showRepeatMenu = false
                                }
                            )
                        }
                    }
                }
            }

            if (repeatType.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("截止日期", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                    if (hasRepeatUntil) {
                        LaPlaceSecondaryButton(
                            label = DateHelper.formatYmd(repeatUntilDate),
                            onClick = { pickingDateTarget = "until" }
                        )
                        IconButton(onClick = { hasRepeatUntil = false }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除截止", tint = tokens.textSecondary)
                        }
                    } else {
                        TextButton(onClick = { hasRepeatUntil = true; pickingDateTarget = "until" }) {
                            Text("永不结束", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
                        }
                    }
                }
            }

            // Per-event Independent Reminder Rule
            if (!isAllDay) {
                val options = EventReminderCodec.choiceOptions(prefs.defaultSummaryLabel)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("提醒", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                    Box {
                        val curLabel = options.firstOrNull { it.first == reminderChoice }?.second ?: "跟随默认"
                        LaPlaceSecondaryButton(
                            label = curLabel,
                            onClick = { showRemMenu = true }
                        )
                        DropdownMenu(expanded = showRemMenu, onDismissRequest = { showRemMenu = false }) {
                            options.forEach { (k, lbl) ->
                                DropdownMenuItem(
                                    text = { Text(lbl) },
                                    onClick = { reminderChoice = k; showRemMenu = false }
                                )
                            }
                        }
                    }
                }

                if (reminderChoice == "both" || reminderChoice == "lead_only") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(5, 10, 15, 30).forEach { m ->
                            LaPlaceFilterChip(
                                label = "${m}分",
                                selected = reminderLeadText == m.toString(),
                                onClick = { reminderLeadText = m.toString() }
                            )
                        }
                        OutlinedTextField(
                            value = reminderLeadText,
                            onValueChange = { s -> reminderLeadText = s.filter { it.isDigit() }.take(4) },
                            label = { Text("分钟") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.width(88.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = location,
                onValueChange = { location = it },
                label = { Text("地点") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("备注") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LaPlaceSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                LaPlaceSecondaryButton(
                    label = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                LaPlacePrimaryButton(
                    label = if (editing == null) "创建" else "保存",
                    enabled = title.isNotBlank(),
                    onClick = { commit() },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }

    if (showCreateCalendarDialog) {
        CreateCalendarBookDialog(
            repo = repo,
            onDismiss = { showCreateCalendarDialog = false },
            onCreated = { created ->
                recentlyCreatedCalendars = recentlyCreatedCalendars.filterNot { it.id == created.id } + created
                calendarId = created.id
                showCreateCalendarDialog = false
            }
        )
    }

    when (pickingDateTarget) {
        "start" -> LaPlaceDatePickerDialog(
            initialDate = startDate,
            onDismiss = { pickingDateTarget = null },
            onConfirm = {
                startDate = it
                if (endDate.isBefore(it)) endDate = it
                pickingDateTarget = null
            }
        )

        "end" -> LaPlaceDatePickerDialog(
            initialDate = endDate,
            onDismiss = { pickingDateTarget = null },
            onConfirm = {
                endDate = it
                pickingDateTarget = null
            }
        )

        "until" -> LaPlaceDatePickerDialog(
            initialDate = repeatUntilDate,
            onDismiss = { pickingDateTarget = null },
            onConfirm = {
                repeatUntilDate = it
                pickingDateTarget = null
            }
        )
    }

    when (pickingTimeTarget) {
        "start" -> LaPlaceTimePickerDialog(
            initialHour = startHour,
            initialMinute = startMinute,
            onDismiss = { pickingTimeTarget = null },
            onConfirm = { h, m ->
                startHour = h
                startMinute = m
                if (endDate == startDate && (endHour * 60 + endMinute) <= (h * 60 + m)) {
                    val nextH = (h + 1).coerceAtMost(23)
                    endHour = nextH
                    endMinute = m
                }
                pickingTimeTarget = null
            }
        )

        "end" -> LaPlaceTimePickerDialog(
            initialHour = endHour,
            initialMinute = endMinute,
            onDismiss = { pickingTimeTarget = null },
            onConfirm = { h, m ->
                endHour = h
                endMinute = m
                pickingTimeTarget = null
            }
        )
    }
}

@Composable
private fun CreateCalendarBookDialog(
    repo: AppRepository,
    onDismiss: () -> Unit,
    onCreated: (CalendarBookItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var colorHex by remember { mutableStateOf("#2563EB") }
    var calendarType by remember { mutableStateOf(CalendarBookType.NORMAL) }
    var isCreating by remember { mutableStateOf(false) }

    val dialogShape = RoundedCornerShape(LaPlaceRadius.Sheet)
    val containerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        modifier = if (tokens.isEInk) {
            Modifier.border(1.25.dp, tokens.hairline, dialogShape)
        } else {
            Modifier
        },
        shape = dialogShape,
        containerColor = containerColor,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textSecondary,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "新建日历",
                style = MaterialTheme.typography.headlineSmall,
                color = tokens.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("日历名称") },
                    placeholder = { Text("例如：工作、学习、家庭") },
                    singleLine = true,
                    enabled = !isCreating,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "日历属性",
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.textSecondary
                )
                LaPlaceSegmentedBar(
                    options = listOf(
                        CalendarBookType.NORMAL to CalendarBookType.NORMAL.label,
                        CalendarBookType.HOLIDAY to CalendarBookType.HOLIDAY.label,
                        CalendarBookType.SPECIAL to CalendarBookType.SPECIAL.label
                    ),
                    selected = calendarType,
                    onSelect = { calendarType = it },
                    enabled = !isCreating
                )
                Text(
                    text = "颜色",
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.textSecondary
                )
                LaPlaceColorSwatchRow(
                    selectedHex = colorHex,
                    onSelect = { if (!isCreating) colorHex = it }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = { if (!isCreating) onDismiss() },
                enabled = !isCreating
            ) {
                Text(
                    text = "取消",
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.textSecondary
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !isCreating,
                onClick = {
                    val clean = name.trim()
                    if (clean.isEmpty() || isCreating) return@TextButton
                    isCreating = true
                    scope.launch {
                        val created = repo.createCalendar(clean, colorHex, calendarType.rawValue)
                        isCreating = false
                        if (created != null) {
                            onCreated(created)
                        }
                    }
                }
            ) {
                if (isCreating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = tokens.accent
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "创建中…",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.accent
                    )
                } else {
                    Text(
                        text = "创建",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = if (name.isNotBlank()) tokens.accent else tokens.textTertiary
                    )
                }
            }
        }
    )
}

@Composable
fun CalendarBookAndSubscriptionSheet(
    editing: CalendarBookItem?,
    initialTab: String,
    repo: AppRepository,
    uiState: AppUiState,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var tabMode by remember { mutableStateOf(if (editing != null) "local" else initialTab) }
    var name by remember(editing?.id) { mutableStateOf(editing?.name ?: "") }
    var colorHex by remember(editing?.id) { mutableStateOf(editing?.color ?: "#2563EB") }
    var calendarType by remember(editing?.id) {
        mutableStateOf(editing?.effectiveCalendarType ?: CalendarBookType.NORMAL)
    }

    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var customColor by remember { mutableStateOf("#E5484D") }
    var busyKey by remember { mutableStateOf<String?>(null) }

    val presets = remember(uiState.data?.calendarPresets) {
        uiState.data?.calendarPresets?.takeIf { it.isNotEmpty() } ?: CalendarPresetItem.fallbackPresets
    }
    val subscriptions = uiState.data?.calendarSubscriptions.orEmpty()
    val customSubs = subscriptions.filter { it.preset_key.isEmpty() }

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            if (editing != null) {
                Text(
                    text = "编辑日历",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
            } else {
                LaPlaceSegmentedBar(
                    options = listOf("local" to "本地日历", "subscribe" to "第三方订阅"),
                    selected = tabMode,
                    onSelect = { tabMode = it }
                )
            }

            if (editing != null || tabMode == "local") {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("日历名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("日历属性", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                LaPlaceSegmentedBar(
                    options = listOf(
                        CalendarBookType.NORMAL to CalendarBookType.NORMAL.label,
                        CalendarBookType.HOLIDAY to CalendarBookType.HOLIDAY.label,
                        CalendarBookType.SPECIAL to CalendarBookType.SPECIAL.label
                    ),
                    selected = calendarType,
                    onSelect = { calendarType = it }
                )
                Text("颜色", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                LaPlaceColorSwatchRow(selectedHex = colorHex, onSelect = { colorHex = it })

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = LaPlaceSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                ) {
                    LaPlaceSecondaryButton(
                        label = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    LaPlacePrimaryButton(
                        label = if (editing == null) "创建" else "保存",
                        enabled = name.isNotBlank(),
                        onClick = {
                            val clean = name.trim()
                            if (clean.isNotEmpty()) {
                                scope.launch {
                                    if (editing != null) {
                                        repo.updateCalendar(
                                            editing.id,
                                            mapOf(
                                                "name" to clean,
                                                "color" to colorHex,
                                                "calendar_type" to calendarType.rawValue
                                            )
                                        )
                                    } else {
                                        repo.createCalendar(clean, colorHex, calendarType.rawValue)
                                    }
                                    onDismiss()
                                }
                            }
                        },
                        modifier = Modifier.weight(1.3f)
                    )
                }
            } else {
                Text("节假日与传统节日", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)

                presets.forEach { preset ->
                    val existing = subscriptions.firstOrNull { it.preset_key == preset.key }
                    val isBusy = busyKey == preset.key
                    LaPlaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = tokens.surfaceInset,
                        shape = RoundedCornerShape(LaPlaceRadius.Control),
                        contentPadding = PaddingValues(LaPlaceSpacing.md)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                        ) {
                            Text(preset.flag, style = MaterialTheme.typography.headlineMedium)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (existing != null) {
                                    Text(
                                        text = "${existing.synced_years} 年 · ${existing.event_count} 项",
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = tokens.success
                                    )
                                }
                            }
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.accent
                                )
                            } else if (existing != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    IconButton(
                                        onClick = {
                                            busyKey = preset.key
                                            scope.launch {
                                                repo.syncCalendarSubscription(existing.id)
                                                busyKey = null
                                            }
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "同步", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            busyKey = preset.key
                                            scope.launch {
                                                repo.unsubscribeCalendar(existing.id)
                                                busyKey = null
                                            }
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "取消订阅",
                                            tint = tokens.danger,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            } else {
                                LaPlacePrimaryButton(
                                    label = "导入",
                                    onClick = {
                                        busyKey = preset.key
                                        scope.launch {
                                            repo.subscribeThirdPartyCalendar(
                                                presetKey = preset.key,
                                                name = preset.name,
                                                color = preset.defaultColor
                                            )
                                            busyKey = null
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                LaPlaceDivider()
                Text("自定义 ICS 订阅", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    label = { Text("订阅地址") },
                    placeholder = { Text("https://...ics 或 webcal://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("日历名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LaPlaceColorSwatchRow(selectedHex = customColor, onSelect = { customColor = it })

                LaPlacePrimaryButton(
                    label = if (busyKey == "__custom__") "导入中…" else "添加订阅",
                    enabled = customUrl.isNotBlank() && busyKey == null,
                    loading = busyKey == "__custom__",
                    onClick = {
                        val u = customUrl.trim()
                        if (u.isNotEmpty()) {
                            busyKey = "__custom__"
                            scope.launch {
                                val ok = repo.subscribeThirdPartyCalendar(
                                    url = u,
                                    name = customName.trim().ifEmpty { "自定义订阅日历" },
                                    color = customColor
                                )
                                busyKey = null
                                if (ok) {
                                    customUrl = ""
                                    customName = ""
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (customSubs.isNotEmpty()) {
                    Text("已添加订阅", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                    customSubs.forEach { sub ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(LPColors.parseHex(sub.color, tokens.accent))
                            )
                            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = sub.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.textPrimary
                                )
                                Text(
                                    text = "${sub.synced_years} 年 · ${sub.event_count} 项",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = tokens.textSecondary
                                )
                            }
                            IconButton(onClick = { scope.launch { repo.syncCalendarSubscription(sub.id) } }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "同步")
                            }
                            IconButton(onClick = { scope.launch { repo.unsubscribeCalendar(sub.id) } }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "取消订阅", tint = tokens.danger)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(LaPlaceSpacing.md))
            }
        }
    }
}
