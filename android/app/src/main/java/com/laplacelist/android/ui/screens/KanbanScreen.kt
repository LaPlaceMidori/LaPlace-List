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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.DeleteOutline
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceChip
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.MainModule
import com.laplacelist.android.data.SectionItem
import com.laplacelist.android.data.TaskItem
import com.laplacelist.android.data.TaskScope
import com.laplacelist.android.ui.components.PriorityCheckbox
import kotlinx.coroutines.launch

@Composable
fun KanbanScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val data = uiState.data
    val taskLists = data?.lists.orEmpty().filter { it.kind == "task" }
    val scopedListId = (uiState.scope as? TaskScope.CustomList)?.listId

    var selectedListId by remember(scopedListId, taskLists) {
        mutableStateOf(
            scopedListId
                ?: taskLists.firstOrNull { it.view_mode == "kanban" }?.id
                ?: taskLists.firstOrNull()?.id
                ?: "__unassigned__"
        )
    }
    val activeListId = if (selectedListId == "__unassigned__") null else selectedListId
    val activeList = taskLists.firstOrNull { it.id == activeListId }

    val sections = data?.sections.orEmpty().filter { it.list_id == activeListId }
    val tasks = data?.tasks.orEmpty().filter { it.kind == "task" && it.list_id == activeListId }

    var showListPicker by remember { mutableStateOf(false) }
    var showAddSectionDialog by remember { mutableStateOf(false) }
    var newSectionName by remember { mutableStateOf("") }
    var addingColSectionId by remember { mutableStateOf<String?>(null) }
    var showAddCardDialog by remember { mutableStateOf(false) }
    var newCardTitle by remember { mutableStateOf("") }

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
            Box {
                LaPlaceFilterChip(
                    label = activeList?.name ?: "全部任务",
                    selected = true,
                    leadingIcon = Icons.Rounded.ArrowDropDown,
                    onClick = { showListPicker = true }
                )
                DropdownMenu(expanded = showListPicker, onDismissRequest = { showListPicker = false }) {
                    DropdownMenuItem(
                        text = { Text("全部任务") },
                        onClick = { selectedListId = "__unassigned__"; showListPicker = false }
                    )
                    taskLists.forEach { l ->
                        DropdownMenuItem(
                            text = { Text(l.name) },
                            onClick = { selectedListId = l.id; showListPicker = false }
                        )
                    }
                }
            }

            if (activeList != null && scopedListId != null) {
                LaPlaceChip(
                    label = "列表视图",
                    icon = Icons.AutoMirrored.Rounded.List,
                    onClick = {
                        repo.selectModule(MainModule.TASKS)
                        scope.launch { repo.updateList(activeList.id, mapOf("view_mode" to MainModule.TASKS.rawValue)) }
                    }
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            LaPlaceChip(
                label = "新建分组",
                icon = Icons.Rounded.Add,
                containerColor = tokens.accentContainer,
                contentColor = tokens.onAccentContainer,
                onClick = { showAddSectionDialog = true }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            sections.forEach { sec ->
                KanbanColumn(
                    title = sec.name,
                    allSections = sections,
                    tasks = tasks.filter { it.section_id == sec.id },
                    onAddCard = { addingColSectionId = sec.id; newCardTitle = ""; showAddCardDialog = true },
                    onDeleteSection = { scope.launch { repo.deleteSection(sec.id) } },
                    onToggleTask = { t ->
                        scope.launch {
                            repo.updateTask(t.id, mapOf("status" to if (t.status == "done") "todo" else "done"))
                        }
                    },
                    onMoveTask = { t, targetSecId ->
                        scope.launch { repo.updateTask(t.id, mapOf("section_id" to targetSecId), toast = "已移动卡片") }
                    },
                    onClickTask = { repo.selectTask(it.id) }
                )
            }

            if (sections.isEmpty() || tasks.any { it.section_id == null }) {
                KanbanColumn(
                    title = "未分组",
                    allSections = sections,
                    tasks = tasks.filter { it.section_id == null },
                    onAddCard = { addingColSectionId = null; newCardTitle = ""; showAddCardDialog = true },
                    onDeleteSection = null,
                    onToggleTask = { t ->
                        scope.launch {
                            repo.updateTask(t.id, mapOf("status" to if (t.status == "done") "todo" else "done"))
                        }
                    },
                    onMoveTask = { t, targetSecId ->
                        scope.launch { repo.updateTask(t.id, mapOf("section_id" to targetSecId), toast = "已移动卡片") }
                    },
                    onClickTask = { repo.selectTask(it.id) }
                )
            }
        }
    }

    if (showAddSectionDialog) {
        AlertDialog(
            onDismissRequest = { showAddSectionDialog = false },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = { Text("新建分组", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = newSectionName,
                    onValueChange = { newSectionName = it },
                    placeholder = { Text("输入分组名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val n = newSectionName.trim()
                        if (n.isNotEmpty()) {
                            scope.launch { repo.createSection(activeListId, n) }
                            newSectionName = ""
                            showAddSectionDialog = false
                        }
                    },
                    enabled = newSectionName.isNotBlank()
                ) { Text("添加", style = MaterialTheme.typography.labelLarge, color = tokens.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showAddSectionDialog = false }) {
                    Text("取消", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                }
            }
        )
    }

    if (showAddCardDialog) {
        AlertDialog(
            onDismissRequest = { showAddCardDialog = false },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = { Text("添加卡片", style = MaterialTheme.typography.headlineSmall) },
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
                                repo.createTask(title = t, listId = activeListId, sectionId = addingColSectionId)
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
}

@Composable
private fun KanbanColumn(
    title: String,
    allSections: List<SectionItem>,
    tasks: List<TaskItem>,
    onAddCard: () -> Unit,
    onDeleteSection: (() -> Unit)?,
    onToggleTask: (TaskItem) -> Unit,
    onMoveTask: (TaskItem, String?) -> Unit,
    onClickTask: (TaskItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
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
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = tasks.size.toString(),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = tokens.textSecondary
                )
                if (onDeleteSection != null) {
                    IconButton(onClick = onDeleteSection, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "删除分组",
                            modifier = Modifier.size(18.dp),
                            tint = tokens.textSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                items(tasks, key = { it.id }) { task ->
                    var showMoveMenu by remember { mutableStateOf(false) }
                    val due = DateHelper.shortDueLabel(task)
                    val done = task.status == "done"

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
                                if (allSections.isNotEmpty()) {
                                    Box {
                                        IconButton(
                                            onClick = { showMoveMenu = true },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreVert,
                                                contentDescription = "移动",
                                                tint = tokens.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        DropdownMenu(expanded = showMoveMenu, onDismissRequest = { showMoveMenu = false }) {
                                            allSections.forEach { target ->
                                                DropdownMenuItem(
                                                    text = { Text("移至：${target.name}") },
                                                    enabled = target.id != task.section_id,
                                                    onClick = { onMoveTask(task, target.id); showMoveMenu = false }
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("移至：未分组") },
                                                enabled = task.section_id != null,
                                                onClick = { onMoveTask(task, null); showMoveMenu = false }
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
