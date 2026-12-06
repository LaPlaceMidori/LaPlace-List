package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceChip
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.TaskItem
import com.laplacelist.android.data.TaskListItem
import com.laplacelist.android.ui.components.PriorityCheckbox
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch

@Composable
fun KanbanScreen(
    repo: AppRepository,
    uiState: AppUiState,
    onNewList: () -> Unit,
    onEditList: (TaskListItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val data = uiState.data
    val taskLists = remember(data?.lists) {
        data?.lists.orEmpty().filter { it.kind == "task" }
    }
    val validListIds = remember(taskLists) { taskLists.map { it.id }.toSet() }
    val allTasks = remember(data?.tasks) {
        data?.tasks.orEmpty().filter { it.kind == "task" && it.parent_id == null }
    }
    val unassignedTasks = remember(allTasks, validListIds) {
        allTasks.filter { it.list_id == null || it.list_id !in validListIds }
    }

    var addingColListId by remember { mutableStateOf<String?>(null) }
    var addingColTitle by remember { mutableStateOf("未归属") }
    var showAddCardDialog by remember { mutableStateOf(false) }
    var newCardTitle by remember { mutableStateOf("") }
    var deletingList by remember { mutableStateOf<TaskListItem?>(null) }

    val toggleTask: (TaskItem) -> Unit = { task ->
        val done = task.status == "done" || task.status == "wontdo"
        scope.launch {
            repo.updateTask(task.id, mapOf("status" to if (done) "todo" else "done"))
        }
    }
    val moveTask: (TaskItem, String?) -> Unit = { task, targetListId ->
        scope.launch {
            repo.updateTask(
                task.id,
                mapOf("list_id" to targetListId, "section_id" to null),
                toast = "已移动卡片"
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
        ) {
            Text(
                text = "${taskLists.size} 个清单 · ${allTasks.size} 项任务",
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            LaPlaceChip(
                label = "新建清单",
                icon = Icons.Rounded.Add,
                containerColor = tokens.accentContainer,
                contentColor = tokens.onAccentContainer,
                onClick = onNewList
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            taskLists.forEach { list ->
                val listTasks = allTasks.filter { it.list_id == list.id }
                KanbanColumn(
                    title = list.name,
                    accentColor = LPColors.parseHex(list.color, tokens.accent),
                    allLists = taskLists,
                    tasks = listTasks,
                    onAddCard = {
                        addingColListId = list.id
                        addingColTitle = list.name
                        newCardTitle = ""
                        showAddCardDialog = true
                    },
                    onEditList = { onEditList(list) },
                    onDeleteList = { deletingList = list },
                    onToggleTask = toggleTask,
                    onMoveTask = moveTask,
                    onClickTask = { repo.selectTask(it.id) }
                )
            }

            if (taskLists.isEmpty() || unassignedTasks.isNotEmpty()) {
                KanbanColumn(
                    title = "未归属",
                    accentColor = tokens.textTertiary,
                    allLists = taskLists,
                    tasks = unassignedTasks,
                    onAddCard = {
                        addingColListId = null
                        addingColTitle = "未归属"
                        newCardTitle = ""
                        showAddCardDialog = true
                    },
                    onEditList = null,
                    onDeleteList = null,
                    onToggleTask = toggleTask,
                    onMoveTask = moveTask,
                    onClickTask = { repo.selectTask(it.id) }
                )
            }
        }
    }

    if (showAddCardDialog) {
        AlertDialog(
            onDismissRequest = { showAddCardDialog = false },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = { Text("添加到「$addingColTitle」", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = newCardTitle,
                    onValueChange = { newCardTitle = it },
                    placeholder = { Text("输入任务标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val t = newCardTitle.trim()
                        if (t.isNotEmpty()) {
                            scope.launch {
                                repo.createTask(title = t, listId = addingColListId)
                            }
                            showAddCardDialog = false
                        }
                    },
                    enabled = newCardTitle.isNotBlank()
                ) { Text("添加", style = MaterialTheme.typography.labelLarge, color = tokens.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showAddCardDialog = false }) {
                    Text("取消", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                }
            }
        )
    }

    deletingList?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingList = null },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = { Text("删除清单", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Text(
                    text = "确定删除清单「${target.name}」吗？其中的任务将保留在未归属中。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        deletingList = null
                        scope.launch { repo.deleteList(id) }
                    }
                ) { Text("删除", style = MaterialTheme.typography.labelLarge, color = tokens.danger) }
            },
            dismissButton = {
                TextButton(onClick = { deletingList = null }) {
                    Text("取消", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun KanbanColumn(
    title: String,
    accentColor: Color,
    allLists: List<TaskListItem>,
    tasks: List<TaskItem>,
    onAddCard: () -> Unit,
    onEditList: (() -> Unit)?,
    onDeleteList: (() -> Unit)?,
    onToggleTask: (TaskItem) -> Unit,
    onMoveTask: (TaskItem, String?) -> Unit,
    onClickTask: (TaskItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var showColumnMenu by remember { mutableStateOf(false) }
    val sortedTasks = remember(tasks) {
        tasks.sortedWith(
            compareBy<TaskItem> { it.status == "done" || it.status == "wontdo" }
                .thenByDescending { it.is_pinned }
                .thenBy { it.sort_order }
        )
    }

    Surface(
        modifier = Modifier
            .width(284.dp)
            .fillMaxHeight(),
        shape = RoundedCornerShape(LaPlaceRadius.Card),
        color = tokens.surfaceInset,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.padding(LaPlaceSpacing.md)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = LaPlaceSpacing.xs, vertical = LaPlaceSpacing.xs)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = sortedTasks.size.toString(),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = tokens.textSecondary
                )
                if (onEditList != null || onDeleteList != null) {
                    Box {
                        IconButton(
                            onClick = { showColumnMenu = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "清单操作",
                                modifier = Modifier.size(18.dp),
                                tint = tokens.textSecondary
                            )
                        }
                        DropdownMenu(
                            expanded = showColumnMenu,
                            onDismissRequest = { showColumnMenu = false }
                        ) {
                            if (onEditList != null) {
                                DropdownMenuItem(
                                    text = { Text("编辑清单") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        showColumnMenu = false
                                        onEditList()
                                    }
                                )
                            }
                            if (onDeleteList != null) {
                                DropdownMenuItem(
                                    text = { Text("删除清单", color = tokens.danger) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = null,
                                            tint = tokens.danger,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        showColumnMenu = false
                                        onDeleteList()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                items(sortedTasks, key = { it.id }) { task ->
                    var showMoveMenu by remember { mutableStateOf(false) }
                    val due = DateHelper.shortDueLabel(task)
                    val done = task.status == "done" || task.status == "wontdo"
                    val canMove = allLists.isNotEmpty() || task.list_id != null

                    LaPlaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onClickTask(task) },
                        shape = RoundedCornerShape(LaPlaceRadius.Control),
                        contentPadding = PaddingValues(LaPlaceSpacing.md)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.Top) {
                                Box(modifier = Modifier.padding(top = 2.dp)) {
                                    PriorityCheckbox(task.priority, task.status, size = 18.dp) { onToggleTask(task) }
                                }
                                Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                                Text(
                                    text = task.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                                    color = if (done) tokens.textSecondary else tokens.textPrimary
                                )
                                if (canMove) {
                                    Box {
                                        IconButton(
                                            onClick = { showMoveMenu = true },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreVert,
                                                contentDescription = "移动卡片",
                                                tint = tokens.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = showMoveMenu,
                                            onDismissRequest = { showMoveMenu = false }
                                        ) {
                                            allLists.forEach { target ->
                                                DropdownMenuItem(
                                                    text = { Text("移至：${target.name}") },
                                                    leadingIcon = {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(8.dp)
                                                                .clip(CircleShape)
                                                                .background(LPColors.parseHex(target.color, tokens.accent))
                                                        )
                                                    },
                                                    enabled = target.id != task.list_id,
                                                    onClick = {
                                                        onMoveTask(task, target.id)
                                                        showMoveMenu = false
                                                    }
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("移至：未归属") },
                                                leadingIcon = {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(8.dp)
                                                            .clip(CircleShape)
                                                            .background(tokens.textTertiary)
                                                    )
                                                },
                                                enabled = task.list_id != null,
                                                onClick = {
                                                    onMoveTask(task, null)
                                                    showMoveMenu = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            if (due.text.isNotEmpty() || task.checklist.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)) {
                                    if (due.text.isNotEmpty()) {
                                        Text(
                                            text = due.text,
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = if (due.isOverdue) tokens.danger else tokens.textSecondary
                                        )
                                    }
                                    if (task.checklist.isNotEmpty()) {
                                        Text(
                                            text = "${task.checklist.count { it.done }}/${task.checklist.size}",
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = tokens.textSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    TextButton(onClick = onAddCard, modifier = Modifier.fillMaxWidth()) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = tokens.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(LaPlaceSpacing.xs))
                        Text("添加卡片", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
                    }
                }
            }
        }
    }
}
