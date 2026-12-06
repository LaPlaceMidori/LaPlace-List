package com.laplacelist.android.ui.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarViewMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplace.ui.chrome.LaPlaceTopBar
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceModalSheet
import com.laplace.ui.components.LaPlaceSheetActionRow
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.CalendarBookItem
import com.laplacelist.android.data.CalendarEventHelper
import com.laplacelist.android.data.CalendarEventItem
import com.laplacelist.android.data.CalendarLayoutHelper
import com.laplacelist.android.data.CalendarScrollAction
import com.laplacelist.android.data.CalendarScrollExpandStateMachine
import com.laplacelist.android.data.ChineseCalendarHelper
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.DayHolidayBadge
import com.laplacelist.android.data.EventLiveState
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import kotlin.math.abs

private data class CalendarViewOption(
    val key: String,
    val label: String,
    val icon: ImageVector
)

private val CALENDAR_VIEW_OPTIONS: List<CalendarViewOption> = listOf(
    CalendarViewOption("day", "日", Icons.Rounded.ViewDay),
    CalendarViewOption("week", "周", Icons.Rounded.CalendarViewWeek),
    CalendarViewOption("month", "月", Icons.Rounded.CalendarViewMonth),
    CalendarViewOption("year", "年", Icons.Rounded.GridView),
    CalendarViewOption("agenda", "日程", Icons.Rounded.ViewAgenda)
)

@Composable
fun CalendarScreen(
    repo: AppRepository,
    uiState: AppUiState,
    onCreateEvent: (LocalDate, Int?, Boolean) -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    val data = uiState.data
    val calendars = remember(data?.calendars) { CalendarEventHelper.activeCalendars(data?.calendars) }
    val calMap = remember(calendars) { calendars.associateBy { it.id } }
    val hiddenCalendars = remember(calendars) { calendars.filter { it.is_visible == 0 } }
    val visibleEvents = remember(calendars, data?.calendarEvents) {
        val vis = calendars.filter { it.is_visible != 0 }.map { it.id }.toSet()
        data?.calendarEvents.orEmpty().filter { vis.contains(it.calendar_id) }
    }
    val showAllCalendarsAction: () -> Unit = {
        scope.launch {
            hiddenCalendars.forEach { cal ->
                repo.updateCalendar(cal.id, mapOf("is_visible" to true))
            }
        }
    }

    val showLunar = data?.preferences?.effectiveShowLunar ?: true
    val weekStartsSunday = (data?.preferences?.effectiveWeekStart ?: 1) == 0

    var mode by remember { mutableStateOf("month") } // day | week | month | year | agenda
    var anchor by remember { mutableStateOf(LocalDate.now()) }
    var nowTick by remember { mutableStateOf(LocalDateTime.now()) }
    var isCalendarExpanded by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowTick = LocalDateTime.now()
        }
    }
    var showModeMenu by remember { mutableStateOf(false) }
    var showBooksManager by remember { mutableStateOf(false) }
    var showBookSheetTab by remember { mutableStateOf<String?>(null) }
    var editingBook by remember { mutableStateOf<CalendarBookItem?>(null) }

    val hiddenEventsOnAnchor = remember(anchor, calendars, hiddenCalendars, data?.calendarEvents) {
        if (hiddenCalendars.isEmpty()) 0
        else {
            val allVisibleCals = calendars.map { it.copy(is_visible = 1) }
            val allOnDay = CalendarEventHelper.eventsOn(anchor, allVisibleCals, data?.calendarEvents)
            val visOnDay = CalendarEventHelper.eventsOn(anchor, calendars, visibleEvents)
            (allOnDay.size - visOnDay.size).coerceAtLeast(0)
        }
    }

    val supportsCollapse = mode == "month" || mode == "week"
    val currentModeOption = CALENDAR_VIEW_OPTIONS.firstOrNull { it.key == mode } ?: CALENDAR_VIEW_OPTIONS[2]

    val headingTitle = when (mode) {
        "day" -> "${anchor.year}年${anchor.monthValue}月${anchor.dayOfMonth}日"
        "year" -> "${anchor.year}年"
        else -> "${anchor.year}年${anchor.monthValue}月"
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (isCalendarExpanded) 180f else 0f,
        animationSpec = if (tokens.reduceMotion) snap() else tween(180),
        label = "calendarChevron"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Layer 1: Single unified top bar
            LaPlaceTopBar(
                title = headingTitle,
                statusDotColor = if (uiState.syncState == "online") null else tokens.warning,
                containerColor = tokens.surfaceCard,
                titleContent = {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                            .then(
                                if (supportsCollapse) {
                                    Modifier.clickable { isCalendarExpanded = !isCalendarExpanded }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = headingTitle,
                            style = MaterialTheme.typography.titleLarge.tabular(),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (supportsCollapse) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (isCalendarExpanded) "收起日历" else "展开日历",
                                tint = tokens.textSecondary,
                                modifier = Modifier
                                    .size(22.dp)
                                    .rotate(chevronRotation)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { anchor = LocalDate.now() }) {
                        Icon(
                            imageVector = Icons.Rounded.Today,
                            contentDescription = "今天",
                            tint = tokens.textPrimary
                        )
                    }

                    Box {
                        IconButton(onClick = { showModeMenu = true }) {
                            Icon(
                                imageVector = currentModeOption.icon,
                                contentDescription = "切换视图",
                                tint = tokens.textPrimary
                            )
                        }
                        DropdownMenu(
                            expanded = showModeMenu,
                            onDismissRequest = { showModeMenu = false }
                        ) {
                            CALENDAR_VIEW_OPTIONS.forEach { opt ->
                                val selected = opt.key == mode
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = opt.label,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) tokens.accent else tokens.textPrimary
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = opt.icon,
                                            contentDescription = null,
                                            tint = if (selected) tokens.accent else tokens.textSecondary
                                        )
                                    },
                                    trailingIcon = if (selected) {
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
                                        mode = opt.key
                                        if (opt.key == "month" || opt.key == "week") {
                                            isCalendarExpanded = true
                                        }
                                        showModeMenu = false
                                    }
                                )
                            }
                        }
                    }

                    Box {
                        IconButton(onClick = { showBooksManager = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Layers,
                                contentDescription = "日历本",
                                tint = tokens.textPrimary
                            )
                        }
                        if (hiddenCalendars.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 10.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(tokens.warning)
                            )
                        }
                    }
                }
            )

            // Layer 2: Calendar grid / timeline + events list
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (mode) {
                    "day" -> DayTimelineView(
                        day = anchor,
                        now = nowTick,
                        calendars = calendars,
                        allVisibleEvents = visibleEvents,
                        events = CalendarEventHelper.eventsOn(anchor, calendars, visibleEvents),
                        calMap = calMap,
                        hiddenEventsCount = hiddenEventsOnAnchor,
                        onShowAllCalendars = showAllCalendarsAction,
                        onStepDay = { delta -> anchor = anchor.plusDays(delta.toLong()) },
                        onTapSlot = { hour -> onCreateEvent(anchor, hour, false) },
                        onEditEvent = onEditEvent
                    )

                    "week" -> WeekView(
                        anchor = anchor,
                        now = nowTick,
                        weekStartsSunday = weekStartsSunday,
                        showLunar = showLunar,
                        expanded = isCalendarExpanded,
                        onExpandedChange = { isCalendarExpanded = it },
                        calendars = calendars,
                        events = visibleEvents,
                        calMap = calMap,
                        hiddenEventsCount = hiddenEventsOnAnchor,
                        onShowAllCalendars = showAllCalendarsAction,
                        onSelectDay = { anchor = it },
                        onStepWeek = { delta -> anchor = anchor.plusWeeks(delta.toLong()) },
                        onCreateEvent = { d -> onCreateEvent(d, null, false) },
                        onEditEvent = onEditEvent
                    )

                    "month" -> MonthView(
                        anchor = anchor,
                        now = nowTick,
                        weekStartsSunday = weekStartsSunday,
                        showLunar = showLunar,
                        expanded = isCalendarExpanded,
                        onExpandedChange = { isCalendarExpanded = it },
                        calendars = calendars,
                        events = visibleEvents,
                        calMap = calMap,
                        hiddenEventsCount = hiddenEventsOnAnchor,
                        onShowAllCalendars = showAllCalendarsAction,
                        onSelectDay = { anchor = it },
                        onStepMonth = { delta -> anchor = anchor.plusMonths(delta.toLong()) },
                        onStepWeek = { delta -> anchor = anchor.plusWeeks(delta.toLong()) },
                        onCreateEvent = { d -> onCreateEvent(d, null, false) },
                        onEditEvent = onEditEvent
                    )

                    "year" -> YearView(
                        year = anchor.year,
                        onStepYear = { delta -> anchor = anchor.plusYears(delta.toLong()) },
                        onSelectMonth = { m ->
                            anchor = LocalDate.of(anchor.year, m, 1)
                            mode = "month"
                        }
                    )

                    else -> AgendaListView(
                        startDay = anchor,
                        calendars = calendars,
                        events = visibleEvents,
                        calMap = calMap,
                        hasHiddenCalendars = hiddenCalendars.isNotEmpty(),
                        onShowAllCalendars = showAllCalendarsAction,
                        onEditEvent = onEditEvent
                    )
                }
            }
        }

        // Standard bottom-right FAB for creating events
        FloatingActionButton(
            onClick = { onCreateEvent(anchor, null, false) },
            containerColor = tokens.accent,
            contentColor = tokens.onAccent,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(LaPlaceSpacing.lg)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "新建日程")
        }
    }

    if (showBooksManager) {
        CalendarBooksManagerSheet(
            calendars = calendars,
            onToggleVisible = { cal, nextVisible ->
                scope.launch { repo.updateCalendar(cal.id, mapOf("is_visible" to nextVisible)) }
            },
            onShowAllCalendars = showAllCalendarsAction,
            onSyncSubscription = { subId ->
                scope.launch { repo.syncCalendarSubscription(subId) }
            },
            onEditBook = { cal ->
                showBooksManager = false
                editingBook = cal
            },
            onDeleteOrUnsubscribe = { cal ->
                scope.launch {
                    if (cal.is_subscribed != 0 && !cal.subscription_id.isNullOrBlank()) {
                        repo.unsubscribeCalendar(cal.subscription_id)
                    } else {
                        repo.deleteCalendar(cal.id)
                    }
                }
            },
            onNewCalendar = {
                showBooksManager = false
                showBookSheetTab = "local"
            },
            onSubscribeHoliday = {
                showBooksManager = false
                showBookSheetTab = "subscribe"
            },
            onDismiss = { showBooksManager = false }
        )
    }

    showBookSheetTab?.let { tab ->
        CalendarBookAndSubscriptionSheet(
            editing = null,
            initialTab = tab,
            repo = repo,
            uiState = uiState,
            onDismiss = { showBookSheetTab = null }
        )
    }

    editingBook?.let { book ->
        CalendarBookAndSubscriptionSheet(
            editing = book,
            initialTab = "local",
            repo = repo,
            uiState = uiState,
            onDismiss = { editingBook = null }
        )
    }
}

@Composable
private fun CalendarBooksManagerSheet(
    calendars: List<CalendarBookItem>,
    onToggleVisible: (CalendarBookItem, Boolean) -> Unit,
    onShowAllCalendars: () -> Unit,
    onSyncSubscription: (String) -> Unit,
    onEditBook: (CalendarBookItem) -> Unit,
    onDeleteOrUnsubscribe: (CalendarBookItem) -> Unit,
    onNewCalendar: () -> Unit,
    onSubscribeHoliday: () -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val hasHidden = calendars.any { it.is_visible == 0 }
    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "日历"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            calendars.forEach { cal ->
                val visible = cal.is_visible != 0
                val isSub = cal.is_subscribed != 0
                val c = LPColors.parseHex(cal.color, tokens.accent)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { onToggleVisible(cal, !visible) }
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = visible,
                        onCheckedChange = { onToggleVisible(cal, it) },
                        colors = CheckboxDefaults.colors(
                            checkedColor = c,
                            uncheckedColor = c.copy(alpha = 0.6f),
                            checkmarkColor = Color.White
                        )
                    )
                    Spacer(modifier = Modifier.width(LaPlaceSpacing.xs))
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
                    ) {
                        Text(
                            text = cal.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (cal.isPinnedSpecial) {
                            Surface(
                                shape = CircleShape,
                                color = c.copy(alpha = if (tokens.isDark) 0.22f else 0.12f)
                            ) {
                                Text(
                                    text = cal.effectiveCalendarType.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    if (isSub && !cal.subscription_id.isNullOrBlank()) {
                        IconButton(onClick = { onSyncSubscription(cal.subscription_id) }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "同步",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(onClick = { onEditBook(cal) }) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "编辑",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (cal.is_default == 0) {
                        IconButton(onClick = { onDeleteOrUnsubscribe(cal) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = if (isSub) "取消订阅" else "删除",
                                tint = tokens.danger,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.sm))

            if (hasHidden) {
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.Check,
                    label = "显示全部日历",
                    onClick = onShowAllCalendars
                )
            }
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.Add,
                label = "新建日历",
                onClick = onNewCalendar
            )
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.Public,
                label = "订阅节假日",
                onClick = onSubscribeHoliday
            )
        }
    }
}

@Composable
private fun DayTimelineView(
    day: LocalDate,
    now: LocalDateTime,
    calendars: List<CalendarBookItem>,
    allVisibleEvents: List<CalendarEventItem>,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    hiddenEventsCount: Int,
    onShowAllCalendars: () -> Unit,
    onStepDay: (Int) -> Unit,
    onTapSlot: (Int) -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val dayKey = DateHelper.formatYmd(day)
    val partition = remember(day, events, calMap, now) {
        CalendarEventHelper.partitionDaySchedule(day = day, events = events, calMap = calMap, now = now)
    }
    val normalAllDay = remember(partition.activeNormal) {
        partition.activeNormal.filter { it.is_all_day || DateHelper.timePart(it.start_at).isEmpty() }
    }
    val hourHeightDp = 84f
    val hourHeight = hourHeightDp.dp
    val gridTopOffsetDp = 8f
    val density = androidx.compose.ui.platform.LocalDensity.current
    val positionedSlices = remember(day, calendars, allVisibleEvents) {
        CalendarEventHelper.buildTimelineLayout(
            day = day,
            calendars = calendars,
            events = allVisibleEvents,
            hourHeightDp = hourHeightDp,
            topOffsetDp = gridTopOffsetDp,
            gapDp = 2f,
            minReadableDp = 22f
        )
    }
    val scroll = rememberScrollState()

    LaunchedEffect(day) {
        val firstActive = positionedSlices.firstOrNull { sl ->
            CalendarEventHelper.liveState(sl.event, dayKey, now) != EventLiveState.PAST
        } ?: positionedSlices.firstOrNull()
        val targetMin = when {
            firstActive != null -> (firstActive.startMin - 20).coerceAtLeast(0)
            day == now.toLocalDate() -> ((now.hour * 60 + now.minute) - 30).coerceAtLeast(0)
            else -> 7 * 60
        }
        val targetPx = with(density) { ((targetMin / 60f) * hourHeightDp).dp.roundToPx() }
        scroll.scrollTo(targetPx.coerceAtLeast(0))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(day) {
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f },
                    onHorizontalDrag = { _, dragAmount -> dx += dragAmount },
                    onDragEnd = {
                        if (abs(dx) > 64f) {
                            onStepDay(if (dx < 0f) 1 else -1)
                        }
                    }
                )
            }
    ) {
        if (hiddenEventsCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surfaceInset)
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已隐藏 $hiddenEventsCount 条日程",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onShowAllCalendars) {
                    Text("全部显示", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
                }
            }
            LaPlaceDivider()
        }

        if (partition.pinnedSpecial.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surfaceCanvas)
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
            ) {
                partition.pinnedSpecial.forEach { ev ->
                    PinnedSpecialBannerRow(
                        ev = ev,
                        book = calMap[ev.calendar_id],
                        onClick = { onEditEvent(ev) }
                    )
                }
            }
            LaPlaceDivider()
        }

        if (normalAllDay.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surfaceInset.copy(alpha = 0.6f))
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
            ) {
                Text("全天", style = MaterialTheme.typography.labelSmall, color = tokens.textSecondary)
                normalAllDay.forEach { ev ->
                    val c = LPColors.parseHex(calMap[ev.calendar_id]?.color, tokens.accent)
                    Surface(
                        onClick = { onEditEvent(ev) },
                        modifier = Modifier.fillMaxWidth(),
                        color = c.copy(alpha = if (tokens.isDark) 0.22f else 0.14f),
                        shape = RoundedCornerShape(LaPlaceRadius.Chip)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(14.dp)
                                    .background(c, RoundedCornerShape(2.dp))
                            )
                            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                            Text(
                                text = ev.title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            LaPlaceDivider()
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(top = LaPlaceSpacing.sm, bottom = 88.dp)
        ) {
            val gutterStartDp = 58.dp
            val trailingPadDp = LaPlaceSpacing.md
            val availableTrackWidth = (maxWidth - gutterStartDp - trailingPadDp).coerceAtLeast(120.dp)
            val colGapDp = 3.dp

            // Hour grid lines aligned flush at y = h * hourHeight + gridTopOffsetDp
            Column(modifier = Modifier.fillMaxWidth()) {
                for (h in 0..23) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(hourHeight)
                            .clickable { onTapSlot(h) }
                    ) {
                        Text(
                            text = String.format("%02d:00", h),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = tokens.textSecondary,
                            modifier = Modifier
                                .width(54.dp)
                                .padding(end = LaPlaceSpacing.sm),
                            textAlign = TextAlign.End
                        )
                        LaPlaceDivider(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 54.dp, top = gridTopOffsetDp.dp)
                        )
                    }
                }
            }

            // Positioned timed events: strict zero-overlap height + side-by-side lane columns
            positionedSlices.forEach { sl ->
                val ev = sl.event
                val live = CalendarEventHelper.liveState(ev, dayKey, now)
                val isPast = live == EventLiveState.PAST
                val c = if (isPast) tokens.textTertiary else LPColors.parseHex(calMap[ev.calendar_id]?.color, tokens.accent)
                val totalColGaps = colGapDp * (sl.colCount - 1)
                val cardWidth = ((availableTrackWidth - totalColGaps) / sl.colCount).coerceAtLeast(44.dp)
                val xOffset = gutterStartDp + (cardWidth + colGapDp) * sl.colIndex
                val isCompact = sl.heightDp < 42f

                Surface(
                    onClick = { onEditEvent(ev) },
                    modifier = Modifier
                        .offset(x = xOffset, y = sl.topDp.dp)
                        .width(cardWidth)
                        .height(sl.heightDp.dp)
                        .alpha(if (isPast) 0.58f else 1f),
                    shape = RoundedCornerShape(LaPlaceRadius.Chip),
                    color = c.copy(alpha = if (tokens.isDark) 0.24f else 0.14f),
                    border = BorderStroke(0.6.dp, c.copy(alpha = 0.35f))
                ) {
                    if (isCompact) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(c, RoundedCornerShape(2.dp))
                            )
                            Text(
                                text = ev.title,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (sl.colCount == 1) {
                                Text(
                                    text = sl.timeLabel,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = tokens.textSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.5.dp)
                                    .fillMaxHeight()
                                    .background(c, RoundedCornerShape(2.dp))
                            )
                            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ev.title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = if (sl.heightDp >= 72f) 2 else 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = sl.timeLabel +
                                        if (ev.location.isNotBlank()) " · ${ev.location}" else "",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = tokens.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (sl.heightDp >= 96f && ev.notes.isNotBlank()) {
                                    Text(
                                        text = ev.notes,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.textTertiary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Current time red indicator on today
            if (day == LocalDate.now()) {
                val now = LocalTime.now()
                val yDp = ((now.hour * 60 + now.minute) / 60f) * hourHeightDp + gridTopOffsetDp - 4f
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset(y = yDp.dp)
                        .padding(start = 50.dp, end = LaPlaceSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(tokens.danger)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.5.dp)
                            .background(tokens.danger)
                    )
                }
            }
        }
    }
}

private class CalendarScrollExpandController(
    val nestedScrollConnection: NestedScrollConnection,
    private val pullProgressProvider: () -> Float,
    val onScrollIdle: () -> Unit,
    val toggleManually: (Boolean) -> Unit
) {
    val pullProgress: Float get() = pullProgressProvider()
}

@Composable
private fun rememberCalendarScrollExpandController(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
): CalendarScrollExpandController {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val currentExpanded by rememberUpdatedState(expanded)
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)

    val stateMachine = remember(density) {
        with(density) {
            CalendarScrollExpandStateMachine(
                collapseThresholdPx = CalendarScrollExpandStateMachine.COLLAPSE_THRESHOLD_DP.dp.toPx(),
                directExpandThresholdPx = CalendarScrollExpandStateMachine.DIRECT_EXPAND_THRESHOLD_DP.dp.toPx(),
                continuousExpandThresholdPx = CalendarScrollExpandStateMachine.CONTINUOUS_EXPAND_THRESHOLD_DP.dp.toPx(),
                topStartTolerancePx = CalendarScrollExpandStateMachine.TOP_START_TOLERANCE_DP.dp.toPx(),
                cooldownMs = CalendarScrollExpandStateMachine.DEFAULT_COOLDOWN_MS
            )
        }
    }
    var pullProgress by remember(stateMachine) { mutableFloatStateOf(0f) }

    val connection = remember(stateMachine, haptic) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                val action = stateMachine.onPostScroll(
                    consumedY = consumed.y,
                    availableY = available.y,
                    isUserInput = source == NestedScrollSource.UserInput,
                    isExpanded = currentExpanded,
                    nowMs = SystemClock.uptimeMillis()
                )
                pullProgress = stateMachine.expandPullProgress
                when (action) {
                    CalendarScrollAction.COLLAPSE -> {
                        currentOnExpandedChange(false)
                    }
                    CalendarScrollAction.EXPAND -> {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnExpandedChange(true)
                    }
                    CalendarScrollAction.NONE -> Unit
                }
                val consumeTopOverscroll = source == NestedScrollSource.UserInput &&
                    !currentExpanded &&
                    available.y > 0f &&
                    (action == CalendarScrollAction.EXPAND || stateMachine.expandPullProgress > 0f)
                return if (consumeTopOverscroll) Offset(0f, available.y) else Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                stateMachine.onGestureEnd()
                pullProgress = 0f
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                stateMachine.onGestureEnd()
                pullProgress = 0f
                return Velocity.Zero
            }
        }
    }

    return remember(stateMachine, connection) {
        CalendarScrollExpandController(
            nestedScrollConnection = connection,
            pullProgressProvider = { pullProgress },
            onScrollIdle = {
                stateMachine.onGestureEnd()
                pullProgress = 0f
            },
            toggleManually = { next ->
                stateMachine.onExternalToggle(SystemClock.uptimeMillis())
                pullProgress = 0f
                if (next && !currentExpanded) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                currentOnExpandedChange(next)
            }
        )
    }
}

@Composable
private fun WeekView(
    anchor: LocalDate,
    now: LocalDateTime,
    weekStartsSunday: Boolean,
    showLunar: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    calendars: List<CalendarBookItem>,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    hiddenEventsCount: Int,
    onShowAllCalendars: () -> Unit,
    onSelectDay: (LocalDate) -> Unit,
    onStepWeek: (Int) -> Unit,
    onCreateEvent: (LocalDate) -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val selectedEvents = remember(anchor, calendars, events) {
        CalendarEventHelper.eventsOn(anchor, calendars, events)
    }
    val expandController = rememberCalendarScrollExpandController(
        expanded = expanded,
        onExpandedChange = onExpandedChange
    )
    val sheetShape = RoundedCornerShape(bottomStart = LaPlaceRadius.Hero, bottomEnd = LaPlaceRadius.Hero)

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = tokens.surfaceCard,
            shape = sheetShape,
            border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(
                    visible = expanded,
                    enter = if (tokens.reduceMotion) fadeIn(snap()) else expandVertically(tween(200)) + fadeIn(tween(160)),
                    exit = if (tokens.reduceMotion) fadeOut(snap()) else shrinkVertically(tween(200)) + fadeOut(tween(140))
                ) {
                    CompactWeekStrip(
                        anchor = anchor,
                        today = now.toLocalDate(),
                        weekStartsSunday = weekStartsSunday,
                        showLunar = showLunar,
                        calendars = calendars,
                        events = events,
                        calMap = calMap,
                        onSelectDay = onSelectDay,
                        onStepWeek = onStepWeek,
                        onSwipeVertical = { dy ->
                            if (dy < -28f) expandController.toggleManually(false)
                        }
                    )
                }

                CalendarCollapseBar(
                    day = anchor,
                    showLunar = showLunar,
                    expanded = expanded,
                    pullProgress = expandController.pullProgress,
                    onToggle = { expandController.toggleManually(!expanded) },
                    onSwipeExpand = { expandController.toggleManually(true) },
                    onSwipeCollapse = { expandController.toggleManually(false) }
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            DayEventCardsList(
                day = anchor,
                now = now,
                events = selectedEvents,
                calMap = calMap,
                hiddenEventsCount = hiddenEventsCount,
                onShowAllCalendars = onShowAllCalendars,
                expandController = expandController,
                onCreateEvent = { onCreateEvent(anchor) },
                onEditEvent = onEditEvent
            )
        }
    }
}

@Composable
private fun MonthView(
    anchor: LocalDate,
    now: LocalDateTime,
    weekStartsSunday: Boolean,
    showLunar: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    calendars: List<CalendarBookItem>,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    hiddenEventsCount: Int,
    onShowAllCalendars: () -> Unit,
    onSelectDay: (LocalDate) -> Unit,
    onStepMonth: (Int) -> Unit,
    onStepWeek: (Int) -> Unit,
    onCreateEvent: (LocalDate) -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val ym = remember(anchor.year, anchor.monthValue) { YearMonth.of(anchor.year, anchor.monthValue) }
    val firstDay = ym.atDay(1)
    val leading = if (weekStartsSunday) firstDay.dayOfWeek.value % 7 else firstDay.dayOfWeek.value - 1
    val totalRows = (leading + ym.lengthOfMonth() + 6) / 7
    val gridStart = firstDay.minusDays(leading.toLong())
    val cells = remember(ym, weekStartsSunday) {
        (0L until (totalRows * 7).toLong()).map { gridStart.plusDays(it) }
    }
    val dayEventsMap = remember(cells, calendars, events) {
        cells.associateWith { d -> CalendarEventHelper.eventsOn(d, calendars, events) }
    }
    val today = now.toLocalDate()
    val headers = if (weekStartsSunday) {
        listOf("日", "一", "二", "三", "四", "五", "六")
    } else {
        listOf("一", "二", "三", "四", "五", "六", "日")
    }
    val selectedEvents = remember(anchor, calendars, events) {
        CalendarEventHelper.eventsOn(anchor, calendars, events)
    }
    val expandController = rememberCalendarScrollExpandController(
        expanded = expanded,
        onExpandedChange = onExpandedChange
    )
    val sheetShape = RoundedCornerShape(bottomStart = LaPlaceRadius.Hero, bottomEnd = LaPlaceRadius.Hero)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val monthMetrics = remember(maxHeight, totalRows, showLunar) {
            CalendarLayoutHelper.computeExpandedMonthMetrics(
                availableHeightDp = maxHeight.value,
                rowCount = totalRows,
                showLunar = showLunar
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = tokens.surfaceCard,
                shape = sheetShape,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Weekday header always visible above month grid or collapsed single-week strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .padding(horizontal = LaPlaceSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        headers.forEach { h ->
                            Text(
                                text = h,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textSecondary
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = expanded,
                        transitionSpec = {
                            if (tokens.reduceMotion) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else {
                                (expandVertically(tween(220)) + fadeIn(tween(180))) togetherWith
                                    (shrinkVertically(tween(220)) + fadeOut(tween(140)))
                            }
                        },
                        label = "monthOrWeekStrip"
                    ) { isExpanded ->
                        if (isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pointerInput(anchor) {
                                        var dx = 0f
                                        var dy = 0f
                                        detectDragGestures(
                                            onDragStart = { dx = 0f; dy = 0f },
                                            onDrag = { _, dragAmount ->
                                                dx += dragAmount.x
                                                dy += dragAmount.y
                                            },
                                            onDragEnd = {
                                                if (abs(dx) > abs(dy) && abs(dx) > 48f) {
                                                    onStepMonth(if (dx < 0f) 1 else -1)
                                                } else if (dy < -32f && abs(dy) > abs(dx)) {
                                                    expandController.toggleManually(false)
                                                }
                                            }
                                        )
                                    }
                                    .padding(
                                        start = LaPlaceSpacing.sm,
                                        end = LaPlaceSpacing.sm,
                                        top = LaPlaceSpacing.xs,
                                        bottom = 6.dp
                                    ),
                                verticalArrangement = Arrangement.spacedBy(monthMetrics.rowGapDp.dp)
                            ) {
                                val rowHeight = monthMetrics.rowHeightDp.dp
                                for (row in 0 until totalRows) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(rowHeight),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        for (col in 0 until 7) {
                                            val d = cells[row * 7 + col]
                                            val inMonth = d.monthValue == anchor.monthValue
                                            val isSelected = d == anchor
                                            val isToday = d == today
                                            val dayEvs = dayEventsMap[d].orEmpty()

                                            CalendarDayCell(
                                                day = d,
                                                inMonth = inMonth,
                                                isSelected = isSelected,
                                                isToday = isToday,
                                                showLunar = showLunar,
                                                dayEvents = dayEvs,
                                                calMap = calMap,
                                                cellHeight = rowHeight,
                                                onClick = { onSelectDay(d) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            CompactWeekStrip(
                                anchor = anchor,
                                today = today,
                                weekStartsSunday = weekStartsSunday,
                                showLunar = showLunar,
                                calendars = calendars,
                                events = events,
                                calMap = calMap,
                                showWeekdayHeader = false,
                                onSelectDay = onSelectDay,
                                onStepWeek = onStepWeek,
                                onSwipeVertical = { dy ->
                                    if (dy > 28f) expandController.toggleManually(true)
                                }
                            )
                        }
                    }

                    CalendarCollapseBar(
                        day = anchor,
                        showLunar = showLunar,
                        expanded = expanded,
                        pullProgress = expandController.pullProgress,
                        onToggle = { expandController.toggleManually(!expanded) },
                        onSwipeExpand = { expandController.toggleManually(true) },
                        onSwipeCollapse = { expandController.toggleManually(false) }
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                DayEventCardsList(
                    day = anchor,
                    now = now,
                    events = selectedEvents,
                    calMap = calMap,
                    hiddenEventsCount = hiddenEventsCount,
                    onShowAllCalendars = onShowAllCalendars,
                    expandController = expandController,
                    onCreateEvent = { onCreateEvent(anchor) },
                    onEditEvent = onEditEvent
                )
            }
        }
    }
}

@Composable
private fun CompactWeekStrip(
    anchor: LocalDate,
    today: LocalDate = LocalDate.now(),
    weekStartsSunday: Boolean,
    showLunar: Boolean,
    calendars: List<CalendarBookItem>,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    showWeekdayHeader: Boolean = true,
    onSelectDay: (LocalDate) -> Unit,
    onStepWeek: (Int) -> Unit,
    onSwipeVertical: (Float) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val startOfWeek = remember(anchor, weekStartsSunday) {
        val dow = anchor.dayOfWeek.value
        val shift = if (weekStartsSunday) -(dow % 7).toLong() else -(dow - 1).toLong()
        anchor.plusDays(shift)
    }
    val weekDays = remember(startOfWeek) { (0L..6L).map { startOfWeek.plusDays(it) } }
    val weekEventsMap = remember(weekDays, calendars, events) {
        weekDays.associateWith { d -> CalendarEventHelper.eventsOn(d, calendars, events) }
    }
    val cellHeight = if (showLunar) 60.dp else 50.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.surfaceCard)
            .pointerInput(anchor) {
                var dx = 0f
                var dy = 0f
                detectDragGestures(
                    onDragStart = { dx = 0f; dy = 0f },
                    onDrag = { _, dragAmount ->
                        dx += dragAmount.x
                        dy += dragAmount.y
                    },
                    onDragEnd = {
                        if (abs(dx) > abs(dy) && abs(dx) > 48f) {
                            onStepWeek(if (dx < 0f) 1 else -1)
                        } else if (abs(dy) > abs(dx)) {
                            onSwipeVertical(dy)
                        }
                    }
                )
            }
            .padding(start = LaPlaceSpacing.sm, end = LaPlaceSpacing.sm, top = LaPlaceSpacing.xs, bottom = 6.dp)
    ) {
        if (showWeekdayHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                weekDays.forEach { d ->
                    Text(
                        text = DateHelper.weekdayCn(d.dayOfWeek).removePrefix("周"),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(cellHeight),
            verticalAlignment = Alignment.CenterVertically
        ) {
            weekDays.forEach { d ->
                val dayEvs = weekEventsMap[d].orEmpty()
                CalendarDayCell(
                    day = d,
                    inMonth = true,
                    isSelected = d == anchor,
                    isToday = d == today,
                    showLunar = showLunar,
                    dayEvents = dayEvs,
                    calMap = calMap,
                    cellHeight = cellHeight,
                    onClick = { onSelectDay(d) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    day: LocalDate,
    inMonth: Boolean,
    isSelected: Boolean,
    isToday: Boolean,
    showLunar: Boolean,
    dayEvents: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    cellHeight: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val isWeekend = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
    val subLabel = remember(day, showLunar, dayEvents, calMap) {
        ChineseCalendarHelper.resolveDayCellSubLabel(
            date = day,
            showLunar = showLunar,
            dayEvents = dayEvents,
            calMap = calMap
        )
    }

    val isSpacious = cellHeight >= 58.dp
    val isCompact = cellHeight < 44.dp
    val showSubLabel = subLabel.text.isNotEmpty() && cellHeight >= 38.dp
    val pillShape = RoundedCornerShape(LaPlaceRadius.Control)
    val horizontalInset = if (isSpacious) 3.dp else 2.dp
    val verticalInset = if (isSpacious) 2.dp else 1.dp

    val pillBackground = when {
        isSelected -> tokens.accent
        isToday -> tokens.accentContainer
        subLabel.holidayBadge == DayHolidayBadge.REST && !tokens.isEInk ->
            tokens.accent.copy(
                alpha = if (tokens.isDark) {
                    if (inMonth) 0.12f else 0.06f
                } else {
                    if (inMonth) 0.07f else 0.04f
                }
            )
        else -> Color.Transparent
    }
    val todayBorder = if (isToday && !isSelected) {
        BorderStroke(
            width = if (tokens.isEInk) 1.25.dp else 1.dp,
            color = tokens.resolveTint(tokens.accent).copy(alpha = if (tokens.isEInk) 1f else 0.42f)
        )
    } else {
        null
    }

    Box(
        modifier = modifier
            .height(cellHeight)
            .padding(horizontal = horizontalInset, vertical = verticalInset)
            .clip(pillShape)
            .background(pillBackground)
            .then(if (todayBorder != null) Modifier.border(todayBorder, pillShape) else Modifier)
            .clickable(onClick = onClick)
    ) {
        // Optional subtle corner holiday rest/work marker ("休" / "班")
        if (subLabel.holidayBadge != DayHolidayBadge.NONE && cellHeight >= 46.dp) {
            val isRest = subLabel.holidayBadge == DayHolidayBadge.REST
            val badgeTint = when {
                isSelected -> tokens.onAccent
                isRest -> tokens.resolveTint(tokens.accent)
                else -> tokens.resolveTint(tokens.warning)
            }
            val badgeBg = when {
                isSelected -> tokens.onAccent.copy(alpha = 0.22f)
                !inMonth -> badgeTint.copy(alpha = if (tokens.isDark) 0.14f else 0.10f)
                else -> badgeTint.copy(alpha = if (tokens.isDark) 0.22f else 0.14f)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 3.dp)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(badgeBg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isRest) "休" else "班",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 8.sp,
                        lineHeight = 9.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (!inMonth && !isSelected) badgeTint.copy(alpha = 0.55f) else badgeTint
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val dayNumberStyle = when {
                isSpacious -> MaterialTheme.typography.titleMedium.tabular().copy(
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.SemiBold
                )
                isCompact -> MaterialTheme.typography.labelLarge.tabular().copy(
                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.SemiBold
                )
                else -> MaterialTheme.typography.bodyLarge.tabular().copy(
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.SemiBold
                )
            }
            val dayNumberColor = when {
                isSelected -> tokens.onAccent
                !inMonth -> tokens.textTertiary.copy(alpha = if (tokens.isEInk) 0.55f else 0.42f)
                isToday -> tokens.resolveTint(tokens.accent)
                isWeekend -> tokens.resolveTint(tokens.accent).copy(
                    alpha = if (tokens.isEInk) 1f else if (tokens.isDark) 0.92f else 0.88f
                )
                else -> tokens.textPrimary
            }

            Text(
                text = day.dayOfMonth.toString(),
                style = dayNumberStyle,
                color = dayNumberColor,
                maxLines = 1
            )

            if (showSubLabel) {
                Spacer(modifier = Modifier.height(if (isSpacious) 2.dp else 1.dp))
                val subColor = when {
                    isSelected -> tokens.onAccent.copy(alpha = 0.88f)
                    !inMonth -> tokens.textTertiary.copy(alpha = if (tokens.isEInk) 0.45f else 0.34f)
                    subLabel.isAccent -> tokens.resolveTint(tokens.accent).copy(
                        alpha = if (tokens.isEInk) 1f else 0.92f
                    )
                    else -> tokens.textSecondary.copy(alpha = if (tokens.isDark) 0.82f else 0.78f)
                }
                Text(
                    text = subLabel.text,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = if (isSpacious) 10.5.sp else 9.5.sp,
                        lineHeight = if (isSpacious) 13.sp else 11.sp,
                        fontWeight = if (subLabel.isAccent) FontWeight.Medium else FontWeight.Normal,
                        letterSpacing = 0.sp
                    ),
                    color = subColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!isCompact) {
                Spacer(modifier = Modifier.height(if (isSpacious) 4.dp else 2.dp))
                Box(
                    modifier = Modifier.height(5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (dayEvents.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            dayEvents.take(3).forEach { ev ->
                                val rawDot = if (isSelected) {
                                    tokens.onAccent.copy(alpha = 0.88f)
                                } else {
                                    tokens.resolveTint(
                                        LPColors.parseHex(calMap[ev.calendar_id]?.color, tokens.accent)
                                    )
                                }
                                val dotColor = if (!inMonth && !isSelected) rawDot.copy(alpha = 0.40f) else rawDot
                                Box(
                                    modifier = Modifier
                                        .size(if (isSpacious) 4.dp else 3.5.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                            }
                        }
                    }
                }
            } else if (dayEvents.isNotEmpty()) {
                Spacer(modifier = Modifier.height(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    dayEvents.take(3).forEach { ev ->
                        val rawDot = if (isSelected) {
                            tokens.onAccent.copy(alpha = 0.88f)
                        } else {
                            tokens.resolveTint(
                                LPColors.parseHex(calMap[ev.calendar_id]?.color, tokens.accent)
                            )
                        }
                        val dotColor = if (!inMonth && !isSelected) rawDot.copy(alpha = 0.40f) else rawDot
                        Box(
                            modifier = Modifier
                                .size(3.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarCollapseBar(
    day: LocalDate,
    showLunar: Boolean,
    expanded: Boolean,
    pullProgress: Float = 0f,
    onToggle: () -> Unit,
    onSwipeExpand: () -> Unit,
    onSwipeCollapse: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val clampedPull = pullProgress.coerceIn(0f, 1f)
    val animatedPull by animateFloatAsState(
        targetValue = if (tokens.reduceMotion) 0f else clampedPull,
        animationSpec = tween(durationMillis = if (clampedPull > 0f) 40 else 180),
        label = "collapseHandlePull"
    )
    val handleWidth = (36f + 22f * animatedPull).dp
    val handleAlpha = 0.36f + 0.50f * animatedPull
    val handleColor = if (animatedPull > 0.08f) {
        tokens.resolveTint(tokens.accent).copy(alpha = handleAlpha)
    } else {
        tokens.textTertiary.copy(alpha = handleAlpha)
    }
    val lunarInfo = remember(day, showLunar) {
        if (showLunar) DateHelper.chineseCalendarDayInfo(day) else null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(expanded) {
                var dragAccum = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onVerticalDrag = { _, dragAmount -> dragAccum += dragAmount },
                    onDragEnd = {
                        if (dragAccum < -24f && expanded) onSwipeCollapse()
                        else if (dragAccum > 24f && !expanded) onSwipeExpand()
                    }
                )
            }
            .clickable(onClick = onToggle)
            .padding(start = LaPlaceSpacing.lg, end = LaPlaceSpacing.lg, top = 4.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
        ) {
            Text(
                text = "${day.monthValue}月${day.dayOfMonth}日 ${DateHelper.weekdayCn(day.dayOfWeek)}",
                style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (lunarInfo != null) {
                val highlight = lunarInfo.festival ?: lunarInfo.solarTerm
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
                ) {
                    Text(
                        text = if (highlight != null) {
                            lunarInfo.lunarFullMonthDayText
                        } else {
                            "${lunarInfo.ganZhiYear} · ${lunarInfo.lunarFullMonthDayText}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (highlight != null) {
                        Text(
                            text = "· $highlight",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.resolveTint(tokens.accent),
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .width(handleWidth)
                .height(3.5.dp)
                .clip(CircleShape)
                .background(handleColor)
        )
    }
}

@Composable
private fun YearView(
    year: Int,
    onStepYear: (Int) -> Unit,
    onSelectMonth: (Int) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val today = LocalDate.now()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(year) {
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f },
                    onHorizontalDrag = { _, dragAmount -> dx += dragAmount },
                    onDragEnd = {
                        if (abs(dx) > 56f) {
                            onStepYear(if (dx < 0f) 1 else -1)
                        }
                    }
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(start = LaPlaceSpacing.lg, end = LaPlaceSpacing.lg, top = LaPlaceSpacing.lg, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
    ) {
        for (row in 0 until 4) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                for (col in 1..3) {
                    val m = row * 3 + col
                    val ym = YearMonth.of(year, m)
                    val isCurMonth = today.year == year && today.monthValue == m
                    LaPlaceCard(
                        onClick = { onSelectMonth(m) },
                        modifier = Modifier.weight(1f),
                        containerColor = if (isCurMonth) tokens.accentContainer else tokens.surfaceCard,
                        contentPadding = PaddingValues(LaPlaceSpacing.md)
                    ) {
                        Text(
                            text = "${m}月",
                            style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = if (isCurMonth) tokens.onAccentContainer else tokens.textPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "${ym.lengthOfMonth()} 天",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = if (isCurMonth) tokens.onAccentContainer.copy(alpha = 0.8f) else tokens.textSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgendaListView(
    startDay: LocalDate,
    calendars: List<CalendarBookItem>,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    hasHiddenCalendars: Boolean,
    onShowAllCalendars: () -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val daysWithEvents = remember(startDay, calendars, events) {
        (0L until 30L).mapNotNull { off ->
            val d = startDay.plusDays(off)
            val list = CalendarEventHelper.eventsOn(d, calendars, events)
            if (list.isEmpty()) null else d to list
        }
    }

    if (daysWithEvents.isEmpty()) {
        LaPlaceEmptyState(
            icon = Icons.AutoMirrored.Outlined.EventNote,
            title = if (hasHiddenCalendars) "部分日历已隐藏" else "未来 30 天暂无日程",
            actionLabel = if (hasHiddenCalendars) "显示全部日历" else null,
            onAction = if (hasHiddenCalendars) onShowAllCalendars else null
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = LaPlaceSpacing.lg,
                end = LaPlaceSpacing.lg,
                top = LaPlaceSpacing.md,
                bottom = 88.dp
            ),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
        ) {
            daysWithEvents.forEach { (d, dayEvs) ->
                item(key = "hdr_$d") {
                    Text(
                        text = "${DateHelper.formatYmd(d)} · ${DateHelper.friendlyDay(DateHelper.formatYmd(d))} (${DateHelper.weekdayCn(d.dayOfWeek)})",
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = tokens.accent
                    )
                }
                items(dayEvs, key = { "${d}_${it.id}" }) { ev ->
                    EventRowCard(ev, calMap[ev.calendar_id], onClick = { onEditEvent(ev) })
                }
            }
        }
    }
}

@Composable
private fun DayEventCardsList(
    day: LocalDate,
    now: LocalDateTime,
    events: List<CalendarEventItem>,
    calMap: Map<String, CalendarBookItem>,
    hiddenEventsCount: Int = 0,
    onShowAllCalendars: (() -> Unit)? = null,
    expandController: CalendarScrollExpandController,
    onCreateEvent: () -> Unit,
    onEditEvent: (CalendarEventItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val dayKey = DateHelper.formatYmd(day)
    val partition = remember(day, events, calMap, now) {
        CalendarEventHelper.partitionDaySchedule(day = day, events = events, calMap = calMap, now = now)
    }
    val orderedNormal = partition.orderedNormal
    val targetIndex = partition.firstActiveIndex

    val listState = rememberLazyListState()

    // Always jump cleanly to the first active normal event when switching dates (ended normal events sit above)
    LaunchedEffect(day, targetIndex, orderedNormal.size) {
        val safeIdx = if (orderedNormal.isEmpty()) 0 else targetIndex.coerceIn(0, orderedNormal.size - 1)
        listState.scrollToItem(safeIdx)
        expandController.onScrollIdle()
    }

    // Safety net: clear per-gesture accumulators & handle pull progress when scrolling settles/cancels
    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress) {
            expandController.onScrollIdle()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (hiddenEventsCount > 0 && onShowAllCalendars != null && events.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surfaceInset)
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "另有 $hiddenEventsCount 条日程已隐藏",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onShowAllCalendars) {
                    Text("全部显示", style = MaterialTheme.typography.labelLarge, color = tokens.accent)
                }
            }
            LaPlaceDivider()
        }

        // Pinned top special-date banner: ONLY events from holiday / special calendars
        if (partition.pinnedSpecial.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surfaceCanvas)
                    .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
            ) {
                partition.pinnedSpecial.forEach { ev ->
                    PinnedSpecialBannerRow(
                        ev = ev,
                        book = calMap[ev.calendar_id],
                        onClick = { onEditEvent(ev) }
                    )
                }
            }
            LaPlaceDivider()
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nestedScroll(expandController.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = LaPlaceSpacing.lg,
                end = LaPlaceSpacing.lg,
                top = LaPlaceSpacing.md,
                bottom = 88.dp
            ),
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
        ) {
            if (events.isEmpty()) {
                item(key = "empty_day") {
                    Box(
                        modifier = Modifier.fillParentMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (hiddenEventsCount > 0 && onShowAllCalendars != null) {
                            LaPlaceEmptyState(
                                icon = Icons.Outlined.EventAvailable,
                                title = "已隐藏 $hiddenEventsCount 条日程",
                                actionLabel = "显示全部日历",
                                onAction = onShowAllCalendars
                            )
                        } else {
                            LaPlaceEmptyState(
                                icon = Icons.Outlined.EventAvailable,
                                title = "当天暂无日程",
                                actionLabel = "新建日程",
                                onAction = onCreateEvent
                            )
                        }
                    }
                }
            } else if (orderedNormal.isEmpty()) {
                item(key = "only_special_spacer") {
                    Spacer(modifier = Modifier.fillParentMaxSize())
                }
            } else {
                items(orderedNormal, key = { "${dayKey}_${it.id}" }) { ev ->
                    val live = CalendarEventHelper.liveState(ev, dayKey, now)
                    EventRowCard(
                        ev = ev,
                        book = calMap[ev.calendar_id],
                        liveState = live,
                        onClick = { onEditEvent(ev) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PinnedSpecialBannerRow(
    ev: CalendarEventItem,
    book: CalendarBookItem?,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val c = LPColors.parseHex(book?.color, tokens.accent)
    val trailingText = buildString {
        val st = if (ev.is_all_day) "" else DateHelper.timePart(ev.start_at)
        if (st.isNotEmpty()) append("$st · ")
        append(book?.name?.take(8) ?: book?.effectiveCalendarType?.label ?: "")
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(LaPlaceRadius.Control),
        color = c.copy(alpha = if (tokens.isDark) 0.20f else 0.11f),
        border = BorderStroke(0.6.dp, c.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LaPlaceSpacing.md, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c)
            )
            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
            Text(
                text = ev.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (trailingText.isNotEmpty()) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EventRowCard(
    ev: CalendarEventItem,
    book: CalendarBookItem?,
    liveState: EventLiveState = EventLiveState.UPCOMING,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val isPast = liveState == EventLiveState.PAST
    val isOngoing = liveState == EventLiveState.ONGOING
    val c = if (isPast) tokens.textTertiary else LPColors.parseHex(book?.color, tokens.accent)

    LaPlaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isPast) 0.52f else 1f),
        onClick = onClick,
        contentPadding = PaddingValues(LaPlaceSpacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c)
            )
            Spacer(modifier = Modifier.width(LaPlaceSpacing.md))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = ev.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (isOngoing) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (isPast) tokens.textSecondary else tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (isOngoing) append("进行中 · ")
                        append(CalendarEventHelper.timeRangeText(ev))
                        if (book != null) append(" · ${book.name}")
                        if (ev.location.isNotBlank()) append(" · ${ev.location}")
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = if (isOngoing) tokens.accent else tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (ev.notes.isNotBlank()) {
                    Text(
                        text = ev.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!ev.repeatRule?.type.isNullOrBlank()) {
                Icon(
                    imageVector = Icons.Rounded.Repeat,
                    contentDescription = "重复",
                    modifier = Modifier.size(16.dp),
                    tint = tokens.textSecondary
                )
            }
        }
    }
}
