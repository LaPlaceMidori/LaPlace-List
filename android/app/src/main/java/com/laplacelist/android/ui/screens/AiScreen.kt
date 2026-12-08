package com.laplacelist.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.chrome.LaPlaceTopBar
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceChip
import com.laplace.ui.components.LaPlaceConfirmDialog
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceFilterChip
import com.laplace.ui.components.LaPlaceListRow
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceRadioDialog
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceSwitchRow
import com.laplace.ui.patterns.LaPlaceAIAssistantCard
import com.laplace.ui.patterns.LaPlaceAIComposerDock
import com.laplace.ui.patterns.LaPlaceAIEmptyGreeting
import com.laplace.ui.patterns.LaPlaceAIReasoningDisclosure
import com.laplace.ui.patterns.LaPlaceAISuggestion
import com.laplace.ui.patterns.LaPlaceAIUserBubble
import com.laplace.ui.patterns.LaPlaceMarkdownContent
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplacelist.android.data.AiMissingAttributesPrompt
import com.laplacelist.android.data.AiMissingCalendarAttributesPrompt
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.CalendarBookItem
import com.laplacelist.android.data.CalendarBookType
import com.laplacelist.android.data.LocalAiConfig
import com.laplacelist.android.data.LocalAiService
import com.laplacelist.android.data.ReasoningEffort
import com.laplacelist.android.data.TaskListItem
import com.laplacelist.android.data.TaskQuadrant
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val clipboardManager = LocalClipboardManager.current
    val aiCfg = uiState.aiConfig
    val isReady = aiCfg.isReady
    val messages = uiState.aiChatMessages
    val busy = uiState.aiChatBusy
    val input = uiState.aiDraftInput
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (messages.size + (if (busy) 1 else 0) - 1).coerceAtLeast(0)
    )
    val imeVisible = WindowInsets.isImeVisible
    val showTopHairline by remember { derivedStateOf { listState.canScrollBackward } }
    val showBottomHairline by remember { derivedStateOf { listState.canScrollForward } }

    var showConfigSheet by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    val quickSuggestions = remember {
        listOf(
            LaPlaceAISuggestion(
                id = "today",
                label = "今日日程",
                icon = Icons.Rounded.Today,
                prompt = "查看今天剩余的日程和待办"
            ),
            LaPlaceAISuggestion(
                id = "reminder",
                label = "提醒设置",
                icon = Icons.Rounded.NotificationsActive,
                prompt = "把默认日程提醒改为提前 15 分钟 + 准点"
            ),
            LaPlaceAISuggestion(
                id = "holidays",
                label = "导入节假日",
                icon = Icons.Rounded.Public,
                prompt = "导入中国和日本的传统节日与休息日"
            ),
            LaPlaceAISuggestion(
                id = "plan",
                label = "明早安排",
                icon = Icons.Rounded.Schedule,
                prompt = "帮我规划明天上午 9:00-11:00 的学习日程"
            )
        )
    }

    LaunchedEffect(messages.size, busy, imeVisible) {
        if (messages.isNotEmpty()) {
            val targetIndex = messages.size + (if (busy) 1 else 0) - 1
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }

    fun send(promptText: String = input) {
        val clean = promptText.trim()
        if (clean.isEmpty() || busy) return
        if (promptText == input) {
            repo.setAiDraftInput("")
        }
        repo.dispatchAiMessage(displayText = clean, wireText = clean)
    }

    fun submitMissingAttributes(msgId: String, summary: String, followUpPrompt: String) {
        if (busy) return
        repo.markAiMissingAttributesSubmitted(msgId, summary)
        repo.dispatchAiMessage(displayText = summary, wireText = followUpPrompt)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        // Single minimalist top bar
        LaPlaceTopBar(
            title = "AI",
            statusDotColor = if (uiState.syncState == "online") null else tokens.warning,
            actions = {
                if (isReady) {
                    IconButton(onClick = { showConfigSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "模型设置",
                            tint = tokens.textPrimary
                        )
                    }
                }
                if (messages.isNotEmpty()) {
                    IconButton(onClick = { showClearConfirmDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "清空对话",
                            tint = tokens.textPrimary
                        )
                    }
                }
            }
        )

        if (!isReady) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(LaPlaceSpacing.lg)
            ) {
                AiModelConfigPanel(repo = repo, uiState = uiState, onSaved = {})
            }
        } else {
            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    LaPlaceAIEmptyGreeting(
                        greeting = "有什么可以帮你？",
                        subtitle = null,
                        suggestions = quickSuggestions,
                        onSelectSuggestion = { suggestion -> send(suggestion.prompt) }
                    )
                }
            } else {
                if (showTopHairline) {
                    LaPlaceDivider(
                        color = tokens.hairline.copy(alpha = if (tokens.isEInk) 1f else 0.65f)
                    )
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = LaPlaceSpacing.lg,
                        end = LaPlaceSpacing.lg,
                        top = LaPlaceSpacing.md,
                        bottom = LaPlaceSpacing.xl
                    ),
                    verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                ) {
                    items(messages, key = { it.id }) { msg ->
                        if (msg.role == "user") {
                            LaPlaceAIUserBubble(
                                text = msg.text,
                                onLongClick = {
                                    clipboardManager.setText(AnnotatedString(msg.text))
                                    repo.showToast("已复制")
                                }
                            )
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                            ) {
                                if (!msg.reasoning.isNullOrBlank()) {
                                    LaPlaceAIReasoningDisclosure(reasoningText = msg.reasoning)
                                }

                                if (msg.executedActions.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs),
                                        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
                                    ) {
                                        msg.executedActions.forEach { act ->
                                            LaPlaceChip(
                                                label = act,
                                                icon = Icons.Rounded.Bolt,
                                                containerColor = tokens.accentContainer,
                                                contentColor = tokens.onAccentContainer
                                            )
                                        }
                                    }
                                }

                                if (msg.text.isNotBlank()) {
                                    LaPlaceAIAssistantCard(isError = msg.isError) {
                                        if (msg.isError) {
                                            SelectionContainer {
                                                Text(
                                                    text = msg.text,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = tokens.danger
                                                )
                                            }
                                        } else {
                                            LaPlaceMarkdownContent(
                                                markdown = msg.text,
                                                textColor = tokens.textPrimary,
                                                selectable = true,
                                                onCopyCode = { code ->
                                                    clipboardManager.setText(AnnotatedString(code))
                                                    repo.showToast("已复制代码")
                                                }
                                            )
                                        }
                                    }

                                    if (!msg.isError) {
                                        Row(
                                            modifier = Modifier.offset(x = (-8).dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    clipboardManager.setText(AnnotatedString(msg.text))
                                                    repo.showToast("已复制")
                                                },
                                                modifier = Modifier.size(36.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ContentCopy,
                                                    contentDescription = "复制回复",
                                                    tint = tokens.textSecondary,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                if (msg.missingAttributes != null) {
                                    MissingAttributesFormCard(
                                        prompt = msg.missingAttributes,
                                        lists = uiState.data?.lists.orEmpty().filter { it.kind == "task" },
                                        submittedSummary = msg.submittedAttributesSummary,
                                        busy = busy
                                    ) { summaryText, followUpPrompt ->
                                        submitMissingAttributes(msg.id, summaryText, followUpPrompt)
                                    }
                                }

                                if (msg.missingCalendarAttributes != null) {
                                    MissingCalendarAttributesFormCard(
                                        prompt = msg.missingCalendarAttributes,
                                        calendars = uiState.data?.calendars.orEmpty(),
                                        submittedSummary = msg.submittedAttributesSummary,
                                        busy = busy
                                    ) { summaryText, followUpPrompt ->
                                        submitMissingAttributes(msg.id, summaryText, followUpPrompt)
                                    }
                                }
                            }
                        }
                    }

                    if (busy) {
                        item(key = "ai_busy_indicator") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                                modifier = Modifier.padding(vertical = LaPlaceSpacing.xs)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.accent
                                )
                                Text(
                                    text = "思考中…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary
                                )
                            }
                        }
                    }
                }
                if (showBottomHairline) {
                    LaPlaceDivider(
                        color = tokens.hairline.copy(alpha = if (tokens.isEInk) 1f else 0.65f)
                    )
                }
            }

            LaPlaceAIComposerDock(
                value = input,
                onValueChange = { repo.setAiDraftInput(it) },
                onSend = { send() },
                placeholder = "问点什么",
                isStreaming = busy,
                enabled = !busy,
                topSlot = null
            )
        }
    }

    if (showClearConfirmDialog) {
        LaPlaceConfirmDialog(
            title = "清空对话历史？",
            message = "将删除保存在本机的全部 AI 对话记录与上下文，并开启新对话。",
            confirmLabel = "清空",
            cancelLabel = "取消",
            destructive = true,
            onConfirm = {
                showClearConfirmDialog = false
                repo.clearAiChatHistory()
                repo.showToast("已清空对话历史")
            },
            onDismiss = { showClearConfirmDialog = false }
        )
    }

    if (showConfigSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showConfigSheet = false },
            title = "AI 模型"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs)
            ) {
                AiModelConfigPanel(
                    repo = repo,
                    uiState = uiState,
                    onSaved = { showConfigSheet = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MissingAttributesFormCard(
    prompt: AiMissingAttributesPrompt,
    lists: List<TaskListItem>,
    submittedSummary: String?,
    busy: Boolean,
    onSubmit: (summaryText: String, followUpPrompt: String) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var selectedListId by remember { mutableStateOf<String?>(null) }
    var newGroupName by remember { mutableStateOf("") }
    var selectedQuadrant by remember { mutableStateOf<TaskQuadrant?>(null) }

    val trimmedNewGroup = newGroupName.trim()
    val selectedExisting = lists.firstOrNull { it.id == selectedListId }
    val hasGroup = selectedExisting != null || trimmedNewGroup.isNotEmpty()
    val canConfirm = submittedSummary == null && !busy &&
        (!prompt.missingGroup || hasGroup) &&
        (!prompt.missingQuadrant || selectedQuadrant != null)

    LaPlaceAIAssistantCard(
        title = if (submittedSummary != null) "已补充属性" else "补充任务属性",
        icon = if (submittedSummary != null) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
            if (!prompt.pendingTaskSummary.isNullOrBlank()) {
                Text(
                    text = prompt.pendingTaskSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary
                )
            }

            if (submittedSummary != null) {
                Text(
                    text = submittedSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
            } else {
                if (prompt.missingGroup) {
                    Text(
                        text = "分组",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                    if (lists.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                        ) {
                            lists.forEach { list ->
                                val active = selectedListId == list.id && trimmedNewGroup.isEmpty()
                                LaPlaceFilterChip(
                                    label = list.name,
                                    selected = active,
                                    dotColor = LPColors.parseHex(list.color, tokens.accent),
                                    onClick = {
                                        selectedListId = list.id
                                        newGroupName = ""
                                    }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newGroupName,
                        onValueChange = { v ->
                            newGroupName = v
                            if (v.trim().isNotEmpty()) selectedListId = null
                        },
                        placeholder = { Text("新分组名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (prompt.missingQuadrant) {
                    Text(
                        text = "紧急程度",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)) {
                        TaskQuadrant.entries.chunked(2).forEach { pair ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                pair.forEach { q ->
                                    val active = selectedQuadrant == q
                                    val qColor = LPColors.parseHex(q.colorHex)
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(LaPlaceRadius.Control))
                                            .clickable { selectedQuadrant = q },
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
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    LaPlacePrimaryButton(
                        label = "确认",
                        enabled = canConfirm,
                        onClick = {
                            val displayParts = mutableListOf<String>()
                            val wireParts = mutableListOf<String>()
                            if (prompt.missingGroup) {
                                if (selectedExisting != null) {
                                    displayParts.add("分组：${selectedExisting.name}")
                                    wireParts.add("任务分组为现有分组「${selectedExisting.name}」（list_id=${selectedExisting.id}）")
                                } else if (trimmedNewGroup.isNotEmpty()) {
                                    displayParts.add("新建分组：$trimmedNewGroup")
                                    wireParts.add("新建任务分组「$trimmedNewGroup」并将任务加入该分组")
                                }
                            }
                            if (prompt.missingQuadrant && selectedQuadrant != null) {
                                val q = selectedQuadrant!!
                                displayParts.add("四象限：${q.label}")
                                wireParts.add("紧急程度（四象限）为「${q.label}」（quadrant=${q.rawValue}, priority=${q.priority}）")
                            }
                            val summaryText = "已补充属性 · ${displayParts.joinToString(" / ")}"
                            val followUp = "我已补充任务属性：${wireParts.joinToString("；")}。请结合之前完整上下文中的原任务信息继续完成任务创建。"
                            onSubmit(summaryText, followUp)
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MissingCalendarAttributesFormCard(
    prompt: AiMissingCalendarAttributesPrompt,
    calendars: List<CalendarBookItem>,
    submittedSummary: String?,
    busy: Boolean,
    onSubmit: (summaryText: String, followUpPrompt: String) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val writableCalendars = remember(calendars) {
        calendars.filter { it.is_subscribed == 0 }.ifEmpty { calendars }
    }
    var selectedCalendarId by remember { mutableStateOf<String?>(null) }
    var newCalendarName by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(CalendarBookType.NORMAL) }

    val trimmedNewCalendar = newCalendarName.trim()
    val selectedExisting = writableCalendars.firstOrNull { it.id == selectedCalendarId }
    val showTypePicker = prompt.target == "calendar" ||
        trimmedNewCalendar.isNotEmpty() ||
        (prompt.missingCalendarType && selectedExisting == null)
    val hasCalendar = selectedExisting != null || trimmedNewCalendar.isNotEmpty()
    val canConfirm = submittedSummary == null && !busy &&
        (!prompt.missingCalendar || hasCalendar)

    LaPlaceAIAssistantCard(
        title = if (submittedSummary != null) "已补充日历属性" else "补充日历属性",
        icon = if (submittedSummary != null) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
            if (!prompt.pendingSummary.isNullOrBlank()) {
                Text(
                    text = prompt.pendingSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary
                )
            }

            if (submittedSummary != null) {
                Text(
                    text = submittedSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
            } else {
                if (prompt.missingCalendar) {
                    Text(
                        text = "所属日历",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                    if (writableCalendars.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                        ) {
                            writableCalendars.forEach { cal ->
                                val active = selectedCalendarId == cal.id && trimmedNewCalendar.isEmpty()
                                val chipLabel = if (cal.isPinnedSpecial) {
                                    "${cal.name} · ${cal.effectiveCalendarType.label}"
                                } else {
                                    cal.name
                                }
                                LaPlaceFilterChip(
                                    label = chipLabel,
                                    selected = active,
                                    dotColor = LPColors.parseHex(cal.color, tokens.accent),
                                    onClick = {
                                        selectedCalendarId = cal.id
                                        newCalendarName = ""
                                        selectedType = cal.effectiveCalendarType
                                    }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newCalendarName,
                        onValueChange = { v ->
                            newCalendarName = v
                            if (v.trim().isNotEmpty()) selectedCalendarId = null
                        },
                        placeholder = { Text("新建日历名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (showTypePicker) {
                    Text(
                        text = "日历属性",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                    LaPlaceSegmentedBar(
                        options = listOf(
                            CalendarBookType.NORMAL to CalendarBookType.NORMAL.label,
                            CalendarBookType.HOLIDAY to CalendarBookType.HOLIDAY.label,
                            CalendarBookType.SPECIAL to CalendarBookType.SPECIAL.label
                        ),
                        selected = selectedType,
                        onSelect = { selectedType = it }
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    LaPlacePrimaryButton(
                        label = "确认",
                        enabled = canConfirm,
                        onClick = {
                            val displayParts = mutableListOf<String>()
                            val wireParts = mutableListOf<String>()
                            if (prompt.missingCalendar) {
                                if (selectedExisting != null) {
                                    displayParts.add("日历：${selectedExisting.name}")
                                    wireParts.add(
                                        "所属日历为现有日历「${selectedExisting.name}」（calendar_id=${selectedExisting.id}, calendar_type=${selectedExisting.effectiveCalendarType.rawValue}）"
                                    )
                                } else if (trimmedNewCalendar.isNotEmpty()) {
                                    displayParts.add("新建日历：$trimmedNewCalendar（${selectedType.label}）")
                                    wireParts.add(
                                        "先新建日历「$trimmedNewCalendar」（calendar_type=${selectedType.rawValue}），再将日程加入该日历"
                                    )
                                }
                            } else if (showTypePicker) {
                                displayParts.add("属性：${selectedType.label}")
                                wireParts.add(
                                    "日历属性为「${selectedType.label}」（calendar_type=${selectedType.rawValue}）"
                                )
                            }
                            val summaryText = "已补充日历属性 · ${displayParts.joinToString(" / ")}"
                            val followUp = "我已补充日历属性：${wireParts.joinToString("；")}。请结合之前完整上下文继续调用 manage_calendar 完成创建。"
                            onSubmit(summaryText, followUp)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun AiModelConfigPanel(
    repo: AppRepository,
    uiState: AppUiState,
    onSaved: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val cfg = uiState.aiConfig
    var baseUrl by remember(cfg) { mutableStateOf(cfg.baseUrl.ifEmpty { "https://api.openai.com/v1" }) }
    var apiKey by remember(cfg) { mutableStateOf(cfg.apiKey) }
    var model by remember(cfg) { mutableStateOf(cfg.model) }
    var effort by remember(cfg) { mutableStateOf(cfg.effortEnum) }
    var aiAutoCategorize by remember(cfg) { mutableStateOf(cfg.aiAutoCategorizeTasks) }
    var models by remember(cfg) { mutableStateOf(cfg.cachedModels) }
    var statusText by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showModelDialog by remember { mutableStateOf(false) }
    var showEffortDialog by remember { mutableStateOf(false) }

    LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("API 地址") },
                placeholder = { Text("https://api.openai.com/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                LaPlaceSecondaryButton(
                    label = "刷新",
                    icon = Icons.Rounded.Refresh,
                    enabled = !busy,
                    onClick = {
                        busy = true
                        statusText = null
                        scope.launch {
                            try {
                                val (resolvedBase, fetched) = LocalAiService.fetchModels(baseUrl, apiKey)
                                baseUrl = resolvedBase
                                models = fetched
                                if (model.isBlank() && fetched.isNotEmpty()) model = fetched.first()
                                statusText = "已获取 ${fetched.size} 个模型" to true
                            } catch (e: Exception) {
                                statusText = (e.message ?: "拉取失败") to false
                            } finally {
                                busy = false
                            }
                        }
                    }
                )
            }

            if (models.isNotEmpty()) {
                LaPlaceListRow(
                    title = "选择模型",
                    subtitle = "${models.size} 个",
                    trailing = {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
                    },
                    onClick = { showModelDialog = true }
                )
            }

            LaPlaceListRow(
                title = "思考深度",
                subtitle = effort.label,
                trailing = {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = tokens.textTertiary)
                },
                onClick = { showEffortDialog = true }
            )

            LaPlaceSwitchRow(
                title = "AI 自动补全属性",
                checked = aiAutoCategorize,
                onCheckedChange = { aiAutoCategorize = it }
            )

            statusText?.let { (txt, ok) ->
                Text(
                    text = txt,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) tokens.success else tokens.danger
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                modifier = Modifier.fillMaxWidth()
            ) {
                LaPlaceSecondaryButton(
                    label = "测试连接",
                    enabled = !busy,
                    onClick = {
                        busy = true
                        statusText = null
                        scope.launch {
                            try {
                                val (ms, sample) = LocalAiService.testConnection(baseUrl, apiKey, model, effort)
                                statusText = "连接正常 (${ms}ms)：$sample" to true
                            } catch (e: Exception) {
                                statusText = (e.message ?: "测试失败") to false
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                LaPlacePrimaryButton(
                    label = "保存",
                    enabled = baseUrl.isNotBlank() && model.isNotBlank(),
                    onClick = {
                        repo.saveAiConfig(
                            LocalAiConfig(
                                baseUrl = LocalAiService.normalizeBaseUrl(baseUrl),
                                apiKey = apiKey.trim(),
                                model = model.trim(),
                                reasoningEffort = effort.rawValue,
                                cachedModels = models,
                                aiAutoCategorizeTasks = aiAutoCategorize
                            )
                        )
                        repo.showToast("已保存")
                        onSaved()
                    },
                    modifier = Modifier.weight(1.25f)
                )
            }
        }
    }

    if (showModelDialog) {
        LaPlaceRadioDialog(
            title = "选择模型",
            options = models.take(60),
            selected = model,
            labelOf = { it },
            onSelect = { model = it },
            onDismiss = { showModelDialog = false }
        )
    }

    if (showEffortDialog) {
        LaPlaceRadioDialog(
            title = "思考深度",
            options = ReasoningEffort.entries,
            selected = effort,
            labelOf = { it.label },
            onSelect = { effort = it },
            onDismiss = { showEffortDialog = false }
        )
    }
}
