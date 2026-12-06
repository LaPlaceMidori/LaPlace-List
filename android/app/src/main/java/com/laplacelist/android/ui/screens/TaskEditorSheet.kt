package com.laplacelist.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceDatePickerDialog
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceTimePickerDialog
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.ChecklistItem
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.TaskItem
import com.laplacelist.android.data.TaskQuadrant
import com.laplacelist.android.data.TaskTimeHelper
import com.laplacelist.android.data.TaskTimeKind
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorSheet(
    task: TaskItem,
    repo: AppRepository,
    uiState: AppUiState,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val lists = uiState.data?.lists.orEmpty()
    val allSections = uiState.data?.sections.orEmpty()
    val allTags = uiState.data?.tags.orEmpty()

    var title by remember(task.id) { mutableStateOf(task.title) }
    var content by remember(task.id) { mutableStateOf(task.content) }
    var status by remember(task.id) { mutableStateOf(task.status) }
    var priority by remember(task.id) { mutableStateOf(task.priority) }
    var quadrant by remember(task.id) { mutableStateOf(task.effectiveQuadrant()) }
    var isPinned by remember(task.id) { mutableStateOf(task.is_pinned) }
    var listId by remember(task.id) { mutableStateOf(task.list_id) }
    var sectionId by remember(task.id) { mutableStateOf(task.section_id) }

    val initialKind = remember(task.id) { TaskTimeHelper.classify(task) }
    var timeMode by remember(task.id) {
        mutableStateOf(
            when (initialKind) {
                TaskTimeKind.NoDeadline -> "none"
                is TaskTimeKind.DateOnly -> "date"
                is TaskTimeKind.DateAndTime -> "datetime"
            }
        )
    }
    var pickedDate by remember(task.id) {
        mutableStateOf(DateHelper.parseYmd(task.due_date ?: task.start_date) ?: LocalDate.now())
    }
    var pickedHour by remember(task.id) {
        val hm = DateHelper.timePart(task.start_date ?: task.due_date)
        val mins = DateHelper.parseHmToMinutes(hm)
        mutableStateOf(if (mins != null) mins / 60 else 9)
    }
    var pickedMinute by remember(task.id) {
        val hm = DateHelper.timePart(task.start_date ?: task.due_date)
        val mins = DateHelper.parseHmToMinutes(hm)
        mutableStateOf(if (mins != null) mins % 60 else 0)
    }

    var repeatType by remember(task.id) { mutableStateOf(task.repeatRule?.type ?: "") }
    var checklist by remember(task.id) { mutableStateOf(task.checklist) }
    var newCheckText by remember { mutableStateOf("") }
    var selectedTags by remember(task.id) { mutableStateOf(task.tags.toSet()) }

    var showDateDialog by remember { mutableStateOf(false) }
    var showTimeDialog by remember { mutableStateOf(false) }
    var showListMenu by remember { mutableStateOf(false) }
    var showRepeatMenu by remember { mutableStateOf(false) }

    val listSections = allSections.filter { it.list_id == listId }

    fun saveTask() {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val dueVal: Any?
        val startVal: Any?
        val isAllDay: Boolean
        when (timeMode) {
            "none" -> {
                dueVal = null; startVal = null; isAllDay = true
            }

            "date" -> {
                val d = DateHelper.formatYmd(pickedDate)
                dueVal = d; startVal = d; isAllDay = true
            }

            else -> {
                val dt = DateHelper.formatLocalDateTime(LocalDateTime.of(pickedDate, LocalTime.of(pickedHour, pickedMinute)))
                dueVal = dt; startVal = dt; isAllDay = false
            }
        }
        val repVal: Any? = if (repeatType.isBlank()) null else mapOf(
            "type" to repeatType,
            "interval" to 1,
            "basis" to if (repeatType == "ebbinghaus") "completion" else "due"
        )
        val patch = mapOf<String, Any?>(
            "title" to clean,
            "content" to content,
            "status" to status,
            "priority" to priority,
            "quadrant" to quadrant.rawValue,
            "is_pinned" to isPinned,
            "list_id" to listId,
            "section_id" to sectionId,
            "due_date" to dueVal,
            "start_date" to startVal,
            "is_all_day" to isAllDay,
            "repeatRule" to repVal,
            "checklist" to checklist.map { mapOf("id" to it.id, "title" to it.title, "done" to it.done) },
            "tags" to selectedTags.toList()
        )
        scope.launch {
            repo.updateTask(task.id, patch, toast = "已保存任务修改")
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
                    text = "任务详情",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = { isPinned = !isPinned }) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = "置顶",
                        tint = if (isPinned) tokens.accent else tokens.textSecondary
                    )
                }
                IconButton(
                    onClick = {
                        scope.launch {
                            repo.deleteTask(task.id)
                            onDismiss()
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        tint = tokens.danger
                    )
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("备注") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )

            Text("状态", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceSegmentedBar(
                options = listOf("todo" to "待办", "done" to "已完成", "wontdo" to "放弃"),
                selected = status,
                onSelect = { status = it }
            )

            Text("四象限", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)) {
                TaskQuadrant.entries.chunked(2).forEach { pair ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        pair.forEach { q ->
                            val active = quadrant == q
                            val qColor = LPColors.parseHex(q.colorHex)
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(LaPlaceRadius.Control))
                                    .clickable {
                                        quadrant = q
                                        priority = q.priority
                                    },
                                shape = RoundedCornerShape(LaPlaceRadius.Control),
                                color = if (active) qColor else tokens.surfaceInset,
                                border = if (active) null else BorderStroke(0.6.dp, tokens.hairline)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (active) Color.White else qColor)
                                    )
                                    Text(
                                        text = q.label,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (active) Color.White else tokens.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text("优先级", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceSegmentedBar(
                options = listOf(0 to "无", 1 to "低", 3 to "中", 5 to "高"),
                selected = priority,
                onSelect = { p ->
                    priority = p
                    quadrant = when (p) {
                        5 -> TaskQuadrant.Q1
                        3 -> TaskQuadrant.Q2
                        1 -> TaskQuadrant.Q3
                        else -> TaskQuadrant.Q4
                    }
                }
            )

            Text("截止时间", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceSegmentedBar(
                options = listOf("none" to "无截止日期", "date" to "仅日期", "datetime" to "日期+时间"),
                selected = timeMode,
                onSelect = { timeMode = it }
            )

            if (timeMode != "none") {
                Row(horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
                    LaPlaceSecondaryButton(
                        label = DateHelper.formatYmd(pickedDate),
                        icon = Icons.Rounded.CalendarToday,
                        onClick = { showDateDialog = true },
                        modifier = Modifier.weight(1f)
                    )
                    if (timeMode == "datetime") {
                        LaPlaceSecondaryButton(
                            label = String.format("%02d:%02d", pickedHour, pickedMinute),
                            icon = Icons.Rounded.Schedule,
                            onClick = { showTimeDialog = true },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // List & Repeat pickers
            Row(horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
                Box(modifier = Modifier.weight(1f)) {
                    val curListName = lists.firstOrNull { it.id == listId }?.name ?: "未归属清单"
                    LaPlaceSecondaryButton(
                        label = "清单：$curListName",
                        onClick = { showListMenu = true },
                        modifier = Modifier.fillMaxWidth()
                    )
                    DropdownMenu(expanded = showListMenu, onDismissRequest = { showListMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("未归属清单") },
                            onClick = { listId = null; sectionId = null; showListMenu = false }
                        )
                        lists.forEach { l ->
                            DropdownMenuItem(
                                text = { Text(l.name) },
                                onClick = { listId = l.id; sectionId = null; showListMenu = false }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    val repLabel = mapOf(
                        "" to "不重复",
                        "daily" to "每天",
                        "workday" to "工作日",
                        "weekly" to "每周",
                        "monthly" to "每月",
                        "yearly" to "每年",
                        "lunar_yearly" to "农历每年",
                        "ebbinghaus" to "艾宾浩斯"
                    )[repeatType] ?: "不重复"
                    LaPlaceSecondaryButton(
                        label = "重复：$repLabel",
                        onClick = { showRepeatMenu = true },
                        modifier = Modifier.fillMaxWidth()
                    )
                    DropdownMenu(expanded = showRepeatMenu, onDismissRequest = { showRepeatMenu = false }) {
                        listOf(
                            "" to "不重复",
                            "daily" to "每天",
                            "workday" to "每个工作日",
                            "weekly" to "每周",
                            "monthly" to "每月",
                            "yearly" to "每年",
                            "lunar_yearly" to "农历每年",
                            "ebbinghaus" to "艾宾浩斯记忆曲线"
                        ).forEach { (k, lbl) ->
                            DropdownMenuItem(
                                text = { Text(lbl) },
                                onClick = { repeatType = k; showRepeatMenu = false }
                            )
                        }
                    }
                }
            }

            if (listSections.isNotEmpty()) {
                Text("分组", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                ) {
                    LaPlaceFilterChip(
                        label = "未分组",
                        selected = sectionId == null,
                        onClick = { sectionId = null }
                    )
                    listSections.forEach { sec ->
                        LaPlaceFilterChip(
                            label = sec.name,
                            selected = sectionId == sec.id,
                            onClick = { sectionId = sec.id }
                        )
                    }
                }
            }

            if (allTags.isNotEmpty()) {
                Text("标签", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                ) {
                    allTags.forEach { tg ->
                        val active = selectedTags.contains(tg.name)
                        LaPlaceFilterChip(
                            label = "#${tg.name}",
                            selected = active,
                            dotColor = LPColors.parseHex(tg.color, tokens.accent),
                            onClick = {
                                selectedTags = if (active) selectedTags - tg.name else selectedTags + tg.name
                            }
                        )
                    }
                }
            }

            // Checklist
            Text(
                text = "子任务（${checklist.count { it.done }}/${checklist.size}）",
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = tokens.textSecondary
            )
            checklist.forEachIndexed { idx, ck ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = ck.done,
                        onCheckedChange = { checked ->
                            checklist = checklist.mapIndexed { i, item -> if (i == idx) item.copy(done = checked) else item }
                        }
                    )
                    Text(
                        text = ck.title,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        textDecoration = if (ck.done) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (ck.done) tokens.textSecondary else tokens.textPrimary
                    )
                    IconButton(onClick = { checklist = checklist.filterIndexed { i, _ -> i != idx } }) {
                        Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(18.dp))
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                OutlinedTextField(
                    value = newCheckText,
                    onValueChange = { newCheckText = it },
                    placeholder = { Text("添加子任务") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                LaPlaceSecondaryButton(
                    label = "添加",
                    onClick = {
                        val t = newCheckText.trim()
                        if (t.isNotEmpty()) {
                            checklist = checklist + ChecklistItem(
                                id = "ck_${System.currentTimeMillis()}",
                                title = t,
                                done = false
                            )
                            newCheckText = ""
                        }
                    }
                )
            }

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
                    label = "保存",
                    enabled = title.isNotBlank(),
                    onClick = { saveTask() },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }

    if (showDateDialog) {
        LaPlaceDatePickerDialog(
            initialDate = pickedDate,
            onDismiss = { showDateDialog = false },
            onConfirm = { pickedDate = it; showDateDialog = false }
        )
    }
    if (showTimeDialog) {
        LaPlaceTimePickerDialog(
            initialHour = pickedHour,
            initialMinute = pickedMinute,
            onDismiss = { showTimeDialog = false },
            onConfirm = { h, m -> pickedHour = h; pickedMinute = m; showTimeDialog = false }
        )
    }
}
