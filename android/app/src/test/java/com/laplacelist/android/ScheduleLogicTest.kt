package com.laplacelist.android

import com.laplacelist.android.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleLogicTest {

    @Test
    fun testThreeModeTaskTimeEngine() {
        val now = LocalDateTime.of(2026, 12, 3, 15, 0)

        val noDeadline = TaskItem(id = "t1", title = "长期阅读", due_date = null, is_all_day = true)
        assertTrue(TaskTimeHelper.appearsInToday(noDeadline, now))
        assertFalse(TaskTimeHelper.isExpired(noDeadline, now))
        assertEquals("24:00前", TaskTimeHelper.todaySlot(noDeadline, now).timeLabel)
        assertTrue(TaskTimeHelper.todaySlot(noDeadline, now).isNoDeadline)

        val pastDateOnly = TaskItem(id = "t2", title = "昨天任务", due_date = "2026-12-02", is_all_day = true)
        assertTrue(TaskTimeHelper.appearsInToday(pastDateOnly, now))
        assertTrue(TaskTimeHelper.isExpired(pastDateOnly, now))
        assertEquals("24:00前", TaskTimeHelper.todaySlot(pastDateOnly, now).timeLabel)

        val timedTodayPast = TaskItem(id = "t3", title = "上午会议", start_date = "2026-12-03T10:00:00", due_date = "2026-12-03T11:00:00", is_all_day = false)
        assertTrue(TaskTimeHelper.isExpired(timedTodayPast, now))
        assertEquals("10:00", TaskTimeHelper.todaySlot(timedTodayPast, now).timeLabel)
    }

    @Test
    fun testScheduleReminderPlannerBothLeadAndOnTime() {
        val zone = ZoneId.of("Asia/Shanghai")
        val nowMillis = LocalDateTime.of(2026, 12, 3, 8, 0).atZone(zone).toInstant().toEpochMilli()

        val snapshot = BootstrapResponse(
            preferences = AppPreferences(
                scheduleNotifyEnabled = true,
                scheduleNotifyMode = "both",
                scheduleLeadMinutes = 15,
                scheduleNotifySound = true
            ),
            calendars = listOf(CalendarBookItem(id = "cal_default", name = "默认日历", is_default = 1, is_visible = 1)),
            calendarEvents = listOf(
                CalendarEventItem(
                    id = "ev_daily",
                    calendar_id = "cal_default",
                    title = "每日站会",
                    start_at = "2026-12-03T09:00:00",
                    end_at = "2026-12-03T09:30:00",
                    is_all_day = false,
                    repeatRule = RepeatRule(type = "daily", interval = 1)
                ),
                CalendarEventItem(
                    id = "ev_holiday",
                    calendar_id = "cal_default",
                    title = "春节",
                    start_at = "2026-12-03",
                    end_at = "2026-12-03",
                    is_all_day = true,
                    reminders = listOf(-1)
                )
            )
        )

        val planned = ScheduleReminderPlanner.computeUpcomingReminders(snapshot, nowMillis = nowMillis, horizonDays = 2, zoneId = zone)
        // 3 days (today, +1, +2) x 2 triggers per day (15 min before + on-time) = 6; holiday all-day is skipped
        assertEquals(6, planned.size)
        assertEquals(15, planned[0].offsetMinutes)
        assertEquals(0, planned[1].offsetMinutes)
        assertTrue(planned[0].title.contains("15 分钟后开始"))
        assertTrue(planned[1].title.contains("现在开始"))
    }

    @Test
    fun testBackupDraftParsing() {
        val sample = """
            {
              "format": "laplace-list-backup",
              "version": "2.1.0",
              "exportedAt": "2026-12-03T08:00:00Z",
              "preferences": {"accent": "emerald"},
              "tasks": [{"id":"t1","title":"A"}],
              "calendars": [{"id":"cal_default","name":"默认日历"}],
              "calendarEvents": [{"id":"e1","title":"日程1"}],
              "calendarSubscriptions": [{"id":"s1","preset_key":"cn_full"}]
            }
        """.trimIndent()
        val draft = BackupImportDraft.parse(sample, "test-backup.json")
        assertNotNull(draft)
        assertEquals(1, draft!!.tasksCount)
        assertEquals(1, draft.calendarEventsCount)
        assertEquals(1, draft.subscriptionsCount)
        assertTrue(draft.hasPreferences)

        assertNull(BackupImportDraft.parse("""{"foo":"bar"}""", "invalid.json"))
    }

    @Test
    fun testHideCompletedAlsoHidesPastSchedules() {
        val now = LocalDateTime.of(2026, 12, 3, 14, 30)
        val todayKey = "2026-12-03"
        val events = listOf(
            CalendarEventItem(id = "e_allday", calendar_id = "cal_default", title = "节假日", start_at = "2026-12-03", end_at = "2026-12-03", is_all_day = true),
            CalendarEventItem(id = "e_past", calendar_id = "cal_default", title = "晨会", start_at = "2026-12-03T09:00:00", end_at = "2026-12-03T10:00:00", is_all_day = false),
            CalendarEventItem(id = "e_ongoing", calendar_id = "cal_default", title = "评审", start_at = "2026-12-03T14:00:00", end_at = "2026-12-03T15:00:00", is_all_day = false),
            CalendarEventItem(id = "e_upcoming", calendar_id = "cal_default", title = "晚课", start_at = "2026-12-03T19:00:00", end_at = "2026-12-03T20:00:00", is_all_day = false)
        )

        val shownAll = CalendarEventHelper.filterVisibleTodayEvents(events, todayKey, now, showCompleted = true)
        assertEquals(4, shownAll.size)

        val hiddenCompleted = CalendarEventHelper.filterVisibleTodayEvents(events, todayKey, now, showCompleted = false)
        assertEquals(listOf("e_allday", "e_ongoing", "e_upcoming"), hiddenCompleted.map { it.id })
    }

    @Test
    fun testAiTaskCategorizationPromptAndMissingJsonParser() {
        val autoPrompt = LocalAiService.buildTaskCategorizationPrompt(aiAutoCategorize = true)
        assertTrue(autoPrompt.contains("由 AI 决定 = 是"))
        assertTrue(autoPrompt.contains("get_workspace_overview"))
        assertTrue(autoPrompt.contains("manage_lists_and_sections"))
        assertTrue(autoPrompt.contains("quadrant"))

        val manualPrompt = LocalAiService.buildTaskCategorizationPrompt(aiAutoCategorize = false)
        assertTrue(manualPrompt.contains("由 AI 决定 = 否"))
        assertTrue(manualPrompt.contains("未提供分组属性"))
        assertTrue(manualPrompt.contains("未提供紧急程度属性"))
        assertTrue(manualPrompt.contains("missing_task_attributes"))

        // Parse missing BOTH (fenced JSON)
        val fencedBoth = """
            ```json
            {"type":"missing_task_attributes","missing_statuses":["未提供分组属性","未提供紧急程度属性"],"message":"请补充任务属性","pending_task_summary":"写周报"}
            ```
        """.trimIndent()
        val parsedBoth = LocalAiService.parseMissingAttributesPrompt(fencedBoth)
        assertNotNull(parsedBoth)
        assertTrue(parsedBoth!!.missingGroup)
        assertTrue(parsedBoth.missingQuadrant)
        assertEquals("写周报", parsedBoth.pendingTaskSummary)

        // Parse missing ONLY group
        val onlyGroup = """{"type":"missing_task_attributes","missing_statuses":["未提供分组属性"],"message":"请选择分组"}"""
        val parsedGroup = LocalAiService.parseMissingAttributesPrompt(onlyGroup)
        assertNotNull(parsedGroup)
        assertTrue(parsedGroup!!.missingGroup)
        assertFalse(parsedGroup.missingQuadrant)

        // Parse missing ONLY urgency/quadrant
        val onlyUrgency = """{"type":"missing_task_attributes","missing_statuses":["未提供紧急程度属性"],"message":"请选择四象限"}"""
        val parsedUrg = LocalAiService.parseMissingAttributesPrompt(onlyUrgency)
        assertNotNull(parsedUrg)
        assertFalse(parsedUrg!!.missingGroup)
        assertTrue(parsedUrg.missingQuadrant)

        // Normal reply should NOT trigger form
        assertNull(LocalAiService.parseMissingAttributesPrompt("已为您创建任务「写周报」。"))

        // Explicit quadrant takes precedence over legacy heuristic
        val t = TaskItem(id = "t_q", title = "未来重要紧急任务", priority = 0, quadrant = "q1", due_date = "2027-01-01")
        assertEquals(TaskQuadrant.Q1, t.effectiveQuadrant("2026-12-03"))
    }

    @Test
    fun testTimelineLayoutZeroOverlapBackToBackAndConcurrent() {
        val cals = listOf(CalendarBookItem(id = "cal_default", name = "默认日历", is_default = 1, is_visible = 1))
        val day = LocalDate.of(2026, 12, 6)
        val events = listOf(
            CalendarEventItem(
                id = "sleep", calendar_id = "cal_default", title = "睡眠",
                start_at = "2026-12-02T23:00:00", end_at = "2026-12-03T07:30:00",
                repeatRule = RepeatRule(type = "daily", interval = 1)
            ),
            CalendarEventItem(
                id = "rest1", calendar_id = "cal_default", title = "午间休息",
                start_at = "2026-12-02T15:00:00", end_at = "2026-12-02T15:20:00",
                repeatRule = RepeatRule(type = "daily", interval = 1)
            ),
            CalendarEventItem(
                id = "jp", calendar_id = "cal_default", title = "下午学习",
                start_at = "2026-12-02T15:20:00", end_at = "2026-12-02T17:20:00",
                repeatRule = RepeatRule(type = "daily", interval = 1)
            ),
            CalendarEventItem(
                id = "prep2", calendar_id = "cal_default", title = "课间整理",
                start_at = "2026-12-02T17:20:00", end_at = "2026-12-02T17:40:00",
                repeatRule = RepeatRule(type = "daily", interval = 1)
            ),
            CalendarEventItem(
                id = "gym2", calendar_id = "cal_default", title = "晚间运动",
                start_at = "2026-12-02T17:40:00", end_at = "2026-12-02T19:40:00",
                repeatRule = RepeatRule(type = "daily", interval = 1)
            ),
            CalendarEventItem(
                id = "short10", calendar_id = "cal_default", title = "短10分钟",
                start_at = "2026-12-06T10:00:00", end_at = "2026-12-06T10:10:00"
            ),
            CalendarEventItem(
                id = "after10", calendar_id = "cal_default", title = "紧接10:10",
                start_at = "2026-12-06T10:10:00", end_at = "2026-12-06T11:00:00"
            ),
            // Two truly overlapping events at 20:00-21:00 and 20:30-21:30
            CalendarEventItem(
                id = "ovA", calendar_id = "cal_default", title = "重叠A",
                start_at = "2026-12-06T20:00:00", end_at = "2026-12-06T21:00:00"
            ),
            CalendarEventItem(
                id = "ovB", calendar_id = "cal_default", title = "重叠B",
                start_at = "2026-12-06T20:30:00", end_at = "2026-12-06T21:30:00"
            )
        )

        val layout = CalendarEventHelper.buildTimelineLayout(
            day = day,
            calendars = cals,
            events = events,
            hourHeightDp = 84f,
            topOffsetDp = 8f,
            gapDp = 2f
        )

        // Cross-midnight sleep must produce BOTH morning 00:00-07:30 and night 23:00-24:00 slices
        val sleepSlices = layout.filter { it.event.id == "sleep" }
        assertEquals(2, sleepSlices.size)
        assertEquals(0, sleepSlices[0].startMin)
        assertEquals(450, sleepSlices[0].endMin)
        assertEquals(23 * 60, sleepSlices[1].startMin)
        assertEquals(24 * 60, sleepSlices[1].endMin)

        // Back-to-back events must stay full-width (colCount == 1) and NEVER overlap vertically
        val byId = layout.associateBy { it.key }
        val rest1 = byId["rest1_main_2026-12-06"]!!
        val jp = byId["jp_main_2026-12-06"]!!
        val prep2 = byId["prep2_main_2026-12-06"]!!
        val gym2 = byId["gym2_main_2026-12-06"]!!
        val short10 = byId["short10_main_2026-12-06"]!!
        val after10 = byId["after10_main_2026-12-06"]!!

        assertEquals(1, rest1.colCount)
        assertEquals(1, jp.colCount)
        assertTrue("rest1 bottom (${rest1.topDp + rest1.heightDp}) must be <= jp top (${jp.topDp})", rest1.topDp + rest1.heightDp <= jp.topDp - 1.5f)
        assertTrue("jp bottom (${jp.topDp + jp.heightDp}) must be <= prep2 top (${prep2.topDp})", jp.topDp + jp.heightDp <= prep2.topDp - 1.5f)
        assertTrue("prep2 bottom (${prep2.topDp + prep2.heightDp}) must be <= gym2 top (${gym2.topDp})", prep2.topDp + prep2.heightDp <= gym2.topDp - 1.5f)
        assertTrue("10-min back-to-back must not overlap", short10.topDp + short10.heightDp <= after10.topDp - 1.5f)

        // Truly concurrent events must be packed side-by-side in 2 distinct columns
        val ovA = byId["ovA_main_2026-12-06"]!!
        val ovB = byId["ovB_main_2026-12-06"]!!
        assertEquals(2, ovA.colCount)
        assertEquals(2, ovB.colCount)
        assertNotEquals(ovA.colIndex, ovB.colIndex)
    }

    @Test
    fun testCalendarBookTypeAndPartitionDaySchedule() {
        val cals = listOf(
            CalendarBookItem(id = "cal_default", name = "默认日历", calendar_type = "normal", is_default = 1, is_visible = 1),
            CalendarBookItem(id = "cal_legacy_normal", name = "工作", calendar_type = null, is_subscribed = 0),
            CalendarBookItem(id = "cal_cn", name = "中国节假日", calendar_type = null, is_subscribed = 1),
            CalendarBookItem(id = "cal_bday", name = "生日与纪念日", calendar_type = "special", is_subscribed = 0)
        )

        assertEquals(CalendarBookType.NORMAL, cals[0].effectiveCalendarType)
        assertFalse(cals[0].isPinnedSpecial)
        assertEquals(CalendarBookType.NORMAL, cals[1].effectiveCalendarType)
        assertFalse(cals[1].isPinnedSpecial)
        assertEquals(CalendarBookType.HOLIDAY, cals[2].effectiveCalendarType)
        assertTrue(cals[2].isPinnedSpecial)
        assertEquals(CalendarBookType.SPECIAL, cals[3].effectiveCalendarType)
        assertTrue(cals[3].isPinnedSpecial)
        assertEquals(MainModule.CALENDAR, AppUiState().activeModule)

        val events = listOf(
            CalendarEventItem(id = "hol", calendar_id = "cal_cn", title = "大雪", start_at = "2026-12-06", end_at = "2026-12-06", is_all_day = true),
            CalendarEventItem(id = "bday", calendar_id = "cal_bday", title = "纪念日", start_at = "2026-12-06", end_at = "2026-12-06", is_all_day = true),
            CalendarEventItem(id = "norm_allday", calendar_id = "cal_default", title = "代码冻结", start_at = "2026-12-06", end_at = "2026-12-06", is_all_day = true),
            CalendarEventItem(id = "e1", calendar_id = "cal_default", title = "起床", start_at = "2026-12-06T07:30:00", end_at = "2026-12-06T08:10:00", repeatRule = RepeatRule(type = "daily")),
            CalendarEventItem(id = "e2", calendar_id = "cal_default", title = "午休", start_at = "2026-12-06T11:20:00", end_at = "2026-12-06T12:40:00", repeatRule = RepeatRule(type = "daily")),
            CalendarEventItem(id = "e3", calendar_id = "cal_default", title = "下午学习", start_at = "2026-12-06T15:20:00", end_at = "2026-12-06T17:20:00", repeatRule = RepeatRule(type = "daily")),
            CalendarEventItem(id = "e4", calendar_id = "cal_legacy_normal", title = "锻炼", start_at = "2026-12-06T17:40:00", end_at = "2026-12-06T19:40:00", repeatRule = RepeatRule(type = "daily"))
        )

        // Today at 16:00: ONLY holiday & special go to pinnedSpecial; normal all-day stays in activeNormal!
        val midday = LocalDateTime.of(2026, 12, 6, 16, 0)
        val todayPart = CalendarEventHelper.partitionDaySchedule(
            day = LocalDate.of(2026, 12, 6),
            events = events,
            calendars = cals,
            now = midday
        )
        assertEquals(setOf("hol", "bday"), todayPart.pinnedSpecial.map { it.id }.toSet())
        assertEquals(listOf("e1", "e2"), todayPart.pastNormal.map { it.id })
        assertEquals(listOf("norm_allday", "e3", "e4"), todayPart.activeNormal.map { it.id })
        assertEquals(listOf("e1", "e2", "norm_allday", "e3", "e4"), todayPart.orderedNormal.map { it.id })
        assertEquals(2, todayPart.firstActiveIndex)

        // Future day (Dec 7): pinnedSpecial still holds holiday/special, pastNormal empty, firstActiveIndex == 0
        val futurePart = CalendarEventHelper.partitionDaySchedule(
            day = LocalDate.of(2026, 12, 7),
            events = events,
            calendars = cals,
            now = midday
        )
        assertEquals(setOf("hol", "bday"), futurePart.pinnedSpecial.map { it.id }.toSet())
        assertTrue(futurePart.pastNormal.isEmpty())
        assertEquals(5, futurePart.activeNormal.size)
        assertEquals(0, futurePart.firstActiveIndex)

        // Past day (Dec 5) with timed-only normal events: all timed ended -> activeNormal empty -> firstActiveIndex == 0
        val timedOnlyPast = events.filter { it.id != "norm_allday" }
        val pastPart = CalendarEventHelper.partitionDaySchedule(
            day = LocalDate.of(2026, 12, 5),
            events = timedOnlyPast,
            calendars = cals,
            now = midday
        )
        assertEquals(setOf("hol", "bday"), pastPart.pinnedSpecial.map { it.id }.toSet())
        assertEquals(4, pastPart.pastNormal.size)
        assertTrue(pastPart.activeNormal.isEmpty())
        assertEquals(0, pastPart.firstActiveIndex)
    }

    @Test
    fun testAiCalendarAttributePromptAndMissingJsonParser() {
        val autoPrompt = LocalAiService.buildCalendarAttributePrompt(aiAutoCategorize = true)
        assertTrue(autoPrompt.contains("由 AI 决定 = 是"))
        assertTrue(autoPrompt.contains("calendar_type"))
        assertTrue(autoPrompt.contains("生日与纪念日"))
        assertTrue(autoPrompt.contains("special"))
        assertTrue(autoPrompt.contains("holiday"))
        assertTrue(autoPrompt.contains("normal"))

        val manualPrompt = LocalAiService.buildCalendarAttributePrompt(aiAutoCategorize = false)
        assertTrue(manualPrompt.contains("由 AI 决定 = 否"))
        assertTrue(manualPrompt.contains("missing_calendar_attributes"))
        assertTrue(manualPrompt.contains("未提供所属日历"))
        assertTrue(manualPrompt.contains("未提供日历属性"))

        // Event missing both calendar and calendar_type (fenced JSON)
        val fencedEventBoth = """
            ```json
            {
              "type": "missing_calendar_attributes",
              "target": "event",
              "missing_statuses": ["未提供所属日历", "未提供日历属性"],
              "message": "请补充日历属性后继续创建：",
              "pending_summary": "5月20日 妈妈生日"
            }
            ```
        """.trimIndent()
        val parsedEventBoth = LocalAiService.parseMissingCalendarAttributesPrompt(fencedEventBoth)
        assertNotNull(parsedEventBoth)
        assertEquals("event", parsedEventBoth!!.target)
        assertTrue(parsedEventBoth.missingCalendar)
        assertTrue(parsedEventBoth.missingCalendarType)
        assertEquals("5月20日 妈妈生日", parsedEventBoth.pendingSummary)

        // Calendar book missing calendar_type only
        val calTypeOnly = """{"type":"missing_calendar_attributes","target":"calendar","missing_statuses":["未提供日历属性"],"message":"请选择日历属性","pending_summary":"家庭日历"}"""
        val parsedCal = LocalAiService.parseMissingCalendarAttributesPrompt(calTypeOnly)
        assertNotNull(parsedCal)
        assertEquals("calendar", parsedCal!!.target)
        assertFalse(parsedCal.missingCalendar)
        assertTrue(parsedCal.missingCalendarType)
        assertEquals("家庭日历", parsedCal.pendingSummary)

        // Event missing calendar only
        val eventCalOnly = """{"type":"missing_calendar_attributes","target":"event","missing_statuses":["未提供所属日历"],"message":"请选择所属日历"}"""
        val parsedEventCalOnly = LocalAiService.parseMissingCalendarAttributesPrompt(eventCalOnly)
        assertNotNull(parsedEventCalOnly)
        assertEquals("event", parsedEventCalOnly!!.target)
        assertTrue(parsedEventCalOnly.missingCalendar)
        assertFalse(parsedEventCalOnly.missingCalendarType)

        // Normal text & task prompt should NOT trigger calendar form
        assertNull(LocalAiService.parseMissingCalendarAttributesPrompt("已为您添加日程「项目评审」。"))
        assertNull(
            LocalAiService.parseMissingCalendarAttributesPrompt(
                """{"type":"missing_task_attributes","missing_statuses":["未提供分组属性"]}"""
            )
        )
    }

    @Test
    fun testCalendarScrollExpandStateMachinePhysics() {
        // Use 1px == 1dp scale so thresholds are exact (56, 56, 104, 16, 450ms)
        fun newMachine() = CalendarScrollExpandStateMachine(
            collapseThresholdPx = CalendarScrollExpandStateMachine.COLLAPSE_THRESHOLD_DP,
            directExpandThresholdPx = CalendarScrollExpandStateMachine.DIRECT_EXPAND_THRESHOLD_DP,
            continuousExpandThresholdPx = CalendarScrollExpandStateMachine.CONTINUOUS_EXPAND_THRESHOLD_DP,
            topStartTolerancePx = CalendarScrollExpandStateMachine.TOP_START_TOLERANCE_DP,
            cooldownMs = CalendarScrollExpandStateMachine.DEFAULT_COOLDOWN_MS
        )

        // 1. Expanded: slow push below 56dp does NOT collapse; reaching 56dp collapses once and locks same gesture
        run {
            val sm = newMachine()
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = -30f, availableY = 0f, isUserInput = true, isExpanded = true, nowMs = 1_000L)
            )
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = -20f, availableY = 0f, isUserInput = true, isExpanded = true, nowMs = 1_020L)
            )
            // Works even when list is short/empty (consumedY == 0, availableY < 0)
            assertEquals(
                CalendarScrollAction.COLLAPSE,
                sm.onPostScroll(consumedY = 0f, availableY = -6f, isUserInput = true, isExpanded = true, nowMs = 1_040L)
            )
            // Same gesture lock: further drags (even after state flips to collapsed) must NOT re-trigger
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 200f, isUserInput = true, isExpanded = false, nowMs = 1_600L)
            )
            assertEquals(0f, sm.expandPullProgress, 0.0001f)
        }

        // 2. Collapsed: normal up/down browsing in middle of list (availableY == 0) NEVER expands
        run {
            val sm = newMachine()
            for (step in 0 until 10) {
                assertEquals(
                    CalendarScrollAction.NONE,
                    sm.onPostScroll(consumedY = 40f, availableY = 0f, isUserInput = true, isExpanded = false, nowMs = 2_000L + step * 16L)
                )
                assertEquals(0f, sm.expandPullProgress, 0.0001f)
            }
            for (step in 0 until 5) {
                assertEquals(
                    CalendarScrollAction.NONE,
                    sm.onPostScroll(consumedY = -40f, availableY = 0f, isUserInput = true, isExpanded = false, nowMs = 2_300L + step * 16L)
                )
            }
        }

        // 3. Collapsed: inertial fling hitting top edge (isUserInput == false) NEVER expands
        run {
            val sm = newMachine()
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 180f, isUserInput = false, isExpanded = false, nowMs = 3_000L)
            )
            assertEquals(0f, sm.expandPullProgress, 0.0001f)
        }

        // 4. Collapsed at top: direct downward pull reaches 56dp -> expands with smooth progress
        run {
            val sm = newMachine()
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 28f, isUserInput = true, isExpanded = false, nowMs = 4_000L)
            )
            assertEquals(0.5f, sm.expandPullProgress, 0.01f)
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 27f, isUserInput = true, isExpanded = false, nowMs = 4_020L)
            )
            assertEquals(
                CalendarScrollAction.EXPAND,
                sm.onPostScroll(consumedY = 0f, availableY = 1f, isUserInput = true, isExpanded = false, nowMs = 4_040L)
            )
            assertEquals(0f, sm.expandPullProgress, 0.0001f)
        }

        // 5. Collapsed from mid-list: scroll up to top (>= 16dp consumed) + modest 40dp overscroll must NOT expand;
        //    only deliberate >= 104dp overscroll expands
        run {
            val sm = newMachine()
            // Scroll up from below to reach top edge
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 80f, availableY = 0f, isUserInput = true, isExpanded = false, nowMs = 5_000L)
            )
            // Small accidental overshoot (40dp) after hitting top -> MUST stay collapsed
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 40f, isUserInput = true, isExpanded = false, nowMs = 5_020L)
            )
            assertTrue(sm.expandPullProgress > 0f && sm.expandPullProgress < 0.5f)
            // Still under 104dp at 100dp total overscroll
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 60f, isUserInput = true, isExpanded = false, nowMs = 5_040L)
            )
            // Crossing 104dp triggers EXPAND
            assertEquals(
                CalendarScrollAction.EXPAND,
                sm.onPostScroll(consumedY = 0f, availableY = 4f, isUserInput = true, isExpanded = false, nowMs = 5_060L)
            )
        }

        // 6. Cooldown (450ms): reverse drag after gesture end within 450ms NEVER oscillates;
        //    after >= 450ms cleanly toggles again
        run {
            val sm = newMachine()
            assertEquals(
                CalendarScrollAction.COLLAPSE,
                sm.onPostScroll(consumedY = -60f, availableY = 0f, isUserInput = true, isExpanded = true, nowMs = 6_000L)
            )
            sm.onGestureEnd()
            // Immediately reverse drag at +200ms (inside 450ms cooldown) -> blocked!
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 120f, isUserInput = true, isExpanded = false, nowMs = 6_200L)
            )
            assertEquals(0f, sm.expandPullProgress, 0.0001f)
            // Still blocked at +449ms
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = 0f, availableY = 120f, isUserInput = true, isExpanded = false, nowMs = 6_449L)
            )
            // At +450ms cooldown elapsed -> expands cleanly
            assertEquals(
                CalendarScrollAction.EXPAND,
                sm.onPostScroll(consumedY = 0f, availableY = 56f, isUserInput = true, isExpanded = false, nowMs = 6_450L)
            )
            sm.onGestureEnd()
            // Reverse collapse within 450ms of expansion -> blocked!
            assertEquals(
                CalendarScrollAction.NONE,
                sm.onPostScroll(consumedY = -100f, availableY = 0f, isUserInput = true, isExpanded = true, nowMs = 6_800L)
            )
            // After 450ms -> collapses cleanly
            assertEquals(
                CalendarScrollAction.COLLAPSE,
                sm.onPostScroll(consumedY = -56f, availableY = 0f, isUserInput = true, isExpanded = true, nowMs = 6_900L)
            )
        }
    }
}
