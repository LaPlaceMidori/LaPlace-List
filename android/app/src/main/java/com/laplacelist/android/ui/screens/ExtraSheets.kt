package com.laplacelist.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceColorSwatchRow
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.BackupImportDraft
import com.laplacelist.android.data.FilterItem
import com.laplacelist.android.data.TagItem
import com.laplacelist.android.data.TaskListItem
import kotlinx.coroutines.launch

@Composable
fun ListEditorSheet(
    editing: TaskListItem?,
    repo: AppRepository,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var name by remember(editing?.id) { mutableStateOf(editing?.name ?: "") }
    var colorHex by remember(editing?.id) { mutableStateOf(editing?.color ?: "#2E9E83") }
    var viewMode by remember(editing?.id) { mutableStateOf(if (editing?.view_mode == "kanban") "kanban" else "list") }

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
                    text = if (editing == null) "新建清单" else "编辑清单",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                if (editing != null) {
                    IconButton(onClick = { scope.launch { repo.deleteList(editing.id); onDismiss() } }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除清单", tint = tokens.danger)
                    }
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("清单名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("主题颜色", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceColorSwatchRow(selectedHex = colorHex, onSelect = { colorHex = it })
            Text("默认视图", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceSegmentedBar(
                options = listOf("list" to "列表", "kanban" to "看板"),
                selected = viewMode,
                onSelect = { viewMode = it }
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LaPlaceSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                LaPlaceSecondaryButton(label = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                LaPlacePrimaryButton(
                    label = if (editing == null) "创建" else "保存",
                    enabled = name.isNotBlank(),
                    onClick = {
                        scope.launch {
                            repo.saveList(editing?.id, name, colorHex, viewMode = viewMode)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
fun TagEditorSheet(
    editing: TagItem?,
    repo: AppRepository,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var name by remember(editing?.id) { mutableStateOf(editing?.name ?: "") }
    var colorHex by remember(editing?.id) { mutableStateOf(editing?.color ?: "#2563EB") }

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
                    text = if (editing == null) "新建标签" else "编辑标签",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                if (editing != null) {
                    IconButton(onClick = { scope.launch { repo.deleteTag(editing.id); onDismiss() } }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除标签", tint = tokens.danger)
                    }
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("标签名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            LaPlaceColorSwatchRow(selectedHex = colorHex, onSelect = { colorHex = it })
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LaPlaceSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                LaPlaceSecondaryButton(label = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                LaPlacePrimaryButton(
                    label = if (editing == null) "创建" else "保存",
                    enabled = name.isNotBlank(),
                    onClick = {
                        scope.launch { repo.saveTag(editing?.id, name, colorHex); onDismiss() }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
fun FilterEditorSheet(
    editing: FilterItem?,
    repo: AppRepository,
    uiState: AppUiState,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var name by remember(editing?.id) { mutableStateOf(editing?.name ?: "") }
    var colorHex by remember(editing?.id) { mutableStateOf(editing?.color ?: "#8B5CF6") }
    var logic by remember(editing?.id) { mutableStateOf(editing?.rules?.logic ?: "AND") }
    var prioMin by remember(editing?.id) {
        mutableStateOf(editing?.rules?.conditions?.firstOrNull { it.field == "priority" }?.intValue ?: 3)
    }
    var tagFilter by remember(editing?.id) {
        mutableStateOf(editing?.rules?.conditions?.firstOrNull { it.field == "tag" }?.stringValue ?: "")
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
                    text = if (editing == null) "新建过滤器" else "编辑过滤器",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                if (editing != null) {
                    IconButton(onClick = { scope.launch { repo.deleteFilter(editing.id); onDismiss() } }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除过滤器", tint = tokens.danger)
                    }
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("过滤器名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            LaPlaceColorSwatchRow(selectedHex = colorHex, onSelect = { colorHex = it })
            LaPlaceSegmentedBar(
                options = listOf("AND" to "满足全部", "OR" to "满足任一"),
                selected = logic,
                onSelect = { logic = it }
            )

            Text("最低优先级", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)
            LaPlaceSegmentedBar(
                options = listOf(0 to "不限", 1 to "低+", 3 to "中+", 5 to "高"),
                selected = prioMin,
                onSelect = { prioMin = it }
            )

            OutlinedTextField(
                value = tagFilter,
                onValueChange = { tagFilter = it },
                label = { Text("包含标签") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LaPlaceSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                LaPlaceSecondaryButton(label = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                LaPlacePrimaryButton(
                    label = "保存",
                    enabled = name.isNotBlank(),
                    onClick = {
                        val conds = mutableListOf<Map<String, Any>>()
                        if (prioMin > 0) conds.add(mapOf("field" to "priority", "op" to "gte", "value" to prioMin))
                        if (tagFilter.isNotBlank()) conds.add(mapOf("field" to "tag", "op" to "eq", "value" to tagFilter.trim().trimStart('#')))
                        val rules = mapOf("logic" to logic, "conditions" to conds)
                        scope.launch { repo.saveFilter(editing?.id, name, colorHex, rules); onDismiss() }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
fun DailyBriefingSheet(
    repo: AppRepository,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var rangeDays by remember { mutableStateOf(1) }
    var markdown by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    fun load(days: Int) {
        val api = repo.api ?: return
        loading = true
        scope.launch {
            markdown = runCatching { api.generateSummary(days) }.getOrElse { "加载简报失败：${it.message}" }
            loading = false
        }
    }

    LaunchedEffect(rangeDays) { load(rangeDays) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "每日简报"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            LaPlaceSegmentedBar(
                options = listOf(1 to "今日", 7 to "近 7 天", 30 to "近 30 天"),
                selected = rangeDays,
                onSelect = { rangeDays = it }
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = tokens.accent
                    )
                } else {
                    Text(
                        text = markdown.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textPrimary
                    )
                }
            }
            LaPlacePrimaryButton(
                label = "关闭",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(LaPlaceSpacing.xs))
        }
    }
}

@Composable
fun BackupImportConfirmSheet(
    draft: BackupImportDraft,
    repo: AppRepository,
    uiState: AppUiState,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var importMode by remember { mutableStateOf("merge") } // "merge" | "replace"

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "导入备份"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            Text(
                text = "目标节点：${uiState.activeProfile?.label ?: "当前节点"}",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary
            )

            LaPlaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = tokens.surfaceInset,
                contentPadding = PaddingValues(LaPlaceSpacing.md)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)) {
                    Text(
                        text = "${draft.fileName} (v${draft.version})",
                        style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary
                    )
                    Text(
                        text = "导出时间：${draft.exportedAt}",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = tokens.textSecondary
                    )
                    LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))
                    Text(
                        text = "待办：${draft.tasksCount} · 清单/分组：${draft.listsCount}/${draft.sectionsCount}\n" +
                            "日历/日程：${draft.calendarsCount}/${draft.calendarEventsCount} · 订阅：${draft.subscriptionsCount}\n" +
                            "标签/过滤器：${draft.tagsCount}/${draft.filtersCount} · 倒数日/便签：${draft.countdownsCount}/${draft.stickyNotesCount}",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = tokens.textPrimary
                    )
                }
            }

            Text("导入方式", style = MaterialTheme.typography.labelLarge, color = tokens.textSecondary)

            ModeCard(
                selected = importMode == "merge",
                title = "合并导入",
                desc = "保留现有并合并",
                danger = false
            ) { importMode = "merge" }

            ModeCard(
                selected = importMode == "replace",
                title = "覆盖导入",
                desc = "清空现有数据并替换",
                danger = true
            ) { importMode = "replace" }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LaPlaceSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                LaPlaceSecondaryButton(label = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                LaPlacePrimaryButton(
                    label = if (uiState.isBackupBusy) "导入中…" else if (importMode == "replace") "确认覆盖" else "确认导入",
                    enabled = !uiState.isBackupBusy,
                    loading = uiState.isBackupBusy,
                    destructive = importMode == "replace",
                    onClick = {
                        scope.launch {
                            val ok = repo.executeBackupImport(draft, importMode)
                            if (ok) onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
private fun ModeCard(
    selected: Boolean,
    title: String,
    desc: String,
    danger: Boolean,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val tint = if (danger) tokens.danger else tokens.accent
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LaPlaceRadius.Control))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(LaPlaceRadius.Control),
        color = if (selected) tint.copy(alpha = if (tokens.isDark) 0.18f else 0.10f) else tokens.surfaceInset,
        border = if (selected) BorderStroke(1.25.dp, tint) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(LaPlaceSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) tint else tokens.textSecondary,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (selected && danger) tint else tokens.textPrimary
                )
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary
                )
            }
        }
    }
}
