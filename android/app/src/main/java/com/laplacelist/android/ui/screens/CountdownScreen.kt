package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceDatePickerDialog
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceListRow
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceSwitchRow
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.CountdownItem
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
fun CountdownScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val countdowns = uiState.data?.countdowns.orEmpty()
    val unitMap = remember { mutableStateMapOf<String, String>() }
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CountdownItem?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        if (countdowns.isEmpty()) {
            LaPlaceEmptyState(
                icon = Icons.Outlined.HourglassEmpty,
                title = "暂无倒数日",
                actionLabel = "新建倒数日",
                onAction = { showAdd = true }
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(168.dp),
                contentPadding = PaddingValues(
                    start = LaPlaceSpacing.lg,
                    end = LaPlaceSpacing.lg,
                    top = LaPlaceSpacing.sm,
                    bottom = 84.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                modifier = Modifier.fillMaxSize()
            ) {
                items(countdowns, key = { it.id }) { cd ->
                    val days = DateHelper.countdownDays(cd.target_date, cd.mode, cd.include_start_day == 1)
                    val unit = unitMap[cd.id] ?: "day"
                    val numText = when (unit) {
                        "week" -> String.format("%.1f", days / 7.0)
                        "month" -> String.format("%.1f", days / 30.0)
                        else -> "$days"
                    }
                    val unitText = when (unit) {
                        "week" -> "周"
                        "month" -> "个月"
                        else -> "天"
                    }
                    val isUp = cd.mode == "countup"
                    val tint = LPColors.countdownColor(cd.cover_gradient)
                    val cardBg = lerp(tokens.surfaceCard, tint, if (tokens.isDark) 0.16f else 0.08f)

                    LaPlaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = cardBg,
                        onClick = {
                            unitMap[cd.id] = when (unit) {
                                "day" -> "week"
                                "week" -> "month"
                                else -> "day"
                            }
                        },
                        contentPadding = PaddingValues(LaPlaceSpacing.md)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = cd.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { editing = cd },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "编辑",
                                        modifier = Modifier.size(16.dp),
                                        tint = tokens.textSecondary
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (isUp) {
                                    Text(
                                        text = "已经",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                        modifier = Modifier.padding(bottom = 5.dp)
                                    )
                                }
                                Text(
                                    text = numText,
                                    style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = tint
                                )
                                Text(
                                    text = if (isUp) unitText else "${unitText}后",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    modifier = Modifier.padding(bottom = 5.dp)
                                )
                            }
                            Text(
                                text = cd.target_date,
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = tokens.textSecondary
                            )
                            if (cd.note.isNotBlank()) {
                                Text(
                                    text = cd.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showAdd = true },
            containerColor = tokens.accent,
            contentColor = tokens.onAccent,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(LaPlaceSpacing.lg)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "新建倒数日")
        }
    }

    if (showAdd || editing != null) {
        CountdownEditorSheet(
            editing = editing,
            repo = repo,
            onDismiss = { showAdd = false; editing = null }
        )
    }
}

@Composable
private fun CountdownEditorSheet(
    editing: CountdownItem?,
    repo: AppRepository,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var title by remember(editing?.id) { mutableStateOf(editing?.title ?: "") }
    var targetDate by remember(editing?.id) { mutableStateOf(DateHelper.parseYmd(editing?.target_date) ?: LocalDate.now().plusDays(7)) }
    var mode by remember(editing?.id) { mutableStateOf(editing?.mode ?: "countdown") }
    var includeStart by remember(editing?.id) { mutableStateOf((editing?.include_start_day ?: 0) == 1) }
    var gradient by remember(editing?.id) { mutableStateOf(editing?.cover_gradient ?: "emerald") }
    var note by remember(editing?.id) { mutableStateOf(editing?.note ?: "") }
    var showDatePicker by remember { mutableStateOf(false) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss
    ) {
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
                    text = if (editing == null) "新建倒数日" else "编辑倒数日",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                if (editing != null) {
                    IconButton(
                        onClick = { scope.launch { repo.deleteCountdown(editing.id); onDismiss() } }
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = tokens.danger)
                    }
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            LaPlaceListRow(
                title = "目标日期",
                trailing = {
                    Text(
                        text = DateHelper.formatYmd(targetDate),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = tokens.accent
                    )
                },
                onClick = { showDatePicker = true }
            )

            LaPlaceSegmentedBar(
                options = listOf("countdown" to "倒数", "countup" to "正数"),
                selected = mode,
                onSelect = { mode = it }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LaPlaceSpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "主题配色",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)) {
                    listOf("emerald", "amber", "blue", "pink", "indigo").forEach { g ->
                        val c = LPColors.countdownColor(g)
                        val selected = gradient == g
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable { gradient = g },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(c)
                                    .then(
                                        if (selected) Modifier.border(2.5.dp, tokens.textPrimary, CircleShape)
                                        else Modifier
                                    )
                            )
                        }
                    }
                }
            }

            LaPlaceSwitchRow(
                title = "包含起始日",
                checked = includeStart,
                onCheckedChange = { includeStart = it }
            )

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("备注") },
                singleLine = true,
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
                    onClick = {
                        scope.launch {
                            repo.saveCountdown(
                                editing?.id,
                                title,
                                DateHelper.formatYmd(targetDate),
                                mode,
                                includeStart,
                                gradient,
                                note
                            )
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }

    if (showDatePicker) {
        LaPlaceDatePickerDialog(
            initialDate = targetDate,
            onDismiss = { showDatePicker = false },
            onConfirm = { targetDate = it; showDatePicker = false }
        )
    }
}
