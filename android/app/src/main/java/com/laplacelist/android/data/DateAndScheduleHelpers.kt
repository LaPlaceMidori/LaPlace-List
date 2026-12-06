package com.laplacelist.android.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Date

object DateHelper {
    private val ymdFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val isoDateTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    fun todayDate(): LocalDate = LocalDate.now()

    fun todayKey(): String = todayDate().format(ymdFormatter)

    fun offsetKey(days: Long, base: LocalDate = todayDate()): String = base.plusDays(days).format(ymdFormatter)

    fun formatYmd(date: LocalDate): String = date.format(ymdFormatter)

    fun formatLocalDateTime(dt: LocalDateTime): String = dt.format(isoDateTimeFormatter)

    fun parseYmd(raw: String?): LocalDate? {
        if (raw.isNullOrBlank() || raw.length < 10) return null
        return runCatching { LocalDate.parse(raw.substring(0, 10), ymdFormatter) }.getOrNull()
    }

    fun parseDateTime(raw: String?): LocalDateTime? {
        if (raw.isNullOrBlank()) return null
        if (raw.contains("T") && raw.length >= 16) {
            val trimmed = if (raw.length >= 19) raw.substring(0, 19) else "${raw.substring(0, 16)}:00"
            return runCatching { LocalDateTime.parse(trimmed, isoDateTimeFormatter) }.getOrNull()
        }
        return parseYmd(raw)?.atStartOfDay()
    }

    fun datePart(iso: String?): String {
        if (iso.isNullOrBlank() || iso.length < 10) return ""
        return iso.substring(0, 10)
    }

    fun timePart(iso: String?): String {
        if (iso.isNullOrBlank() || !iso.contains("T") || iso.length < 16) return ""
        return iso.substring(11, 16)
    }

    fun parseHmToMinutes(hm: String): Int? {
        val parts = hm.split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    fun weekdayCn(dow: DayOfWeek): String = when (dow) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    fun friendlyDay(key: String, today: LocalDate = todayDate()): String {
        val d = parseYmd(key) ?: return ""
        val diff = ChronoUnit.DAYS.between(today, d)
        return when {
            diff == 0L -> "今天"
            diff == 1L -> "明天"
            diff == -1L -> "昨天"
            diff in 2L..6L -> weekdayCn(d.dayOfWeek)
            d.year == today.year -> "${d.monthValue}月${d.dayOfMonth}日"
            else -> "${d.year}年${d.monthValue}月${d.dayOfMonth}日"
        }
    }

    data class ShortDueInfo(val text: String, val isOverdue: Boolean, val isToday: Boolean)

    fun shortDueLabel(task: TaskItem, today: LocalDate = todayDate()): ShortDueInfo {
        val d = datePart(task.due_date ?: task.start_date)
        if (d.isEmpty()) return ShortDueInfo("", false, false)
        val todayStr = formatYmd(today)
        val t = if (task.is_all_day) "" else timePart(task.start_date ?: task.due_date)
        val day = friendlyDay(d, today)
        val text = if (t.isEmpty()) day else "$day $t"
        return ShortDueInfo(text, d < todayStr && task.status == "todo", d == todayStr)
    }

    fun countdownDays(target: String, mode: String, includeStart: Boolean, today: LocalDate = todayDate()): Int {
        val tDate = parseYmd(target) ?: return 0
        val raw = ChronoUnit.DAYS.between(today, tDate).toInt()
        return if (mode == "countup") {
            val passed = maxOf(0, -raw)
            if (includeStart) passed + 1 else passed
        } else {
            val rem = maxOf(0, raw)
            if (includeStart) rem + 1 else rem
        }
    }

    /** Native Android ICU Chinese Lunar Calendar label (identical to macOS Calendar(.chinese)). */
    fun chineseLunarDay(date: LocalDate): String {
        return runCatching {
            val cal = android.icu.util.ChineseCalendar()
            cal.time = Date.from(date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant())
            val month = cal.get(android.icu.util.Calendar.MONTH) + 1 // 1..12
            val day = cal.get(android.icu.util.Calendar.DAY_OF_MONTH)
            val cnMonths = arrayOf("", "正月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "冬月", "腊月")
            val cnDays = arrayOf(
                "", "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
                "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
                "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
            )
            if (day == 1 && month in 1..12) cnMonths[month]
            else if (day in 1 until cnDays.size) cnDays[day]
            else ""
        }.getOrDefault("")
    }
}

enum class EventLiveState { ALL_DAY, PAST, ONGOING, UPCOMING }

object CalendarEventHelper {
    fun activeCalendars(raw: List<CalendarBookItem>?): List<CalendarBookItem> {
        if (raw.isNullOrEmpty()) {
            return listOf(
                CalendarBookItem(
                    id = "cal_default",
                    name = "默认日历",
                    color = "#3B82F6",
                    calendar_type = CalendarBookType.NORMAL.rawValue,
                    is_default = 1,
                    is_visible = 1
                )
            )
        }
        return raw
    }

    fun occursOn(ev: CalendarEventItem, dayKey: String, date: LocalDate): Boolean {
        val sKey = DateHelper.datePart(ev.start_at)
        val eKey = DateHelper.datePart(ev.end_at).ifEmpty { sKey }
        if (sKey.isEmpty()) return false

        val sTime = if (ev.is_all_day) "" else DateHelper.timePart(ev.start_at)
        val eTime = if (ev.is_all_day) "" else DateHelper.timePart(ev.end_at)
        val repType = ev.repeatRule?.type?.takeIf { it.isNotEmpty() && it != "none" }

        if (repType == null) {
            val crossesMidnightTimed = !ev.is_all_day && sTime.isNotEmpty() && eTime.isNotEmpty() && eTime < sTime
            if (crossesMidnightTimed) return dayKey == sKey
            return dayKey >= sKey && dayKey <= eKey
        }

        val untilRaw = ev.repeatRule?.until
        if (!untilRaw.isNullOrBlank() && untilRaw.length >= 10) {
            if (dayKey > untilRaw.substring(0, 10)) return false
        }

        if (dayKey == sKey) return true
        if (dayKey < sKey) return false
        val sDate = DateHelper.parseYmd(sKey) ?: return false

        return when (repType) {
            "daily" -> true
            "workday" -> date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY
            "weekly" -> date.dayOfWeek == sDate.dayOfWeek
            "monthly" -> date.dayOfMonth == sDate.dayOfMonth
            "yearly" -> date.monthValue == sDate.monthValue && date.dayOfMonth == sDate.dayOfMonth
            else -> false
        }
    }

    fun eventsOn(date: LocalDate, calendars: List<CalendarBookItem>?, events: List<CalendarEventItem>?): List<CalendarEventItem> {
        val vis = activeCalendars(calendars).filter { it.is_visible != 0 }.map { it.id }.toSet()
        val dayKey = DateHelper.formatYmd(date)
        val matched = (events ?: emptyList()).filter { vis.contains(it.calendar_id) && occursOn(it, dayKey, date) }
        val allDay = matched.filter { it.is_all_day || DateHelper.timePart(it.start_at).isEmpty() }
        val timed = matched.filter { !it.is_all_day && DateHelper.timePart(it.start_at).isNotEmpty() }
            .sortedBy { DateHelper.timePart(it.start_at) }
        return allDay + timed
    }

    fun timeRangeText(ev: CalendarEventItem): String {
        if (ev.is_all_day) return "全天"
        val s = DateHelper.timePart(ev.start_at)
        val e = DateHelper.timePart(ev.end_at)
        if (s.isEmpty()) return "全天"
        if (e.isEmpty()) return s
        if (e < s) return "$s – 次日 $e"
        return "$s – $e"
    }

    fun liveState(ev: CalendarEventItem, dayKey: String, now: LocalDateTime = LocalDateTime.now()): EventLiveState {
        if (ev.is_all_day) return EventLiveState.ALL_DAY
        val s = DateHelper.timePart(ev.start_at)
        if (s.isEmpty()) return EventLiveState.ALL_DAY
        val today = DateHelper.formatYmd(now.toLocalDate())
        if (dayKey < today) return EventLiveState.PAST
        if (dayKey > today) return EventLiveState.UPCOMING

        val nowHm = String.format("%02d:%02d", now.hour, now.minute)
        val e = DateHelper.timePart(ev.end_at)
        if (e.isNotEmpty()) {
            if (e < s) return if (nowHm >= s) EventLiveState.ONGOING else EventLiveState.UPCOMING
            if (nowHm < s) return EventLiveState.UPCOMING
            if (nowHm < e) return EventLiveState.ONGOING
            return EventLiveState.PAST
        }
        return if (nowHm < s) EventLiveState.UPCOMING else EventLiveState.PAST
    }

    fun filterVisibleTodayEvents(
        events: List<CalendarEventItem>,
        todayKey: String,
        now: LocalDateTime = LocalDateTime.now(),
        showCompleted: Boolean
    ): List<CalendarEventItem> {
        if (showCompleted) return events
        return events.filter { liveState(it, todayKey, now) != EventLiveState.PAST }
    }

    /**
     * Partitions a single day's events based on calendar book type (`calendar_type`):
     * 1. [pinnedSpecial]: ONLY events from `holiday` or `special` calendars (pinned in top special-date banner)
     * 2. [pastNormal]: ended timed events from `normal` calendars (grayed-out above [firstActiveIndex])
     * 3. [activeNormal]: all-day events from `normal` calendars + ongoing/upcoming timed events from `normal` calendars
     *    (viewport auto-scrolls to [firstActiveIndex] so past normal items remain scrollable above)
     */
    data class DaySchedulePartition(
        val pinnedSpecial: List<CalendarEventItem>,
        val pastNormal: List<CalendarEventItem>,
        val activeNormal: List<CalendarEventItem>
    ) {
        val orderedNormal: List<CalendarEventItem> get() = pastNormal + activeNormal
        val firstActiveIndex: Int get() = if (activeNormal.isNotEmpty()) pastNormal.size else 0
    }

    fun partitionDaySchedule(
        day: LocalDate,
        events: List<CalendarEventItem>,
        calendars: List<CalendarBookItem>? = null,
        calMap: Map<String, CalendarBookItem>? = null,
        now: LocalDateTime = LocalDateTime.now()
    ): DaySchedulePartition {
        val dayKey = DateHelper.formatYmd(day)
        val resolvedCalMap = calMap ?: activeCalendars(calendars).associateBy { it.id }

        val pinnedSpecial = mutableListOf<CalendarEventItem>()
        val normalAllDay = mutableListOf<CalendarEventItem>()
        val normalTimed = mutableListOf<CalendarEventItem>()

        for (ev in events) {
            val book = resolvedCalMap[ev.calendar_id]
            if (book?.isPinnedSpecial == true) {
                pinnedSpecial.add(ev)
            } else if (ev.is_all_day || DateHelper.timePart(ev.start_at).isEmpty()) {
                normalAllDay.add(ev)
            } else {
                normalTimed.add(ev)
            }
        }

        val sortedSpecial = pinnedSpecial.sortedWith(
            compareBy<CalendarEventItem> {
                if (it.is_all_day || DateHelper.timePart(it.start_at).isEmpty()) "" else DateHelper.timePart(it.start_at)
            }.thenBy { it.title }
        )
        val sortedTimed = normalTimed.sortedBy { DateHelper.timePart(it.start_at) }
        val pastNormal = sortedTimed.filter { liveState(it, dayKey, now) == EventLiveState.PAST }
        val activeTimed = sortedTimed.filter { liveState(it, dayKey, now) != EventLiveState.PAST }
        val activeNormal = normalAllDay + activeTimed

        return DaySchedulePartition(
            pinnedSpecial = sortedSpecial,
            pastNormal = pastNormal,
            activeNormal = activeNormal
        )
    }

    /**
     * Positioned timed slice for a single day's vertical timeline (cross-midnight aware,
     * true-overlap side-by-side column packing, and strict anti-overlap height capping).
     */
    data class PositionedTimelineSlice(
        val key: String,
        val event: CalendarEventItem,
        val startMin: Int,
        val endMin: Int,
        val timeLabel: String,
        val colIndex: Int,
        val colCount: Int,
        val topDp: Float,
        val heightDp: Float
    )

    private data class RawSlice(
        val key: String,
        val event: CalendarEventItem,
        val startMin: Int,
        val endMin: Int,
        val timeLabel: String
    )

    fun buildTimelineLayout(
        day: LocalDate,
        calendars: List<CalendarBookItem>?,
        events: List<CalendarEventItem>?,
        hourHeightDp: Float,
        topOffsetDp: Float = 0f,
        gapDp: Float = 2f,
        minReadableDp: Float = 20f
    ): List<PositionedTimelineSlice> {
        val vis = activeCalendars(calendars).filter { it.is_visible != 0 }.map { it.id }.toSet()
        val dayKey = DateHelper.formatYmd(day)
        val prevDay = day.minusDays(1)
        val prevKey = DateHelper.formatYmd(prevDay)
        val rawSlices = mutableListOf<RawSlice>()

        for (ev in (events ?: emptyList())) {
            if (!vis.contains(ev.calendar_id)) continue
            if (ev.is_all_day) continue
            val st = DateHelper.timePart(ev.start_at)
            if (st.isEmpty()) continue
            val et = DateHelper.timePart(ev.end_at)
            val sMin = DateHelper.parseHmToMinutes(st) ?: continue
            val parsedEnd = if (et.isNotEmpty()) DateHelper.parseHmToMinutes(et) else null
            val crossesMidnight = parsedEnd != null && parsedEnd < sMin

            // Morning continuation slice (00:00 -> et) from yesterday's cross-midnight event
            if (crossesMidnight && parsedEnd > 0 && occursOn(ev, prevKey, prevDay)) {
                rawSlices.add(
                    RawSlice(
                        key = "${ev.id}_cont_$dayKey",
                        event = ev,
                        startMin = 0,
                        endMin = parsedEnd,
                        timeLabel = "00:00 – $et"
                    )
                )
            }

            // Primary slice starting on this day
            if (occursOn(ev, dayKey, day)) {
                if (crossesMidnight) {
                    rawSlices.add(
                        RawSlice(
                            key = "${ev.id}_main_$dayKey",
                            event = ev,
                            startMin = sMin,
                            endMin = 24 * 60,
                            timeLabel = "$st – 次日 $et"
                        )
                    )
                } else {
                    val finalEnd = if (parsedEnd != null && parsedEnd > sMin) parsedEnd else minOf(24 * 60, sMin + 30)
                    rawSlices.add(
                        RawSlice(
                            key = "${ev.id}_main_$dayKey",
                            event = ev,
                            startMin = sMin,
                            endMin = finalEnd,
                            timeLabel = if (et.isNotEmpty() && finalEnd > sMin) "$st – $et" else st
                        )
                    )
                }
            }
        }

        if (rawSlices.isEmpty()) return emptyList()

        val sorted = rawSlices.sortedWith(compareBy<RawSlice> { it.startMin }.thenByDescending { it.endMin })

        // Partition into connected true-overlap clusters (adjacent end == start is NOT overlapping!)
        val clusters = mutableListOf<MutableList<RawSlice>>()
        var curCluster = mutableListOf<RawSlice>()
        var curClusterMaxEnd = -1
        for (sl in sorted) {
            if (curCluster.isEmpty()) {
                curCluster.add(sl)
                curClusterMaxEnd = sl.endMin
            } else if (sl.startMin < curClusterMaxEnd) {
                curCluster.add(sl)
                if (sl.endMin > curClusterMaxEnd) curClusterMaxEnd = sl.endMin
            } else {
                clusters.add(curCluster)
                curCluster = mutableListOf(sl)
                curClusterMaxEnd = sl.endMin
            }
        }
        if (curCluster.isNotEmpty()) clusters.add(curCluster)

        // Assign lane columns inside each overlap cluster
        data class Laned(val slice: RawSlice, val colIndex: Int, val colCount: Int)
        val lanedAll = mutableListOf<Laned>()
        for (cluster in clusters) {
            val laneEnds = mutableListOf<Int>()
            val assigned = mutableListOf<Pair<RawSlice, Int>>()
            for (sl in cluster) {
                var col = laneEnds.indexOfFirst { it <= sl.startMin }
                if (col == -1) {
                    col = laneEnds.size
                    laneEnds.add(sl.endMin)
                } else {
                    laneEnds[col] = sl.endMin
                }
                assigned.add(sl to col)
            }
            val totalCols = laneEnds.size.coerceAtLeast(1)
            for ((sl, col) in assigned) {
                lanedAll.add(Laned(sl, col, totalCols))
            }
        }

        // Strict anti-overlap height calculation: never extend into any subsequent slice in the same lane or full-width boundary
        return lanedAll.mapIndexed { idx, item ->
            val sl = item.slice
            val top = (sl.startMin / 60f) * hourHeightDp + topOffsetDp
            val rawSlotH = ((sl.endMin - sl.startMin) / 60f) * hourHeightDp

            // Find the earliest subsequent event that shares horizontal space (same col or crossing cluster boundary)
            var nextStartMin: Int? = null
            for (j in (idx + 1) until lanedAll.size) {
                val other = lanedAll[j]
                if (other.slice.startMin < sl.endMin) continue
                val sharesHorizontalSpace = other.colCount == 1 || item.colCount == 1 || other.colIndex == item.colIndex
                if (sharesHorizontalSpace) {
                    nextStartMin = other.slice.startMin
                    break
                }
            }

            val maxAllowedBeforeNext = nextStartMin?.let {
                ((it - sl.startMin) / 60f) * hourHeightDp - gapDp
            } ?: Float.POSITIVE_INFINITY

            val targetH = maxOf(minOf(minReadableDp, maxAllowedBeforeNext), rawSlotH - gapDp)
                .coerceAtMost(maxAllowedBeforeNext)
                .coerceAtLeast(10f)

            PositionedTimelineSlice(
                key = sl.key,
                event = sl.event,
                startMin = sl.startMin,
                endMin = sl.endMin,
                timeLabel = sl.timeLabel,
                colIndex = item.colIndex,
                colCount = item.colCount,
                topDp = top,
                heightDp = targetH
            )
        }
    }
}

sealed interface TaskTimeKind {
    data class DateAndTime(val dateKey: String, val hm: String) : TaskTimeKind
    data class DateOnly(val dateKey: String) : TaskTimeKind
    data object NoDeadline : TaskTimeKind
}

data class TodayTaskSlot(
    val timeLabel: String,
    val sortMinutes: Int,
    val subOrder: Int,
    val isExpired: Boolean,
    val expiredDetail: String?,
    val isNoDeadline: Boolean
)

data class TaskListBadge(val text: String, val isExpired: Boolean, val isNoDeadline: Boolean)

object TaskTimeHelper {
    fun classify(task: TaskItem): TaskTimeKind {
        val raw = task.due_date ?: task.start_date
        val dKey = DateHelper.datePart(raw)
        if (dKey.isEmpty()) return TaskTimeKind.NoDeadline
        if (!task.is_all_day) {
            val hm = DateHelper.timePart(task.start_date ?: task.due_date)
            if (hm.isNotEmpty()) return TaskTimeKind.DateAndTime(dKey, hm)
        }
        return TaskTimeKind.DateOnly(dKey)
    }

    fun isExpired(task: TaskItem, now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (task.status != "todo") return false
        val todayKey = DateHelper.formatYmd(now.toLocalDate())
        return when (val kind = classify(task)) {
            TaskTimeKind.NoDeadline -> false
            is TaskTimeKind.DateOnly -> kind.dateKey < todayKey
            is TaskTimeKind.DateAndTime -> {
                if (kind.dateKey < todayKey) true
                else if (kind.dateKey > todayKey) false
                else {
                    val nowHm = String.format("%02d:%02d", now.hour, now.minute)
                    nowHm > kind.hm
                }
            }
        }
    }

    fun appearsInToday(task: TaskItem, now: LocalDateTime = LocalDateTime.now()): Boolean {
        val todayKey = DateHelper.formatYmd(now.toLocalDate())
        return if (task.status == "todo") {
            when (val kind = classify(task)) {
                TaskTimeKind.NoDeadline -> true
                is TaskTimeKind.DateOnly -> kind.dateKey <= todayKey
                is TaskTimeKind.DateAndTime -> kind.dateKey <= todayKey
            }
        } else {
            val compDay = DateHelper.datePart(task.completed_at)
            if (compDay == todayKey) return true
            when (val kind = classify(task)) {
                TaskTimeKind.NoDeadline -> false
                is TaskTimeKind.DateOnly -> kind.dateKey == todayKey
                is TaskTimeKind.DateAndTime -> kind.dateKey == todayKey
            }
        }
    }

    fun todaySlot(task: TaskItem, now: LocalDateTime = LocalDateTime.now()): TodayTaskSlot {
        val todayDate = now.toLocalDate()
        val todayKey = DateHelper.formatYmd(todayDate)
        return when (val kind = classify(task)) {
            is TaskTimeKind.DateAndTime -> {
                if (kind.dateKey == todayKey) {
                    val mins = DateHelper.parseHmToMinutes(kind.hm) ?: 1439
                    TodayTaskSlot(kind.hm, mins, 0, isExpired(task, now), null, false)
                } else {
                    TodayTaskSlot(
                        "24:00前", 1440, 0, task.status == "todo",
                        "原定 ${DateHelper.friendlyDay(kind.dateKey, todayDate)} ${kind.hm}", false
                    )
                }
            }
            is TaskTimeKind.DateOnly -> {
                if (kind.dateKey < todayKey) {
                    TodayTaskSlot(
                        "24:00前", 1440, 0, task.status == "todo",
                        "原定 ${DateHelper.friendlyDay(kind.dateKey, todayDate)}", false
                    )
                } else {
                    TodayTaskSlot("24:00前", 1440, 1, false, null, false)
                }
            }
            TaskTimeKind.NoDeadline -> TodayTaskSlot("24:00前", 1440, 2, false, null, true)
        }
    }

    fun listBadge(task: TaskItem, now: LocalDateTime = LocalDateTime.now()): TaskListBadge {
        val exp = isExpired(task, now)
        val todayDate = now.toLocalDate()
        return when (val kind = classify(task)) {
            TaskTimeKind.NoDeadline -> TaskListBadge("无截止日期", false, true)
            is TaskTimeKind.DateOnly -> TaskListBadge("${DateHelper.friendlyDay(kind.dateKey, todayDate)} 24:00前", exp, false)
            is TaskTimeKind.DateAndTime -> TaskListBadge("${DateHelper.friendlyDay(kind.dateKey, todayDate)} ${kind.hm}", exp, false)
        }
    }
}

object ScheduleReminderPlanner {
    fun computeUpcomingReminders(
        snapshot: BootstrapResponse,
        nowMillis: Long = System.currentTimeMillis(),
        horizonDays: Int = 7,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<PlannedScheduleReminder> {
        val prefs = snapshot.preferences
        if (!prefs.effectiveNotifyEnabled) return emptyList()

        val playSound = prefs.effectiveNotifySound
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val startOfToday = nowZoned.toLocalDate()

        val visibleCalIds = CalendarEventHelper.activeCalendars(snapshot.calendars)
            .filter { it.is_visible != 0 }
            .map { it.id }
            .toSet()

        val timedEvents = snapshot.calendarEvents.filter { !it.is_all_day && visibleCalIds.contains(it.calendar_id) }
        val results = mutableListOf<PlannedScheduleReminder>()

        for (dayOffset in 0..maxOf(1, horizonDays)) {
            val dayDate = startOfToday.plusDays(dayOffset.toLong())
            val dayKey = DateHelper.formatYmd(dayDate)
            val dayCompact = dayKey.replace("-", "")

            for (ev in timedEvents) {
                if (!CalendarEventHelper.occursOn(ev, dayKey, dayDate)) continue
                val sTime = DateHelper.timePart(ev.start_at)
                val totalMins = DateHelper.parseHmToMinutes(sTime) ?: continue
                val occStart = dayDate.atTime(LocalTime.of(totalMins / 60, totalMins % 60))
                val occMillis = occStart.atZone(zoneId).toInstant().toEpochMilli()

                val offsets = ev.resolvedReminderOffsets(prefs)
                if (offsets.isEmpty()) continue

                val rangeStr = CalendarEventHelper.timeRangeText(ev)
                val locTrim = ev.location.trim()
                val locSuffix = if (locTrim.isEmpty()) "" else " · $locTrim"
                val hmCompact = sTime.replace(":", "")

                for (offset in offsets) {
                    val fireAtMillis = occMillis - offset * 60_000L
                    if (fireAtMillis < nowMillis - 30_000L) continue

                    val reqId = "lp.evt.${ev.id}.${dayCompact}T${hmCompact}.m$offset"
                    val notesTrim = ev.notes.trim()
                    val title: String
                    val subtitle: String
                    val body: String

                    if (offset == 0) {
                        title = "🔔 现在开始：${ev.title}"
                        subtitle = "$rangeStr · 时间到了$locSuffix"
                        body = notesTrim.ifEmpty { "规定时间已到，请按计划开始执行日程" }
                    } else {
                        title = "⏰ $offset 分钟后开始：${ev.title}"
                        subtitle = "$rangeStr$locSuffix"
                        body = notesTrim.ifEmpty { "将于 $sTime 准时开始，请提前做好准备" }
                    }

                    results.add(
                        PlannedScheduleReminder(
                            id = reqId,
                            entityKind = "event",
                            entityId = ev.id,
                            eventTitle = ev.title,
                            title = title,
                            subtitle = subtitle,
                            body = body,
                            fireAtMillis = fireAtMillis,
                            offsetMinutes = offset,
                            playSound = playSound
                        )
                    )
                }
            }

            if (prefs.effectiveTaskNotifyEnabled) {
                val defaultOffsets = prefs.effectiveNotifyMode.offsets(prefs.effectiveLeadMinutes)
                if (defaultOffsets.isNotEmpty()) {
                    for (task in snapshot.tasks) {
                        if (task.status != "todo" || task.is_all_day) continue
                        val rawDt = task.start_date ?: task.due_date
                        if (DateHelper.datePart(rawDt) != dayKey) continue
                        val sTime = DateHelper.timePart(rawDt)
                        val totalMins = DateHelper.parseHmToMinutes(sTime) ?: continue
                        val occStart = dayDate.atTime(LocalTime.of(totalMins / 60, totalMins % 60))
                        val occMillis = occStart.atZone(zoneId).toInstant().toEpochMilli()
                        val hmCompact = sTime.replace(":", "")

                        for (offset in defaultOffsets) {
                            val fireAtMillis = occMillis - offset * 60_000L
                            if (fireAtMillis < nowMillis - 30_000L) continue

                            val reqId = "lp.tsk.${task.id}.${dayCompact}T${hmCompact}.m$offset"
                            val title = if (offset == 0) "🔔 待办到点：${task.title}" else "⏰ $offset 分钟后待办：${task.title}"
                            val subtitle = if (offset == 0) "$sTime · 时间到了" else "预计 $sTime"
                            val body = task.content.trim().take(120).ifEmpty { "来自 LaPlace List 待办提醒" }
                            results.add(
                                PlannedScheduleReminder(
                                    id = reqId,
                                    entityKind = "task",
                                    entityId = task.id,
                                    eventTitle = task.title,
                                    title = title,
                                    subtitle = subtitle,
                                    body = body,
                                    fireAtMillis = fireAtMillis,
                                    offsetMinutes = offset,
                                    playSound = playSound
                                )
                            )
                        }
                    }
                }
            }
        }

        return results.sortedBy { it.fireAtMillis }
    }
}

enum class CalendarScrollAction {
    NONE,
    EXPAND,
    COLLAPSE
}

/**
 * Pure Kotlin gesture physics state machine for bidirectional Calendar expand/collapse
 * driven by nested-scroll deltas (`consumedY`, `availableY`, `isUserInput`, `nowMs`).
 *
 * Rules:
 * 1. Never triggers on inertial fling or programmatic scroll (`!isUserInput`).
 * 2. Expanded -> Collapsed: accumulates upward finger push (`totalDeltaY = consumedY + availableY < 0`,
 *    so even short or empty lists collapse smoothly) until [collapseThresholdPx] (`56.dp`).
 * 3. Collapsed -> Expanded: never triggers while list still scrolls backward (`availableY <= 0`);
 *    only accumulates top overscroll (`availableY > 0`).
 *    - Started at top (`consumedUpInGesturePx < topStartTolerancePx`, `16.dp`): triggers at [directExpandThresholdPx] (`56.dp`).
 *    - Scrolled continuously from below to top (`consumedUpInGesturePx >= topStartTolerancePx`):
 *      requires deliberate [continuousExpandThresholdPx] (`104.dp`) overscroll.
 * 4. Every state change engages a single-gesture lock + [cooldownMs] (`450ms`) lock to prevent oscillation.
 */
class CalendarScrollExpandStateMachine(
    private val collapseThresholdPx: Float,
    private val directExpandThresholdPx: Float,
    private val continuousExpandThresholdPx: Float,
    private val topStartTolerancePx: Float,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    companion object {
        const val COLLAPSE_THRESHOLD_DP = 56f
        const val DIRECT_EXPAND_THRESHOLD_DP = 56f
        const val CONTINUOUS_EXPAND_THRESHOLD_DP = 104f
        const val TOP_START_TOLERANCE_DP = 16f
        const val DEFAULT_COOLDOWN_MS = 450L
    }

    private var collapseDragPx: Float = 0f
    private var consumedUpInGesturePx: Float = 0f
    private var expandOverscrollPx: Float = 0f
    private var gestureLocked: Boolean = false
    private var lastToggleTimeMs: Long = Long.MIN_VALUE

    /** Current downward top-overscroll progress in `[0f, 1f]` for lightweight drag-handle visual feedback. */
    var expandPullProgress: Float = 0f
        private set

    fun onPostScroll(
        consumedY: Float,
        availableY: Float,
        isUserInput: Boolean,
        isExpanded: Boolean,
        nowMs: Long
    ): CalendarScrollAction {
        if (!isUserInput) return CalendarScrollAction.NONE

        if (gestureLocked || isInCooldown(nowMs)) {
            expandPullProgress = 0f
            return CalendarScrollAction.NONE
        }

        val totalDeltaY = consumedY + availableY

        if (isExpanded) {
            expandOverscrollPx = 0f
            expandPullProgress = 0f
            consumedUpInGesturePx = 0f

            if (totalDeltaY < 0f) {
                collapseDragPx += -totalDeltaY
                if (collapseDragPx >= collapseThresholdPx) {
                    triggerToggle(nowMs)
                    return CalendarScrollAction.COLLAPSE
                }
            } else if (totalDeltaY > 0f) {
                collapseDragPx = (collapseDragPx - totalDeltaY).coerceAtLeast(0f)
            }
            return CalendarScrollAction.NONE
        } else {
            collapseDragPx = 0f

            if (consumedY > 0f) {
                consumedUpInGesturePx += consumedY
            }

            val threshold = activeExpandThresholdPx()
            if (availableY > 0f) {
                expandOverscrollPx += availableY
                expandPullProgress = (expandOverscrollPx / threshold).coerceIn(0f, 1f)
                if (expandOverscrollPx >= threshold) {
                    triggerToggle(nowMs)
                    return CalendarScrollAction.EXPAND
                }
            } else if (totalDeltaY < 0f) {
                expandOverscrollPx = (expandOverscrollPx + totalDeltaY).coerceAtLeast(0f)
                expandPullProgress = (expandOverscrollPx / threshold).coerceIn(0f, 1f)
            }
            return CalendarScrollAction.NONE
        }
    }

    fun onGestureEnd() {
        collapseDragPx = 0f
        consumedUpInGesturePx = 0f
        expandOverscrollPx = 0f
        expandPullProgress = 0f
        gestureLocked = false
    }

    fun onExternalToggle(nowMs: Long) {
        collapseDragPx = 0f
        consumedUpInGesturePx = 0f
        expandOverscrollPx = 0f
        expandPullProgress = 0f
        gestureLocked = false
        lastToggleTimeMs = nowMs
    }

    private fun isInCooldown(nowMs: Long): Boolean {
        return lastToggleTimeMs != Long.MIN_VALUE && (nowMs - lastToggleTimeMs) < cooldownMs
    }

    private fun activeExpandThresholdPx(): Float {
        return if (consumedUpInGesturePx < topStartTolerancePx) {
            directExpandThresholdPx
        } else {
            continuousExpandThresholdPx
        }
    }

    private fun triggerToggle(nowMs: Long) {
        collapseDragPx = 0f
        consumedUpInGesturePx = 0f
        expandOverscrollPx = 0f
        expandPullProgress = 0f
        gestureLocked = true
        lastToggleTimeMs = nowMs
    }
}
