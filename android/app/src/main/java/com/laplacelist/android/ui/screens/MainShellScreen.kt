package com.laplacelist.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.ViewKanban
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.chrome.LaPlaceAdaptiveShell
import com.laplace.ui.chrome.LaPlaceEmblem
import com.laplace.ui.chrome.LaPlaceNavDestination
import com.laplace.ui.chrome.LaPlaceTopBar
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceSearchBar
import com.laplace.ui.components.LocalToastController
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.FilterItem
import com.laplacelist.android.data.MainModule
import com.laplacelist.android.data.TagItem
import com.laplacelist.android.data.TaskListItem
import com.laplacelist.android.data.TaskScope
import com.laplacelist.android.data.TaskTimeHelper
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch

private enum class ShellTab {
    CALENDAR,
    TASKS,
    WORKSPACE,
    AI,
    SETTINGS
}

private data class WorkspaceOption(
    val module: MainModule,
    val label: String,
    val icon: ImageVector
)

private val WORKSPACE_OPTIONS: List<WorkspaceOption> = listOf(
    WorkspaceOption(MainModule.MATRIX, "四象限", Icons.Rounded.GridView),
    WorkspaceOption(MainModule.KANBAN, "看板", Icons.Rounded.ViewKanban),
    WorkspaceOption(MainModule.COUNTDOWN, "倒数日", Icons.Rounded.HourglassEmpty),
    WorkspaceOption(MainModule.STICKY, "便签", Icons.AutoMirrored.Rounded.StickyNote2),
    WorkspaceOption(MainModule.STATS, "统计", Icons.Rounded.BarChart)
)

private fun MainModule.toShellTab(): ShellTab = when (this) {
    MainModule.TASKS -> ShellTab.TASKS
    MainModule.CALENDAR -> ShellTab.CALENDAR
    MainModule.MATRIX,
    MainModule.KANBAN,
    MainModule.COUNTDOWN,
    MainModule.STICKY,
    MainModule.STATS -> ShellTab.WORKSPACE
    MainModule.AI -> ShellTab.AI
    MainModule.SETTINGS -> ShellTab.SETTINGS
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainShellScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val toastController = LocalToastController.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val imeVisible = WindowInsets.isImeVisible

    var showSearchBar by remember { mutableStateOf(false) }
    var showTasksOverflow by remember { mutableStateOf(false) }
    var showBriefing by remember { mutableStateOf(false) }
    var showListSheet by remember { mutableStateOf<Pair<Boolean, TaskListItem?>>(false to null) }
    var showTagSheet by remember { mutableStateOf<Pair<Boolean, TagItem?>>(false to null) }
    var showFilterSheet by remember { mutableStateOf<Pair<Boolean, FilterItem?>>(false to null) }
    var eventDraft by remember { mutableStateOf<CalendarEventDraft?>(null) }
    var lastWorkspaceModule by remember { mutableStateOf(MainModule.MATRIX) }

    val activeTab = uiState.activeModule.toShellTab()
    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val offlineDotColor: Color? = if (uiState.syncState == "online") null else tokens.warning

    LaunchedEffect(uiState.activeModule) {
        if (uiState.activeModule != MainModule.TASKS && showSearchBar) {
            showSearchBar = false
            repo.setSearchText("")
        }
        if (uiState.activeModule.toShellTab() == ShellTab.WORKSPACE) {
            lastWorkspaceModule = uiState.activeModule
        }
    }

    val selectedTask = remember(uiState.selectedTaskId, uiState.data?.tasks) {
        val tid = uiState.selectedTaskId ?: return@remember null
        uiState.data?.tasks?.firstOrNull { it.id == tid }
    }

    // If notification deep-link set selectedEventId, open event editor cleanly
    LaunchedEffect(uiState.selectedEventId, uiState.data?.calendarEvents) {
        val eid = uiState.selectedEventId ?: return@LaunchedEffect
        val found = uiState.data?.calendarEvents?.firstOrNull { it.id == eid }
        if (found != null) {
            eventDraft = CalendarEventDraft(editing = found)
            repo.selectEvent(null)
        }
    }

    val tasksTopTitle = when (val sc = uiState.scope) {
        TaskScope.Today -> "今天"
        TaskScope.Next7 -> "最近 7 天"
        TaskScope.All -> "全部任务"
        TaskScope.Done -> "已完成"
        TaskScope.Trash -> "垃圾桶"
        is TaskScope.CustomList -> uiState.data?.lists?.firstOrNull { it.id == sc.listId }?.name ?: "清单"
        is TaskScope.Tag -> "#${sc.name}"
        is TaskScope.Filter -> uiState.data?.filters?.firstOrNull { it.id == sc.filterId }?.name ?: "过滤器"
    }

    val destinations = remember {
        listOf(
            LaPlaceNavDestination(
                id = ShellTab.CALENDAR,
                shortLabel = "日历",
                fullLabel = "日历",
                selectedIcon = Icons.Rounded.CalendarMonth,
                unselectedIcon = Icons.Outlined.CalendarMonth
            ),
            LaPlaceNavDestination(
                id = ShellTab.TASKS,
                shortLabel = "任务",
                fullLabel = "任务",
                selectedIcon = Icons.Rounded.CheckCircle,
                unselectedIcon = Icons.Outlined.CheckCircle
            ),
            LaPlaceNavDestination(
                id = ShellTab.WORKSPACE,
                shortLabel = "视图",
                fullLabel = "视图",
                selectedIcon = Icons.Rounded.GridView,
                unselectedIcon = Icons.Outlined.GridView
            ),
            LaPlaceNavDestination(
                id = ShellTab.AI,
                shortLabel = "AI",
                fullLabel = "AI",
                selectedIcon = Icons.Rounded.AutoAwesome,
                unselectedIcon = Icons.Outlined.AutoAwesome
            ),
            LaPlaceNavDestination(
                id = ShellTab.SETTINGS,
                shortLabel = "设置",
                fullLabel = "设置",
                selectedIcon = Icons.Rounded.Settings,
                unselectedIcon = Icons.Outlined.Settings
            )
        )
    }

    LaPlaceAdaptiveShell(
        destinations = destinations,
        selectedId = activeTab,
        onSelect = { tab ->
            when (tab) {
                ShellTab.CALENDAR -> repo.selectModule(MainModule.CALENDAR)
                ShellTab.TASKS -> repo.selectModule(MainModule.TASKS)
                ShellTab.WORKSPACE -> repo.selectModule(lastWorkspaceModule)
                ShellTab.AI -> repo.selectModule(MainModule.AI)
                ShellTab.SETTINGS -> repo.selectModule(MainModule.SETTINGS)
            }
        },
        homeId = ShellTab.CALENDAR,
        hideBottomBar = imeVisible,
        drawerState = drawerState,
        drawerContent = {
            SidebarDrawerContent(
                repo = repo,
                uiState = uiState,
                onClose = { scope.launch { drawerState.close() } },
                onNewList = { showListSheet = true to null },
                onEditList = { showListSheet = true to it },
                onNewTag = { showTagSheet = true to null },
                onEditTag = { showTagSheet = true to it },
                onNewFilter = { showFilterSheet = true to null },
                onEditFilter = { showFilterSheet = true to it }
            )
        },
        railHeader = {
            Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(LaPlaceRadius.Control))
                    .clickable(onClick = openDrawer),
                contentAlignment = Alignment.Center
            ) {
                LaPlaceEmblem(
                    size = 32.dp,
                    showContainer = true,
                    tint = tokens.accent
                )
            }
            Spacer(modifier = Modifier.height(LaPlaceSpacing.xs))
        },
        toastController = toastController
    ) { shellModifier ->
        BackHandler(enabled = drawerState.isOpen) {
            scope.launch { drawerState.close() }
        }

        Column(
            modifier = shellModifier
                .fillMaxSize()
                .background(tokens.surfaceCanvas)
                .consumeWindowInsets(WindowInsets.navigationBars)
                .imePadding()
        ) {
            // Only TASKS uses the shell top bar; CALENDAR / WORKSPACE / AI / SETTINGS each render their own single-row bar.
            if (activeTab == ShellTab.TASKS) {
                LaPlaceTopBar(
                    title = tasksTopTitle,
                    statusDotColor = offlineDotColor,
                    navigationIcon = {
                        IconButton(onClick = openDrawer) {
                            Icon(
                                imageVector = Icons.Rounded.Menu,
                                contentDescription = "清单",
                                tint = tokens.textPrimary
                            )
                        }
                    },
                    titleContent = if (showSearchBar) {
                        {
                            LaPlaceSearchBar(
                                query = uiState.searchText,
                                onQueryChange = { repo.setSearchText(it) },
                                placeholder = when (uiState.scope) {
                                    TaskScope.Trash -> "搜索垃圾桶"
                                    TaskScope.Today -> "搜索今日日程与待办"
                                    else -> "搜索任务"
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        null
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (showSearchBar) repo.setSearchText("")
                                showSearchBar = !showSearchBar
                            }
                        ) {
                            Icon(
                                imageVector = if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = if (showSearchBar) "关闭搜索" else "搜索",
                                tint = tokens.textPrimary
                            )
                        }
                        if (!showSearchBar) {
                            Box {
                                IconButton(onClick = { showTasksOverflow = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "更多",
                                        tint = tokens.textPrimary
                                    )
                                }
                                DropdownMenu(
                                    expanded = showTasksOverflow,
                                    onDismissRequest = { showTasksOverflow = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("每日简报") },
                                        leadingIcon = { Icon(Icons.Outlined.WbSunny, contentDescription = null) },
                                        onClick = {
                                            showTasksOverflow = false
                                            showBriefing = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("立即同步") },
                                        leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null) },
                                        onClick = {
                                            showTasksOverflow = false
                                            scope.launch { repo.refresh() }
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (activeTab) {
                    ShellTab.TASKS -> TasksScreen(
                        repo = repo,
                        uiState = uiState,
                        onEditEvent = { ev -> eventDraft = CalendarEventDraft(editing = ev) }
                    )

                    ShellTab.CALENDAR -> CalendarScreen(
                        repo = repo,
                        uiState = uiState,
                        onOpenDrawer = openDrawer,
                        onCreateEvent = { date, hour, allDay ->
                            eventDraft = CalendarEventDraft(
                                initialDate = date,
                                initialHour = hour,
                                initialAllDay = allDay
                            )
                        },
                        onEditEvent = { ev -> eventDraft = CalendarEventDraft(editing = ev) }
                    )

                    ShellTab.WORKSPACE -> WorkspaceHubScreen(
                        repo = repo,
                        uiState = uiState,
                        onOpenDrawer = openDrawer
                    )

                    ShellTab.AI -> AiScreen(
                        repo = repo,
                        uiState = uiState,
                        onOpenDrawer = openDrawer
                    )

                    ShellTab.SETTINGS -> SettingsScreen(repo = repo, uiState = uiState)
                }
            }
        }
    }

    // Global Modal Sheets
    selectedTask?.let { t ->
        TaskEditorSheet(task = t, repo = repo, uiState = uiState, onDismiss = { repo.selectTask(null) })
    }

    eventDraft?.let { draft ->
        CalendarEventEditorSheet(draft = draft, repo = repo, uiState = uiState, onDismiss = { eventDraft = null })
    }

    if (showListSheet.first) {
        ListEditorSheet(editing = showListSheet.second, repo = repo, onDismiss = { showListSheet = false to null })
    }
    if (showTagSheet.first) {
        TagEditorSheet(editing = showTagSheet.second, repo = repo, onDismiss = { showTagSheet = false to null })
    }
    if (showFilterSheet.first) {
        FilterEditorSheet(editing = showFilterSheet.second, repo = repo, uiState = uiState, onDismiss = { showFilterSheet = false to null })
    }
    if (showBriefing) {
        DailyBriefingSheet(repo = repo, onDismiss = { showBriefing = false })
    }
    uiState.pendingBackupImport?.let { draft ->
        BackupImportConfirmSheet(draft = draft, repo = repo, uiState = uiState, onDismiss = { repo.cancelBackupImport() })
    }
}

/**
 * Single-bar Workspace Hub switching 四象限 / 看板 / 倒数日 / 便签 / 统计 via title dropdown
 * (zero stacked top bar + segmented strip).
 */
@Composable
private fun WorkspaceHubScreen(
    repo: AppRepository,
    uiState: AppUiState,
    onOpenDrawer: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val activeOption = WORKSPACE_OPTIONS.firstOrNull { it.module == uiState.activeModule }
        ?: WORKSPACE_OPTIONS.first()
    var showSwitchMenu by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        LaPlaceTopBar(
            title = activeOption.label,
            statusDotColor = if (uiState.syncState == "online") null else tokens.warning,
            navigationIcon = {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Rounded.Menu,
                        contentDescription = "清单",
                        tint = tokens.textPrimary
                    )
                }
            },
            titleContent = {
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                            .clickable { showSwitchMenu = true }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = activeOption.label,
                            style = MaterialTheme.typography.titleLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "切换视图",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showSwitchMenu,
                        onDismissRequest = { showSwitchMenu = false }
                    ) {
                        WORKSPACE_OPTIONS.forEach { option ->
                            val isSelected = option.module == activeOption.module
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = option.label,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) tokens.accent else tokens.textPrimary
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = option.icon,
                                        contentDescription = null,
                                        tint = if (isSelected) tokens.accent else tokens.textSecondary
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = tokens.accent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    showSwitchMenu = false
                                    repo.selectModule(option.module)
                                }
                            )
                        }
                    }
                }
            }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (activeOption.module) {
                MainModule.MATRIX -> MatrixScreen(repo, uiState)
                MainModule.KANBAN -> KanbanScreen(repo, uiState)
                MainModule.COUNTDOWN -> CountdownScreen(repo, uiState)
                MainModule.STICKY -> StickyNotesScreen(repo, uiState)
                MainModule.STATS -> StatsScreen(repo, uiState)
                else -> MatrixScreen(repo, uiState)
            }
        }
    }
}

@Composable
private fun SidebarDrawerContent(
    repo: AppRepository,
    uiState: AppUiState,
    onClose: () -> Unit,
    onNewList: () -> Unit,
    onEditList: (TaskListItem) -> Unit,
    onNewTag: () -> Unit,
    onEditTag: (TagItem) -> Unit,
    onNewFilter: () -> Unit,
    onEditFilter: (FilterItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val data = uiState.data
    val todo = data?.tasks.orEmpty().filter { it.kind == "task" && it.status == "todo" && it.parent_id == null }
    val todayCount = todo.count { TaskTimeHelper.appearsInToday(it) }
    val lists = data?.lists.orEmpty()
    val tags = data?.tags.orEmpty()
    val filters = data?.filters.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = LaPlaceSpacing.md, vertical = LaPlaceSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
    ) {
        // Suite Brand Header with LaPlace Master Rosette
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LaPlaceSpacing.sm, vertical = LaPlaceSpacing.sm)
        ) {
            LaPlaceEmblem(
                size = 36.dp,
                showContainer = true,
                tint = tokens.accent
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "LaPlace List",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val profileLabel = uiState.activeProfile?.label.orEmpty()
                if (profileLabel.isNotBlank()) {
                    Text(
                        text = profileLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))

        // Smart Views
        DrawerSectionHeader(title = "智能视图")
        DrawerItemRow(
            selectedIcon = Icons.Rounded.WbSunny,
            unselectedIcon = Icons.Outlined.WbSunny,
            tint = tokens.warning,
            label = "今天",
            count = todayCount,
            selected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Today,
            onClick = { repo.selectScope(TaskScope.Today); onClose() }
        )
        DrawerItemRow(
            selectedIcon = Icons.Rounded.DateRange,
            unselectedIcon = Icons.Outlined.DateRange,
            tint = tokens.danger,
            label = "最近 7 天",
            count = 0,
            selected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Next7,
            onClick = { repo.selectScope(TaskScope.Next7); onClose() }
        )
        DrawerItemRow(
            selectedIcon = Icons.Rounded.Inbox,
            unselectedIcon = Icons.Outlined.Inbox,
            tint = tokens.info,
            label = "全部任务",
            count = todo.size,
            selected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.All,
            onClick = { repo.selectScope(TaskScope.All); onClose() }
        )
        DrawerItemRow(
            selectedIcon = Icons.Rounded.TaskAlt,
            unselectedIcon = Icons.Outlined.TaskAlt,
            tint = tokens.success,
            label = "已完成",
            count = 0,
            selected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Done,
            onClick = { repo.selectScope(TaskScope.Done); onClose() }
        )
        DrawerItemRow(
            selectedIcon = Icons.Rounded.Delete,
            unselectedIcon = Icons.Outlined.DeleteOutline,
            tint = tokens.textSecondary,
            label = "垃圾桶",
            count = data?.deletedTasks?.size ?: 0,
            selected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Trash,
            onClick = { repo.selectScope(TaskScope.Trash); onClose() }
        )

        // Custom Lists
        DrawerSectionHeader(title = "清单", onAdd = onNewList)
        lists.forEach { list ->
            val cnt = todo.count { it.list_id == list.id }
            val isSelected = uiState.scope == TaskScope.CustomList(list.id) &&
                (uiState.activeModule == MainModule.TASKS || uiState.activeModule == MainModule.KANBAN)
            DrawerItemRow(
                selectedIcon = Icons.AutoMirrored.Rounded.List,
                unselectedIcon = Icons.AutoMirrored.Outlined.List,
                tint = LPColors.parseHex(list.color, tokens.accent),
                label = list.name,
                count = cnt,
                selected = isSelected,
                onEdit = { onEditList(list) },
                onClick = { repo.selectScope(TaskScope.CustomList(list.id)); onClose() }
            )
        }

        // Tags
        DrawerSectionHeader(title = "标签", onAdd = onNewTag)
        tags.forEach { tag ->
            val isSelected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Tag(tag.name)
            DrawerItemRow(
                selectedIcon = Icons.Rounded.Tag,
                unselectedIcon = Icons.Outlined.Tag,
                tint = LPColors.parseHex(tag.color, tokens.accent),
                label = "#${tag.name}",
                count = 0,
                selected = isSelected,
                onEdit = { onEditTag(tag) },
                onClick = { repo.selectScope(TaskScope.Tag(tag.name)); onClose() }
            )
        }

        // Custom Filters
        DrawerSectionHeader(title = "过滤器", onAdd = onNewFilter)
        filters.forEach { flt ->
            val isSelected = uiState.activeModule == MainModule.TASKS && uiState.scope == TaskScope.Filter(flt.id)
            DrawerItemRow(
                selectedIcon = Icons.Rounded.FilterList,
                unselectedIcon = Icons.Outlined.FilterList,
                tint = LPColors.parseHex(flt.color, tokens.accent),
                label = flt.name,
                count = 0,
                selected = isSelected,
                onEdit = { onEditFilter(flt) },
                onClick = { repo.selectScope(TaskScope.Filter(flt.id)); onClose() }
            )
        }

        Spacer(modifier = Modifier.height(LaPlaceSpacing.xl))
    }
}

@Composable
private fun DrawerSectionHeader(
    title: String,
    onAdd: (() -> Unit)? = null
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = LaPlaceSpacing.md, end = LaPlaceSpacing.xs, top = LaPlaceSpacing.md, bottom = LaPlaceSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = tokens.textSecondary,
            modifier = Modifier.weight(1f)
        )
        if (onAdd != null) {
            IconButton(
                onClick = onAdd,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "新建$title",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun DrawerItemRow(
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    tint: Color,
    label: String,
    count: Int,
    selected: Boolean,
    onEdit: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val shape = RoundedCornerShape(LaPlaceRadius.Control)
    val bgColor = if (selected) tokens.accentContainer else Color.Transparent
    val textColor = if (selected) tokens.onAccentContainer else tokens.textPrimary
    val resolvedTint = if (selected) tokens.accent else tint

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onClick,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp),
            shape = shape,
            color = bgColor,
            contentColor = textColor,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = LaPlaceSpacing.md, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                Icon(
                    imageVector = if (selected) selectedIcon else unselectedIcon,
                    contentDescription = null,
                    tint = tokens.resolveTint(resolvedTint),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (count > 0) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = if (selected) tokens.onAccentContainer else tokens.textSecondary
                    )
                }
            }
        }

        if (onEdit != null) {
            IconButton(
                onClick = onEdit,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "编辑",
                    tint = tokens.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
