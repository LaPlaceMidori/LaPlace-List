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
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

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

    /** Pure-Kotlin Chinese Lunar day label (1900–2100) with guarded Android ICU fallback. */
    fun chineseLunarDay(date: LocalDate): String {
        return ChineseCalendarHelper.dayInfo(date)?.lunarDayText ?: ""
    }

    /** Rich Chinese Lunar + 24 Solar Terms + Traditional/Public Festival info for [date]. */
    fun chineseCalendarDayInfo(date: LocalDate): ChineseCalendarDayInfo? {
        return ChineseCalendarHelper.dayInfo(date)
    }
}

enum class DaySubLabelKind {
    NONE,
    LUNAR,
    SOLAR_TERM,
    FESTIVAL,
    SPECIAL_EVENT
}

enum class DayHolidayBadge {
    NONE,
    REST,
    WORK
}

data class ChineseCalendarDayInfo(
    val lunarYear: Int,
    val lunarMonth: Int,
    val lunarDay: Int,
    val isLeapMonth: Boolean,
    val lunarMonthLength: Int,
    val lunarDayText: String,
    val lunarFullMonthDayText: String,
    val ganZhiYear: String,
    val solarTerm: String?,
    val festival: String?
) {
    /** Priority cell label: Festival > 24 Solar Term > Lunar day / month-start. */
    val cellLabel: String
        get() = festival ?: solarTerm ?: lunarDayText

    val isHighlightedLabel: Boolean
        get() = festival != null || solarTerm != null
}

data class DayCellSubLabel(
    val text: String,
    val kind: DaySubLabelKind,
    val holidayBadge: DayHolidayBadge = DayHolidayBadge.NONE
) {
    val isAccent: Boolean
        get() = kind == DaySubLabelKind.SPECIAL_EVENT ||
            kind == DaySubLabelKind.FESTIVAL ||
            kind == DaySubLabelKind.SOLAR_TERM
}

/**
 * Pure-Kotlin Chinese Lunar Calendar (1900–2100), astronomical 24 Solar Terms (CST / UTC+8),
 * traditional & public festivals, and calendar-cell sub-label resolver.
 * Works identically on Android runtime and JVM unit tests with zero ICU allocation overhead.
 */
object ChineseCalendarHelper {
    private val LUNAR_BASE_DATE: LocalDate = LocalDate.of(1900, 1, 31)
    private const val MIN_LUNAR_YEAR = 1900
    private const val MAX_LUNAR_YEAR = 2100

    // Compressed 20-bit lunar calendar table (1900–2100, Purple Mountain / HK Observatory).
    // Bits 0..3: leap month (1..12, 0 if none); Bits 4..15: months 12..1 (1=30d, 0=29d); Bit 16: leap month (1=30d, 0=29d).
    private val LUNAR_INFO: IntArray = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900-1909
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, // 1910-1919
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, // 1920-1929
        0x06566, 0x0d4a0, 0x0ea50, 0x16a95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, // 1930-1939
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, // 1940-1949
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, // 1950-1959
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, // 1960-1969
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, // 1970-1979
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, // 1980-1989
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0, // 1990-1999
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, // 2000-2009
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, // 2010-2019
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, // 2020-2029
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, // 2030-2039
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, // 2040-2049
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0, // 2050-2059
        0x092e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, // 2060-2069
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, // 2070-2079
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160, // 2080-2089
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252, // 2090-2099
        0x0d520                                                                                   // 2100
    )

    private val CN_MONTHS = arrayOf(
        "", "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "十一月", "腊月"
    )
    private val CN_LEAP_MONTHS = arrayOf(
        "", "闰正月", "闰二月", "闰三月", "闰四月", "闰五月", "闰六月",
        "闰七月", "闰八月", "闰九月", "闰十月", "闰冬月", "闰腊月"
    )
    private val CN_DAYS = arrayOf(
        "", "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    )
    private val HEAVENLY_STEMS = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")
    private val EARTHLY_BRANCHES = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
    private val ZODIAC_ANIMALS = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")

    // Indexed by floor(apparentSolarLongitudeDeg / 15) starting from Vernal Equinox (0° = 春分)
    private val SOLAR_TERMS = arrayOf(
        "春分", "清明", "谷雨", "立夏", "小满", "芒种",
        "夏至", "小暑", "大暑", "立秋", "处暑", "白露",
        "秋分", "寒露", "霜降", "立冬", "小雪", "大雪",
        "冬至", "小寒", "大寒", "立春", "雨水", "惊蛰"
    )

    private val BRACKET_SUFFIX_REGEX = Regex("[（(][^）)]*[）)]")
    private val LEADING_YEAR_REGEX = Regex("^\\d{4}年\\s*")
    private val PURE_MARKER_TITLES = setOf("休", "放假", "班", "补班", "调休", "上班", "假期")

    private fun leapMonthOfYear(year: Int): Int = LUNAR_INFO[year - MIN_LUNAR_YEAR] and 0xf

    private fun leapMonthDays(year: Int): Int {
        if (leapMonthOfYear(year) == 0) return 0
        return if ((LUNAR_INFO[year - MIN_LUNAR_YEAR] and 0x10000) != 0) 30 else 29
    }

    private fun monthDays(year: Int, month: Int): Int {
        return if ((LUNAR_INFO[year - MIN_LUNAR_YEAR] and (0x10000 shr month)) != 0) 30 else 29
    }

    private fun lunarYearDays(year: Int): Int {
        var sum = 348
        val info = LUNAR_INFO[year - MIN_LUNAR_YEAR]
        var mask = 0x8000
        while (mask > 0x8) {
            if ((info and mask) != 0) sum += 1
            mask = mask shr 1
        }
        return sum + leapMonthDays(year)
    }

    fun ganZhiYear(lunarYear: Int): String {
        val stemIdx = (((lunarYear - 4) % 10) + 10) % 10
        val branchIdx = (((lunarYear - 4) % 12) + 12) % 12
        return "${HEAVENLY_STEMS[stemIdx]}${EARTHLY_BRANCHES[branchIdx]}${ZODIAC_ANIMALS[branchIdx]}年"
    }

    /**
     * Computes the 24 Solar Term occurring on [date] in China Standard Time (UTC+8)
     * using Meeus apparent solar ecliptic longitude (accuracy ~0.01°).
     */
    fun solarTerm(date: LocalDate): String? {
        // 00:00 CST = -8h UTC; +69s Delta-T approximation keeps boundary transitions accurate across 1900-2100.
        val dtDays = 69.0 / 86400.0
        val jd0 = julianDayUtc(date.year, date.monthValue, date.dayOfMonth, -8.0) + dtDays
        val jd1 = jd0 + 1.0
        val lon0 = apparentSolarLongitudeDeg(jd0)
        val lon1 = apparentSolarLongitudeDeg(jd1)
        val idx0 = floor(lon0 / 15.0).toInt()
        val idx1 = floor(lon1 / 15.0).toInt()
        return if (idx0 != idx1) SOLAR_TERMS[((idx1 % 24) + 24) % 24] else null
    }

    private fun julianDayUtc(year: Int, month: Int, day: Int, hourUtc: Double): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = y / 100
        val b = 2 - a + (a / 4)
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + day + (hourUtc / 24.0) + b - 1524.5
    }

    private fun apparentSolarLongitudeDeg(jd: Double): Double {
        val t = (jd - 2451545.0) / 36525.0
        val l0 = normalizeDeg(280.46646 + t * (36000.76983 + 0.0003032 * t))
        val mDeg = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val mRad = mDeg * (PI / 180.0)
        val c = (1.914602 - t * (0.004817 + 0.000014 * t)) * sin(mRad) +
            (0.019993 - 0.000101 * t) * sin(2.0 * mRad) +
            0.000289 * sin(3.0 * mRad)
        val trueLon = l0 + c
        val omegaRad = (125.04 - 1934.136 * t) * (PI / 180.0)
        return normalizeDeg(trueLon - 0.00569 - 0.00478 * sin(omegaRad))
    }

    private fun normalizeDeg(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    private fun lunarFestival(month: Int, day: Int, isLeapMonth: Boolean, monthLen: Int): String? {
        if (isLeapMonth) return null
        if (month == 12 && day == monthLen) return "除夕"
        return when (month * 100 + day) {
            101 -> "春节"
            115 -> "元宵节"
            202 -> "龙抬头"
            505 -> "端午节"
            707 -> "七夕"
            715 -> "中元节"
            815 -> "中秋节"
            909 -> "重阳节"
            1208 -> "腊八节"
            1223 -> "小年"
            else -> null
        }
    }

    private fun solarFestival(date: LocalDate): String? {
        val m = date.monthValue
        val d = date.dayOfMonth
        when (m * 100 + d) {
            101 -> return "元旦"
            214 -> return "情人节"
            308 -> return "妇女节"
            312 -> return "植树节"
            501 -> return "劳动节"
            504 -> return "青年节"
            601 -> return "儿童节"
            701 -> return "建党节"
            801 -> return "建军节"
            910 -> return "教师节"
            1001 -> return "国庆节"
            1213 -> return "公祭日"
            1224 -> return "平安夜"
            1225 -> return "圣诞节"
        }
        // 2nd Sunday of May -> 母亲节; 3rd Sunday of June -> 父亲节
        if (m == 5 && date.dayOfWeek == DayOfWeek.SUNDAY && d in 8..14) return "母亲节"
        if (m == 6 && date.dayOfWeek == DayOfWeek.SUNDAY && d in 15..21) return "父亲节"
        return null
    }

    fun dayInfo(date: LocalDate): ChineseCalendarDayInfo? {
        val offsetLong = ChronoUnit.DAYS.between(LUNAR_BASE_DATE, date)
        if (offsetLong < 0L) return fallbackAndroidIcuInfo(date)

        var offset = offsetLong.toInt()
        var lunarYear = MIN_LUNAR_YEAR
        while (lunarYear <= MAX_LUNAR_YEAR) {
            val yDays = lunarYearDays(lunarYear)
            if (offset < yDays) break
            offset -= yDays
            lunarYear += 1
        }
        if (lunarYear > MAX_LUNAR_YEAR) return fallbackAndroidIcuInfo(date)

        val leapMonth = leapMonthOfYear(lunarYear)
        var lunarMonth = 1
        var isLeap = false
        var monthLen = 29
        var found = false
        for (m in 1..12) {
            val md = monthDays(lunarYear, m)
            if (offset < md) {
                lunarMonth = m
                isLeap = false
                monthLen = md
                found = true
                break
            }
            offset -= md
            if (leapMonth == m) {
                val ld = leapMonthDays(lunarYear)
                if (offset < ld) {
                    lunarMonth = m
                    isLeap = true
                    monthLen = ld
                    found = true
                    break
                }
                offset -= ld
            }
        }
        if (!found) return fallbackAndroidIcuInfo(date)

        val lunarDay = offset + 1
        val monthLabel = if (isLeap) CN_LEAP_MONTHS[lunarMonth] else CN_MONTHS[lunarMonth]
        val dayLabel = if (lunarDay in 1 until CN_DAYS.size) CN_DAYS[lunarDay] else ""
        val cellDayText = if (lunarDay == 1) monthLabel else dayLabel
        val fullMonthDayText = "$monthLabel$dayLabel"
        val term = solarTerm(date)
        val fest = lunarFestival(lunarMonth, lunarDay, isLeap, monthLen) ?: solarFestival(date)

        return ChineseCalendarDayInfo(
            lunarYear = lunarYear,
            lunarMonth = lunarMonth,
            lunarDay = lunarDay,
            isLeapMonth = isLeap,
            lunarMonthLength = monthLen,
            lunarDayText = cellDayText,
            lunarFullMonthDayText = fullMonthDayText,
            ganZhiYear = ganZhiYear(lunarYear),
            solarTerm = term,
            festival = fest
        )
    }

    private fun fallbackAndroidIcuInfo(date: LocalDate): ChineseCalendarDayInfo? {
        return runCatching {
            val cal = android.icu.util.ChineseCalendar()
            cal.time = Date.from(date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant())
            val month = (cal.get(android.icu.util.Calendar.MONTH) + 1).coerceIn(1, 12)
            val day = cal.get(android.icu.util.Calendar.DAY_OF_MONTH).coerceIn(1, 30)
            val isLeap = cal.get(android.icu.util.Calendar.IS_LEAP_MONTH) != 0
            val monthLabel = if (isLeap) CN_LEAP_MONTHS[month] else CN_MONTHS[month]
            val dayLabel = CN_DAYS[day]
            val lunarYear = date.year
            ChineseCalendarDayInfo(
                lunarYear = lunarYear,
                lunarMonth = month,
                lunarDay = day,
                isLeapMonth = isLeap,
                lunarMonthLength = 30,
                lunarDayText = if (day == 1) monthLabel else dayLabel,
                lunarFullMonthDayText = "$monthLabel$dayLabel",
                ganZhiYear = ganZhiYear(lunarYear),
                solarTerm = solarTerm(date),
                festival = solarFestival(date)
            )
        }.getOrNull()
    }

    /** Formats a holiday or special event title into a crisp 1–4 character calendar cell label. */
    fun compactEventLabel(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        s = LEADING_YEAR_REGEX.replace(s, "")
        s = BRACKET_SUFFIX_REGEX.replace(s, "").trim()
        val suffixes = listOf("纪念日", "放假", "假期", "补班", "调休", "上班")
        for (suf in suffixes) {
            if (s.endsWith(suf) && s.length - suf.length >= 2) {
                s = s.removeSuffix(suf).trim()
            }
        }
        if (s.startsWith("国家") && s.length > 4) {
            s = s.removePrefix("国家")
        }
        return s.take(4)
    }

    fun detectHolidayBadge(
        dayEvents: List<CalendarEventItem>,
        calMap: Map<String, CalendarBookItem>
    ): DayHolidayBadge {
        for (ev in dayEvents) {
            val book = calMap[ev.calendar_id] ?: continue
            if (book.effectiveCalendarType != CalendarBookType.HOLIDAY) continue
            val t = ev.title
            if (t.contains("补班") || t.contains("上班") || (t.contains("调休") && t.contains("班"))) {
                return DayHolidayBadge.WORK
            }
            if (t.contains("放假") || t.contains("（休）") || t.contains("(休)") || t.trim() == "休") {
                return DayHolidayBadge.REST
            }
        }
        return DayHolidayBadge.NONE
    }

    /**
     * Resolves the sub-label and optional rest/work badge shown directly beneath the day number
     * in Month/Week day cells.
     *
     * Priority when [showLunar] is true:
     * 1. User's `special` calendar event (birthdays / anniversaries)
     * 2. Traditional lunar or major solar festival
     * 3. 24 Solar Term (e.g. 大雪, 冬至)
     * 4. Subscribed `holiday` calendar event title (excluding bare rest/work markers)
     * 5. Chinese lunar day / month-start (e.g. 廿八, 十一月, 闰六月)
     *
     * When [showLunar] is false, hides lunar dates while still surfacing user `special`
     * and subscribed `holiday` event short titles if present.
     */
    fun resolveDayCellSubLabel(
        date: LocalDate,
        showLunar: Boolean,
        dayEvents: List<CalendarEventItem> = emptyList(),
        calMap: Map<String, CalendarBookItem> = emptyMap()
    ): DayCellSubLabel {
        val badge = detectHolidayBadge(dayEvents, calMap)

        val specialEv = dayEvents.firstOrNull { ev ->
            calMap[ev.calendar_id]?.effectiveCalendarType == CalendarBookType.SPECIAL
        }
        if (specialEv != null) {
            val compact = compactEventLabel(specialEv.title)
            if (compact.isNotEmpty()) {
                return DayCellSubLabel(compact, DaySubLabelKind.SPECIAL_EVENT, badge)
            }
        }

        val holidayEv = dayEvents.firstOrNull { ev ->
            calMap[ev.calendar_id]?.effectiveCalendarType == CalendarBookType.HOLIDAY &&
                ev.title.trim() !in PURE_MARKER_TITLES
        }

        if (showLunar) {
            val info = dayInfo(date)
            if (info != null) {
                if (info.festival != null) {
                    return DayCellSubLabel(info.festival, DaySubLabelKind.FESTIVAL, badge)
                }
                if (info.solarTerm != null) {
                    return DayCellSubLabel(info.solarTerm, DaySubLabelKind.SOLAR_TERM, badge)
                }
            }
            if (holidayEv != null) {
                val compact = compactEventLabel(holidayEv.title)
                if (compact.isNotEmpty() && compact !in PURE_MARKER_TITLES) {
                    return DayCellSubLabel(compact, DaySubLabelKind.FESTIVAL, badge)
                }
            }
            if (info != null && info.lunarDayText.isNotEmpty()) {
                return DayCellSubLabel(info.lunarDayText, DaySubLabelKind.LUNAR, badge)
            }
            return DayCellSubLabel("", DaySubLabelKind.NONE, badge)
        } else {
            if (holidayEv != null) {
                val compact = compactEventLabel(holidayEv.title)
                if (compact.isNotEmpty() && compact !in PURE_MARKER_TITLES) {
                    return DayCellSubLabel(compact, DaySubLabelKind.FESTIVAL, badge)
                }
            }
            return DayCellSubLabel("", DaySubLabelKind.NONE, badge)
        }
    }
}

data class ExpandedMonthLayoutMetrics(
    val gridHeightDp: Float,
    val rowHeightDp: Float,
    val rowGapDp: Float
)

/**
 * Pure-Kotlin sizing math for the expanded month calendar grid so that on typical phones
 * the expanded calendar panel (header + weekday strip + month grid + drag bar) occupies
 * ~60% of the screen height while clamping cleanly for landscape phones and large tablets.
 */
object CalendarLayoutHelper {
    /** Target fraction of MonthView's available height (combined with TopBar -> ~60% of total screen). */
    const val EXPANDED_SECTION_HEIGHT_RATIO = 0.63f
    /** Fixed vertical chrome inside the calendar panel: weekday header (~28dp) + padding (~8dp) + collapse bar (~52dp). */
    const val MONTH_CHROME_HEIGHT_DP = 88f
    /** Minimum visible height preserved for the daily schedule list below the expanded calendar on portrait phones. */
    const val MIN_EVENT_LIST_HEIGHT_DP = 148f
    /** Upper cap so tablets don't stretch month cells excessively. */
    const val MAX_GRID_HEIGHT_DP = 460f
    const val MAX_ROW_HEIGHT_DP = 84f

    fun computeExpandedMonthMetrics(
        availableHeightDp: Float,
        rowCount: Int,
        showLunar: Boolean
    ): ExpandedMonthLayoutMetrics {
        val safeRows = rowCount.coerceIn(4, 6)
        val safeAvail = availableHeightDp.coerceAtLeast(220f)
        val isShortLandscape = safeAvail < 420f
        val rowGapDp = when {
            isShortLandscape -> 2f
            safeRows >= 6 -> 3f
            else -> 5f
        }
        val totalGapDp = rowGapDp * (safeRows - 1)
        val rawGridTarget = safeAvail * EXPANDED_SECTION_HEIGHT_RATIO - MONTH_CHROME_HEIGHT_DP
        val minRowDp = when {
            isShortLandscape -> if (showLunar) 34f else 28f
            showLunar -> 48f
            else -> 40f
        }
        val minGridDp = minRowDp * safeRows + totalGapDp
        val maxGridByRows = MAX_ROW_HEIGHT_DP * safeRows + totalGapDp
        val minListReserve = if (isShortLandscape) 72f else MIN_EVENT_LIST_HEIGHT_DP
        val maxGridByScreen = (safeAvail - MONTH_CHROME_HEIGHT_DP - minListReserve)
            .coerceAtLeast(120f)
        val upperBound = minOf(MAX_GRID_HEIGHT_DP, maxGridByRows, maxGridByScreen)
            .coerceAtLeast(120f)
        val lowerBound = minGridDp.coerceAtMost(upperBound)
        val gridHeightDp = rawGridTarget.coerceIn(lowerBound, upperBound)
        val rowHeightDp = ((gridHeightDp - totalGapDp) / safeRows).coerceAtLeast(24f)
        return ExpandedMonthLayoutMetrics(
            gridHeightDp = gridHeightDp,
            rowHeightDp = rowHeightDp,
            rowGapDp = rowGapDp
        )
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
