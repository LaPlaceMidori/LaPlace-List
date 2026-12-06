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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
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
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.ChecklistItem
import com.laplacelist.android.data.StickyNoteItem
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch

private val stickyPapers = listOf(
    "yellow" to "黄色",
    "green" to "绿色",
    "blue" to "蓝色",
    "purple" to "紫色",
    "pink" to "粉色"
)

@Composable
fun StickyNotesScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val notes = uiState.data?.stickyNotes.orEmpty()
    var editingNote by remember { mutableStateOf<StickyNoteItem?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        if (notes.isEmpty()) {
            LaPlaceEmptyState(
                icon = Icons.AutoMirrored.Outlined.StickyNote2,
                title = "暂无便签",
                actionLabel = "新建便签",
                onAction = { scope.launch { repo.createStickyNote() } }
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
                items(notes, key = { it.id }) { note ->
                    val paper = LPColors.stickyPaperColor(note.paper_color)
                    Surface(
                        onClick = { editingNote = note },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 144.dp),
                        shape = RoundedCornerShape(LaPlaceRadius.Card),
                        color = paper,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(LaPlaceSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = note.title.ifBlank { "无标题" },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFF14171F),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (note.content.isNotBlank()) {
                                Text(
                                    text = note.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF334155),
                                    maxLines = 6,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (note.checklist.isNotEmpty()) {
                                note.checklist.take(4).forEach { ck ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (ck.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                            contentDescription = null,
                                            tint = Color(0xFF475569),
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = ck.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF334155),
                                            textDecoration = if (ck.done) TextDecoration.LineThrough else TextDecoration.None,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { scope.launch { repo.createStickyNote() } },
            containerColor = tokens.accent,
            contentColor = tokens.onAccent,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(LaPlaceSpacing.lg)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "新建便签")
        }
    }

    editingNote?.let { note ->
        StickyNoteEditorSheet(
            note = note,
            repo = repo,
            onDismiss = { editingNote = null }
        )
    }
}

@Composable
private fun StickyNoteEditorSheet(
    note: StickyNoteItem,
    repo: AppRepository,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var title by remember(note.id) { mutableStateOf(note.title) }
    var content by remember(note.id) { mutableStateOf(note.content) }
    var paperColor by remember(note.id) { mutableStateOf(note.paper_color) }
    var checklist by remember(note.id) { mutableStateOf(note.checklist) }
    var newCheck by remember { mutableStateOf("") }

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
                    text = "编辑便签",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    onClick = { scope.launch { repo.deleteStickyNote(note.id); onDismiss() } }
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = tokens.danger)
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "纸张颜色",
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.textSecondary
                )
                stickyPapers.forEach { (id, _) ->
                    val c = LPColors.stickyPaperColor(id)
                    val selected = paperColor == id
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable { paperColor = id },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) tokens.accent else tokens.hairline,
                                    shape = CircleShape
                                )
                        )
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
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("内容") },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "检查项",
                style = MaterialTheme.typography.labelLarge,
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
                            checklist = checklist.mapIndexed { i, it -> if (i == idx) it.copy(done = checked) else it }
                        }
                    )
                    Text(
                        text = ck.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (ck.done) tokens.textSecondary else tokens.textPrimary,
                        modifier = Modifier.weight(1f),
                        textDecoration = if (ck.done) TextDecoration.LineThrough else TextDecoration.None
                    )
                    IconButton(onClick = { checklist = checklist.filterIndexed { i, _ -> i != idx } }) {
                        Icon(Icons.Rounded.Close, contentDescription = "删除", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = newCheck,
                    onValueChange = { newCheck = it },
                    placeholder = { Text("添加检查项") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                LaPlaceSecondaryButton(
                    label = "添加",
                    onClick = {
                        val t = newCheck.trim()
                        if (t.isNotEmpty()) {
                            checklist = checklist + ChecklistItem(
                                id = "sc_${System.currentTimeMillis()}",
                                title = t,
                                done = false
                            )
                            newCheck = ""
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
                    onClick = {
                        scope.launch {
                            repo.updateStickyNote(
                                note.id,
                                mapOf(
                                    "title" to title,
                                    "content" to content,
                                    "paper_color" to paperColor,
                                    "checklist" to checklist.map { mapOf("id" to it.id, "title" to it.title, "done" to it.done) }
                                )
                            )
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}
