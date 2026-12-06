package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.chrome.LAPLACE_TABLET_BREAKPOINT
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceChip
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.TaskItem
import com.laplacelist.android.data.TaskQuadrant
import com.laplacelist.android.ui.components.PriorityCheckbox
import kotlinx.coroutines.launch

@Composable
fun MatrixScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val views = uiState.data?.matrixViews.orEmpty()
    var selectedViewId by remember { mutableStateOf("mtx_default") }
    val current = views.firstOrNull { it.id == selectedViewId } ?: views.firstOrNull()

    var showNewDialog by remember { mutableStateOf(false) }
    var newViewName by remember { mutableStateOf("") }

    val today = remember { DateHelper.todayKey() }
    val todoTasks = remember(uiState.data?.tasks, current) {
        val raw = uiState.data?.tasks.orEmpty().filter { it.kind == "task" && it.status == "todo" }
        val allowedLists = current?.quadrants?.listIds
        if (!allowedLists.isNullOrEmpty()) {
            raw.filter { it.list_id != null && allowedLists.contains(it.list_id) }
        } else {
            raw
        }
    }

    val q1 = todoTasks.filter { it.effectiveQuadrant(today) == TaskQuadrant.Q1 }
    val q2 = todoTasks.filter { it.effectiveQuadrant(today) == TaskQuadrant.Q2 }
    val q3 = todoTasks.filter { it.effectiveQuadrant(today) == TaskQuadrant.Q3 }
    val q4 = todoTasks.filter { it.effectiveQuadrant(today) == TaskQuadrant.Q4 }
    val quads = current?.quadrants

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        val isTablet = maxWidth >= LAPLACE_TABLET_BREAKPOINT

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
            ) {
                if (views.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                        modifier = Modifier.weight(1f)
                    ) {
                        views.take(3).forEach { v ->
                            LaPlaceFilterChip(
                                label = v.name,
                                selected = v.id == current?.id,
                                onClick = { selectedViewId = v.id }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "${todoTasks.size} 项待办",
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = tokens.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (current != null && current.is_default == 0) {
                    IconButton(
                        onClick = {
                            val id = current.id
                            selectedViewId = "mtx_default"
                            scope.launch { repo.deleteMatrixView(id) }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "删除视图",
                            tint = tokens.danger
                        )
                    }
                }

                LaPlaceChip(
                    label = "新建视图",
                    icon = Icons.Rounded.Add,
                    containerColor = tokens.accentContainer,
                    contentColor = tokens.onAccentContainer,
                    onClick = { showNewDialog = true }
                )
            }

            if (isTablet) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                ) {
                    QuadrantCard(
                        title = quads?.q1 ?: "重要且紧急",
                        color = tokens.danger,
                        quadrant = TaskQuadrant.Q1,
                        setToday = true,
                        items = q1,
                        repo = repo,
                        modifier = Modifier.weight(1f)
                    )
                    QuadrantCard(
                        title = quads?.q2 ?: "重要不紧急",
                        color = tokens.warning,
                        quadrant = TaskQuadrant.Q2,
                        setToday = false,
                        items = q2,
                        repo = repo,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                ) {
                    QuadrantCard(
                        title = quads?.q3 ?: "紧急不重要",
                        color = tokens.info,
                        quadrant = TaskQuadrant.Q3,
                        setToday = false,
                        items = q3,
                        repo = repo,
                        modifier = Modifier.weight(1f)
                    )
                    QuadrantCard(
                        title = quads?.q4 ?: "不重要不紧急",
                        color = tokens.success,
                        quadrant = TaskQuadrant.Q4,
                        setToday = false,
                        items = q4,
                        repo = repo,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                QuadrantCard(quads?.q1 ?: "重要且紧急", tokens.danger, TaskQuadrant.Q1, true, q1, repo)
                QuadrantCard(quads?.q2 ?: "重要不紧急", tokens.warning, TaskQuadrant.Q2, false, q2, repo)
                QuadrantCard(quads?.q3 ?: "紧急不重要", tokens.info, TaskQuadrant.Q3, false, q3, repo)
                QuadrantCard(quads?.q4 ?: "不重要不紧急", tokens.success, TaskQuadrant.Q4, false, q4, repo)
            }

            Spacer(modifier = Modifier.height(LaPlaceSpacing.xxl))
        }
    }

    if (showNewDialog) {
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            shape = RoundedCornerShape(LaPlaceRadius.Sheet),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            title = { Text("新建四象限视图", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = newViewName,
                    onValueChange = { newViewName = it },
                    placeholder = { Text("视图名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = newViewName.trim()
                        if (clean.isNotEmpty()) {
                            scope.launch { repo.createMatrixView(clean) }
                            newViewName = ""
                            showNewDialog = false
                        }
                    },
                    enabled = newViewName.isNotBlank()
                ) { Text("创建", style = MaterialTheme.typography.labelLarge, color = tokens.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) {
                    Text("取消", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun QuadrantCard(
    title: String,
    color: Color,
    quadrant: TaskQuadrant,
    setToday: Boolean,
    items: List<TaskItem>,
    repo: AppRepository,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    LaPlaceCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(LaPlaceSpacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.textPrimary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = items.size.toString(),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = tokens.textSecondary
            )
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = {
                    val due = if (setToday) DateHelper.todayKey() else null
                    scope.launch {
                        repo.createTask(
                            title = "新任务",
                            dueDate = due,
                            priority = quadrant.priority,
                            quadrant = quadrant.rawValue,
                            selectAfter = true
                        )
                    }
                },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "新建任务",
                    tint = color,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.sm))

        if (items.isEmpty()) {
            Text(
                text = "暂无任务",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textTertiary,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        } else {
            items.forEach { t ->
                val due = DateHelper.shortDueLabel(t)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                        .clickable { repo.selectTask(t.id) }
                        .padding(vertical = 8.dp, horizontal = LaPlaceSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PriorityCheckbox(t.priority, t.status, size = 18.dp) {
                        scope.launch { repo.updateTask(t.id, mapOf("status" to "done")) }
                    }
                    Spacer(modifier = Modifier.width(LaPlaceSpacing.md))
                    Text(
                        text = t.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (due.text.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                        Text(
                            text = due.text,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = if (due.isOverdue) tokens.danger else tokens.textSecondary
                        )
                    }
                }
            }
        }
    }
}
