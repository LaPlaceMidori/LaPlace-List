package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceChip
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.TaskItem
import com.laplacelist.android.data.TaskListItem
import com.laplacelist.android.data.TaskScope
import com.laplacelist.android.data.TaskTimeHelper
import com.laplacelist.android.ui.components.PriorityCheckbox
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

@Composable
fun TasksScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val data = uiState.data
    val tasks = data?.tasks.orEmpty().filter { it.kind == "task" }
    val deletedTasks = data?.deletedTasks.orEmpty()
    val lists = data?.lists.orEmpty()

    var quickInput by remember { mutableStateOf("") }
    var showSortMenu by remember { mutableStateOf(false) }
    var nowTick by remember { mutableStateOf(LocalDateTime.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowTick = LocalDateTime.now()
        }
    }

    val todayDate = nowTick.toLocalDate()
    val todayKey = DateHelper.formatYmd(todayDate)
    val next7Key = DateHelper.offsetKey(7, todayDate)

    val filteredTasks = remember(
        tasks,
        deletedTasks,
        uiState.scope,
        uiState.searchText,
        uiState.sortMode,
        uiState.showCompleted,
        nowTick
    ) {
        val base = when (val sc = uiState.scope) {
            TaskScope.Today -> tasks.filter { it.parent_id == null && TaskTimeHelper.appearsInToday(it, nowTick) }
            TaskScope.Next7 -> tasks.filter {
                if (it.parent_id != null) return@filter false
                if (it.status != "todo" && !uiState.showCompleted) return@filter false
                val d = DateHelper.datePart(it.due_date ?: it.start_date)
                d.isEmpty() || d <= next7Key
            }

            TaskScope.All -> tasks.filter { it.parent_id == null }
            TaskScope.Done -> tasks.filter { it.status == "done" || it.status == "wontdo" }
            TaskScope.Trash -> deletedTasks
            is TaskScope.CustomList -> tasks.filter { it.parent_id == null && it.list_id == sc.listId }
            is TaskScope.Tag -> tasks.filter { it.tags.contains(sc.name) }
        }

        val visFiltered = if (uiState.scope == TaskScope.Done || uiState.scope == TaskScope.Trash || uiState.showCompleted) {
            base
        } else {
            base.filter { it.status == "todo" }
        }

        val q = uiState.searchText.trim().lowercase()
        val searched = if (q.isEmpty()) visFiltered else visFiltered.filter {
            it.title.lowercase().contains(q) ||
                it.content.lowercase().contains(q) ||
                it.tags.any { tg -> tg.lowercase().contains(q) }
        }

        when (uiState.sortMode) {
            "priority" -> searched.sortedWith(
                compareBy<TaskItem> { it.status == "todo" }
                    .thenByDescending { it.priority }
                    .thenBy { it.sort_order }
            )

            "due" -> searched.sortedWith(
                compareBy<TaskItem> { it.status == "todo" }
                    .thenBy { (it.due_date ?: it.start_date ?: "9999").ifEmpty { "9999" } }
            )

            else -> {
                if (uiState.scope == TaskScope.Today) {
                    searched.sortedWith(
                        compareBy<TaskItem> { it.status == "todo" }
                            .thenByDescending { it.is_pinned }
                            .thenBy { TaskTimeHelper.todaySlot(it, nowTick).sortMinutes }
                            .thenBy { TaskTimeHelper.todaySlot(it, nowTick).subOrder }
                            .thenByDescending { it.priority }
                    )
                } else {
                    searched.sortedWith(
                        compareBy<TaskItem> { it.status == "todo" }
                            .thenByDescending { it.is_pinned }
                            .thenByDescending { it.priority }
                            .thenBy { it.sort_order }
                    )
                }
            }
        }
    }

    val listMap = remember(lists) { lists.associateBy { it.id } }

    val firstActiveIndex = remember(uiState.scope, filteredTasks) {
        when (uiState.scope) {
            TaskScope.Done, TaskScope.Trash -> 0
            else -> filteredTasks.indexOfFirst { it.status == "todo" }.takeIf { it >= 0 } ?: 0
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(uiState.scope, todayKey, firstActiveIndex, uiState.showCompleted) {
        if (filteredTasks.isNotEmpty()) {
            listState.scrollToItem(firstActiveIndex.coerceIn(0, filteredTasks.size - 1))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        // Quick Add Bar (hidden in Done / Trash)
        if (uiState.scope != TaskScope.Done && uiState.scope != TaskScope.Trash) {
            LaPlaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                contentPadding = PaddingValues(horizontal = LaPlaceSpacing.md, vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = tokens.accent
                    )
                    Spacer(modifier = Modifier.width(LaPlaceSpacing.xs))
                    TextField(
                        value = quickInput,
                        onValueChange = { quickInput = it },
                        placeholder = {
                            Text(
                                text = if (uiState.scope == TaskScope.Today) "添加今日任务…" else "添加任务…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.textPrimary),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                val txt = quickInput.trim()
                                if (txt.isNotEmpty()) {
                                    quickInput = ""
                                    val defList = (uiState.scope as? TaskScope.CustomList)?.listId
                                    val defDue = if (uiState.scope == TaskScope.Today || uiState.scope == TaskScope.Next7) todayKey else null
                                    scope.launch { repo.quickAddTask(txt, defaultListId = defList, defaultDue = defDue) }
                                }
                            }
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    if (quickInput.isNotBlank()) {
                        IconButton(
                            onClick = {
                                val txt = quickInput.trim()
                                quickInput = ""
                                val defList = (uiState.scope as? TaskScope.CustomList)?.listId
                                val defDue = if (uiState.scope == TaskScope.Today || uiState.scope == TaskScope.Next7) todayKey else null
                                scope.launch { repo.quickAddTask(txt, defaultListId = defList, defaultDue = defDue) }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "添加",
                                tint = tokens.accent
                            )
                        }
                    }
                }
            }
        }

        // Toolbar row: counts / showCompleted / sort / empty trash
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
        ) {
            Text(
                text = when (uiState.scope) {
                    TaskScope.Trash -> "${filteredTasks.size} 项已删除"
                    TaskScope.Done -> "${filteredTasks.size} 项已完成"
                    else -> "${filteredTasks.count { it.status == "todo" }} 项待办"
                },
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = tokens.textSecondary
            )
            Spacer(modifier = Modifier.weight(1f))

            if (uiState.scope == TaskScope.Trash && filteredTasks.isNotEmpty()) {
                TextButton(onClick = { scope.launch { repo.emptyTrash() } }) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = null,
                        tint = tokens.danger,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(LaPlaceSpacing.xs))
                    Text("清空", style = MaterialTheme.typography.labelLarge, color = tokens.danger)
                }
            } else if (uiState.scope != TaskScope.Done && uiState.scope != TaskScope.Trash) {
                LaPlaceFilterChip(
                    label = "已完成",
                    selected = uiState.showCompleted,
                    onClick = { repo.setShowCompleted(!uiState.showCompleted) }
                )
                Box {
                    LaPlaceFilterChip(
                        label = when (uiState.sortMode) {
                            "priority" -> "优先级"
                            "due" -> "时间"
                            else -> "排序"
                        },
                        selected = uiState.sortMode != "default",
                        leadingIcon = Icons.AutoMirrored.Rounded.Sort,
                        onClick = { showSortMenu = true }
                    )
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("默认排序") },
                            onClick = { repo.setSortMode("default"); showSortMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("按截止时间") },
                            onClick = { repo.setSortMode("due"); showSortMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("按优先级") },
                            onClick = { repo.setSortMode("priority"); showSortMenu = false }
                        )
                    }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
        ) {
            if (filteredTasks.isEmpty()) {
                item(key = "empty") {
                    val hasHiddenTodayCompleted = uiState.scope == TaskScope.Today &&
                        !uiState.showCompleted &&
                        tasks.any {
                            it.parent_id == null && it.status != "todo" && TaskTimeHelper.appearsInToday(it, nowTick)
                        }
                    LaPlaceEmptyState(
                        icon = when (uiState.scope) {
                            TaskScope.Today -> Icons.Outlined.WbSunny
                            TaskScope.Trash -> Icons.Outlined.DeleteOutline
                            else -> Icons.Outlined.TaskAlt
                        },
                        title = when (uiState.scope) {
                            TaskScope.Today -> if (hasHiddenTodayCompleted) "今日待办已全部完成" else "今天暂无待办任务"
                            TaskScope.Trash -> "垃圾桶为空"
                            TaskScope.Done -> "暂无已完成任务"
                            else -> "暂无待办任务"
                        },
                        subtitle = null
                    )
                }
            } else {
                items(filteredTasks, key = { "${uiState.scope}_${it.id}" }) { task ->
                    TaskRowCard(
                        task = task,
                        list = task.list_id?.let { listMap[it] },
                        isTodayScope = uiState.scope == TaskScope.Today,
                        isTrash = uiState.scope == TaskScope.Trash,
                        now = nowTick,
                        onToggleDone = {
                            val nextStatus = if (task.status == "done") "todo" else "done"
                            scope.launch { repo.updateTask(task.id, mapOf("status" to nextStatus)) }
                        },
                        onClick = { repo.selectTask(task.id) },
                        onRestore = { scope.launch { repo.restoreTask(task.id) } },
                        onPermanentDelete = { scope.launch { repo.deleteTask(task.id, permanent = true) } }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(LaPlaceSpacing.xxl)) }
        }
    }
}

@Composable
private fun TaskRowCard(
    task: TaskItem,
    list: TaskListItem?,
    isTodayScope: Boolean,
    isTrash: Boolean,
    now: LocalDateTime,
    onToggleDone: () -> Unit,
    onClick: () -> Unit,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val done = task.status == "done" || task.status == "wontdo"
    val badge = if (isTodayScope) {
        val slot = TaskTimeHelper.todaySlot(task, now)
        val lbl = if (slot.expiredDetail != null) "${slot.timeLabel} · ${slot.expiredDetail}" else slot.timeLabel
        Triple(lbl, slot.isExpired, slot.isNoDeadline)
    } else {
        val b = TaskTimeHelper.listBadge(task, now)
        Triple(b.text, b.isExpired, b.isNoDeadline)
    }

    LaPlaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (done && !isTrash) 0.52f else 1f),
        onClick = onClick,
        shape = RoundedCornerShape(LaPlaceRadius.Card),
        contentPadding = PaddingValues(horizontal = LaPlaceSpacing.md, vertical = LaPlaceSpacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            if (!isTrash) {
                Box(modifier = Modifier.padding(top = 2.dp)) {
                    PriorityCheckbox(priority = task.priority, status = task.status, onToggle = onToggleDone)
                }
                Spacer(modifier = Modifier.width(LaPlaceSpacing.md))
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (task.is_pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "置顶",
                            tint = tokens.accent,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = if (done) tokens.textSecondary else tokens.textPrimary,
                        textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                ) {
                    if (badge.first.isNotEmpty()) {
                        Text(
                            text = if (badge.second) "${badge.first} · 已过期" else badge.first,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = when {
                                badge.second -> tokens.danger
                                badge.third -> tokens.textTertiary
                                else -> tokens.accent
                            }
                        )
                    }
                    if (list != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(LPColors.parseHex(list.color, tokens.accent))
                            )
                            Text(
                                text = list.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (task.checklist.isNotEmpty()) {
                        Text(
                            text = "${task.checklist.count { it.done }}/${task.checklist.size}",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = tokens.textSecondary
                        )
                    }
                    if (!task.repeatRule?.type.isNullOrBlank()) {
                        Icon(
                            imageVector = Icons.Rounded.Repeat,
                            contentDescription = "重复",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                if (task.tags.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        task.tags.take(4).forEach { tg ->
                            LaPlaceChip(
                                label = "#$tg",
                                containerColor = tokens.accentContainer,
                                contentColor = tokens.onAccentContainer
                            )
                        }
                    }
                }
            }

            if (isTrash) {
                IconButton(onClick = onRestore) {
                    Icon(
                        imageVector = Icons.Rounded.RestoreFromTrash,
                        contentDescription = "恢复",
                        tint = tokens.accent
                    )
                }
                IconButton(onClick = onPermanentDelete) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = "永久删除",
                        tint = tokens.danger
                    )
                }
            }
        }
    }
}
