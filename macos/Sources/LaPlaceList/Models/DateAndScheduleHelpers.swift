import Foundation

// MARK: - Date Formatting

enum DateHelper {
    private static let ymdFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd"
        f.locale = Locale(identifier: "en_US_POSIX")
        return f
    }()

    private static let isoMinuteFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        f.locale = Locale(identifier: "en_US_POSIX")
        return f
    }()

    static func todayKey() -> String { ymdFormatter.string(from: Date()) }

    static func offsetKey(_ days: Int, from base: Date = Date()) -> String {
        let d = Calendar.current.date(byAdding: .day, value: days, to: base) ?? base
        return ymdFormatter.string(from: d)
    }

    static func parseYmd(_ key: String) -> Date? {
        ymdFormatter.date(from: String(key.prefix(10)))
    }

    static func parseDateTime(_ iso: String?) -> Date? {
        guard let iso, !iso.isEmpty else { return nil }
        if iso.contains("T") { return isoMinuteFormatter.date(from: String(iso.prefix(19))) }
        return parseYmd(iso)
    }

    static func localDateTimeString(_ date: Date) -> String {
        isoMinuteFormatter.string(from: date)
    }

    static func datePart(_ iso: String?) -> String {
        guard let iso, iso.count >= 10 else { return "" }
        return String(iso.prefix(10))
    }

    static func timePart(_ iso: String?) -> String {
        guard let iso, iso.contains("T"), iso.count >= 16 else { return "" }
        let idx1 = iso.index(iso.startIndex, offsetBy: 11)
        let idx2 = iso.index(iso.startIndex, offsetBy: 16)
        return String(iso[idx1..<idx2])
    }

    static func friendlyDay(_ key: String) -> String {
        guard let d = parseYmd(key) else { return "" }
        let cal = Calendar.current
        if cal.isDateInToday(d) { return "今天" }
        if cal.isDateInTomorrow(d) { return "明天" }
        if cal.isDateInYesterday(d) { return "昨天" }
        let today = cal.startOfDay(for: Date())
        let diff = cal.dateComponents([.day], from: today, to: d).day ?? 0
        if diff > 1 && diff < 7 {
            let names = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]
            return names[cal.component(.weekday, from: d) - 1]
        }
        let m = cal.component(.month, from: d)
        let day = cal.component(.day, from: d)
        if cal.component(.year, from: d) == cal.component(.year, from: Date()) {
            return "\(m)月\(day)日"
        }
        return "\(cal.component(.year, from: d))年\(m)月\(day)日"
    }

    static func shortDueLabel(_ task: TaskItem) -> (text: String, isOverdue: Bool, isToday: Bool) {
        let d = datePart(task.due_date ?? task.start_date)
        guard !d.isEmpty else { return ("", false, false) }
        let today = todayKey()
        let t = timePart(task.start_date ?? task.due_date)
        let day = friendlyDay(d)
        let text = t.isEmpty ? day : "\(day) \(t)"
        return (text, d < today && task.status == "todo", d == today)
    }

    static func chineseLunarDay(_ date: Date) -> String {
        let lunarCal = Calendar(identifier: .chinese)
        let day = lunarCal.component(.day, from: date)
        let month = lunarCal.component(.month, from: date)
        let cnMonths = ["", "正月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "冬月", "腊月"]
        let cnDays = [
            "", "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
            "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
            "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
        ]
        if day == 1 && month >= 1 && month <= 12 { return cnMonths[month] }
        return (day >= 1 && day < cnDays.count) ? cnDays[day] : ""
    }

    static func countdownDays(target: String, mode: String, includeStart: Bool) -> Int {
        guard let tDate = parseYmd(target), let nowDate = parseYmd(todayKey()) else { return 0 }
        let raw = Calendar.current.dateComponents([.day], from: nowDate, to: tDate).day ?? 0
        if mode == "countup" {
            let passed = max(0, -raw)
            return includeStart ? passed + 1 : passed
        }
        let rem = max(0, raw)
        return includeStart ? rem + 1 : rem
    }
}

// MARK: - Shared Calendar Event Matching & Live Schedule Helpers

enum EventLiveState: Sendable {
    case allDay
    case past
    case ongoing
    case upcoming
}

struct DaySchedulePartition: Sendable {
    /// Events belonging to `holiday` or `special` calendars (`isPinnedSpecial == true`).
    let pinnedSpecial: [CalendarEventItem]
    /// Ended timed events from `normal` calendars (`EventLiveState.past`), shown dimmed above viewport.
    let pastNormal: [CalendarEventItem]
    /// Active events from `normal` calendars: normal all-day events + ongoing/upcoming timed events.
    let activeNormal: [CalendarEventItem]

    var orderedNormal: [CalendarEventItem] { pastNormal + activeNormal }
    var firstActiveEventId: String? { activeNormal.first?.id ?? orderedNormal.first?.id }
    var totalCount: Int { pinnedSpecial.count + orderedNormal.count }
}

enum CalendarEventHelper {
    static func activeCalendars(_ raw: [CalendarBookItem]?) -> [CalendarBookItem] {
        let list = raw ?? []
        if list.isEmpty {
            return [CalendarBookItem(id: "cal_default", name: "默认日历", color: "#3B82F6", is_default: 1, is_visible: 1, calendar_type: "normal")]
        }
        return list
    }

    static func calendarLookup(_ calendars: [CalendarBookItem]?) -> [String: CalendarBookItem] {
        Dictionary(uniqueKeysWithValues: activeCalendars(calendars).map { ($0.id, $0) })
    }

    static func isPinnedSpecial(_ ev: CalendarEventItem, calendarMap: [String: CalendarBookItem]) -> Bool {
        calendarMap[ev.calendar_id]?.isPinnedSpecial ?? false
    }

    static func partitionDaySchedule(
        events: [CalendarEventItem],
        calendars: [CalendarBookItem]?,
        dayKey: String,
        now: Date = Date()
    ) -> DaySchedulePartition {
        let calMap = calendarLookup(calendars)
        var pinnedSpecial: [CalendarEventItem] = []
        var normalAllDay: [CalendarEventItem] = []
        var pastNormalTimed: [CalendarEventItem] = []
        var activeNormalTimed: [CalendarEventItem] = []

        for ev in events {
            if isPinnedSpecial(ev, calendarMap: calMap) {
                pinnedSpecial.append(ev)
            } else {
                let isAllDay = ev.is_all_day || DateHelper.timePart(ev.start_at).isEmpty
                if isAllDay {
                    normalAllDay.append(ev)
                } else if liveState(ev, on: dayKey, now: now) == .past {
                    pastNormalTimed.append(ev)
                } else {
                    activeNormalTimed.append(ev)
                }
            }
        }

        let sortByTime: (CalendarEventItem, CalendarEventItem) -> Bool = { a, b in
            let sa = DateHelper.timePart(a.start_at)
            let sb = DateHelper.timePart(b.start_at)
            if sa != sb { return sa < sb }
            return a.title < b.title
        }
        pastNormalTimed.sort(by: sortByTime)
        activeNormalTimed.sort(by: sortByTime)

        return DaySchedulePartition(
            pinnedSpecial: pinnedSpecial,
            pastNormal: pastNormalTimed,
            activeNormal: normalAllDay + activeNormalTimed
        )
    }

    static func occursOn(_ ev: CalendarEventItem, dayKey: String, date: Date) -> Bool {
        let sKey = DateHelper.datePart(ev.start_at)
        let eKey = DateHelper.datePart(ev.end_at).isEmpty ? sKey : DateHelper.datePart(ev.end_at)
        guard !sKey.isEmpty else { return false }

        let sTime = ev.is_all_day ? "" : DateHelper.timePart(ev.start_at)
        let eTime = ev.is_all_day ? "" : DateHelper.timePart(ev.end_at)
        let hasRepeat = (ev.repeatRule?.type).map { !$0.isEmpty && $0 != "none" } ?? false

        if !hasRepeat {
            let crossesMidnightTimed = !ev.is_all_day && !sTime.isEmpty && !eTime.isEmpty && eTime < sTime
            if crossesMidnightTimed {
                return dayKey == sKey
            }
            return dayKey >= sKey && dayKey <= eKey
        }

        if let untilRaw = ev.repeatRule?.until, untilRaw.count >= 10 {
            let untilKey = String(untilRaw.prefix(10))
            if dayKey > untilKey {
                return false
            }
        }

        if dayKey == sKey {
            return true
        }
        guard dayKey > sKey, let rt = ev.repeatRule?.type, let sDate = DateHelper.parseYmd(sKey) else {
            return false
        }

        let cal = Calendar.current
        switch rt {
        case "daily":
            return true
        case "workday":
            let wd = cal.component(.weekday, from: date)
            return wd >= 2 && wd <= 6
        case "weekly":
            return cal.component(.weekday, from: date) == cal.component(.weekday, from: sDate)
        case "monthly":
            return cal.component(.day, from: date) == cal.component(.day, from: sDate)
        case "yearly":
            return cal.component(.month, from: date) == cal.component(.month, from: sDate)
                && cal.component(.day, from: date) == cal.component(.day, from: sDate)
        default:
            return false
        }
    }

    static func events(on date: Date, calendars: [CalendarBookItem]?, events: [CalendarEventItem]?) -> [CalendarEventItem] {
        let books = activeCalendars(calendars)
        let vis = Set(books.filter { $0.is_visible != 0 }.map(\.id))
        let dayKey = DateHelper.offsetKey(0, from: date)
        let matched = (events ?? []).filter { vis.contains($0.calendar_id) && occursOn($0, dayKey: dayKey, date: date) }
        let allDay = matched.filter { $0.is_all_day || DateHelper.timePart($0.start_at).isEmpty }
        let timed = matched.filter { !$0.is_all_day && !DateHelper.timePart($0.start_at).isEmpty }
            .sorted { DateHelper.timePart($0.start_at) < DateHelper.timePart($1.start_at) }
        return allDay + timed
    }

    static func timeRangeText(_ ev: CalendarEventItem) -> String {
        if ev.is_all_day { return "全天" }
        let s = DateHelper.timePart(ev.start_at)
        let e = DateHelper.timePart(ev.end_at)
        if s.isEmpty { return "全天" }
        if e.isEmpty { return s }
        if e < s { return "\(s) – 次日 \(e)" }
        return "\(s) – \(e)"
    }

    static func liveState(_ ev: CalendarEventItem, on dayKey: String, now: Date = Date()) -> EventLiveState {
        if ev.is_all_day { return .allDay }
        let s = DateHelper.timePart(ev.start_at)
        if s.isEmpty { return .allDay }
        let today = DateHelper.todayKey()
        if dayKey < today { return .past }
        if dayKey > today { return .upcoming }

        let cal = Calendar.current
        let nowHm = String(format: "%02d:%02d", cal.component(.hour, from: now), cal.component(.minute, from: now))
        let e = DateHelper.timePart(ev.end_at)
        if !e.isEmpty {
            if e < s {
                return nowHm >= s ? .ongoing : .upcoming
            }
            if nowHm < s { return .upcoming }
            if nowHm < e { return .ongoing }
            return .past
        }
        return nowHm < s ? .upcoming : .past
    }

    static func sortMinutes(_ ev: CalendarEventItem) -> Int {
        if ev.is_all_day { return -1 }
        let s = DateHelper.timePart(ev.start_at)
        guard let mins = TaskTimeHelper.parseHmToMinutes(s) else { return -1 }
        return mins
    }
}

// MARK: - Three-Mode Task Time & Carry-Forward Engine
// 1) 日期 + 时间 (YYYY-MM-DDTHH:mm:ss)
// 2) 仅日期 (YYYY-MM-DD，默认当天 24:00 前截止；过期后顺延至之后日期 24:00 前并标记「已过期」)
// 3) 无截止日期 (due_date == nil，每日显示在今天 24:00 前，不标记「已过期」，自动延续至下一天直到手动勾选完成)

enum TaskTimeKind: Equatable, Sendable {
    case dateAndTime(dateKey: String, hm: String)
    case dateOnly(dateKey: String)
    case noDeadline
}

struct TodayTaskSlot: Equatable, Sendable {
    let timeLabel: String
    let sortMinutes: Int
    let subOrder: Int
    let isExpired: Bool
    let expiredDetail: String?
    let isNoDeadline: Bool
}

enum TaskTimeHelper {
    static func parseHmToMinutes(_ hm: String) -> Int? {
        let parts = hm.split(separator: ":")
        guard parts.count == 2,
              let h = Int(parts[0]),
              let m = Int(parts[1]) else { return nil }
        return h * 60 + m
    }

    static func classify(_ task: TaskItem) -> TaskTimeKind {
        let raw = task.due_date ?? task.start_date
        let dKey = DateHelper.datePart(raw)
        guard !dKey.isEmpty else { return .noDeadline }
        if !task.is_all_day {
            let hm = DateHelper.timePart(task.start_date ?? task.due_date)
            if !hm.isEmpty {
                return .dateAndTime(dateKey: dKey, hm: hm)
            }
        }
        return .dateOnly(dateKey: dKey)
    }

    static func isExpired(_ task: TaskItem, now: Date = Date()) -> Bool {
        guard task.status == "todo" else { return false }
        let todayKey = DateHelper.offsetKey(0, from: now)
        switch classify(task) {
        case .noDeadline:
            return false
        case .dateOnly(let dKey):
            return dKey < todayKey
        case .dateAndTime(let dKey, let hm):
            if dKey < todayKey { return true }
            if dKey > todayKey { return false }
            let cal = Calendar.current
            let nowHm = String(format: "%02d:%02d", cal.component(.hour, from: now), cal.component(.minute, from: now))
            return nowHm > hm
        }
    }

    static func appearsInToday(_ task: TaskItem, now: Date = Date()) -> Bool {
        let todayKey = DateHelper.offsetKey(0, from: now)
        if task.status == "todo" {
            switch classify(task) {
            case .noDeadline:
                return true
            case .dateOnly(let dKey), .dateAndTime(let dKey, _):
                return dKey <= todayKey
            }
        } else {
            let compDay = DateHelper.datePart(task.completed_at)
            if compDay == todayKey { return true }
            switch classify(task) {
            case .noDeadline:
                return false
            case .dateOnly(let dKey), .dateAndTime(let dKey, _):
                return dKey == todayKey
            }
        }
    }

    static func todaySlot(for task: TaskItem, now: Date = Date()) -> TodayTaskSlot {
        let todayKey = DateHelper.offsetKey(0, from: now)
        switch classify(task) {
        case .dateAndTime(let dKey, let hm):
            if dKey == todayKey {
                let mins = parseHmToMinutes(hm) ?? 1439
                let expired = isExpired(task, now: now)
                return TodayTaskSlot(
                    timeLabel: hm,
                    sortMinutes: mins,
                    subOrder: 0,
                    isExpired: expired,
                    expiredDetail: nil,
                    isNoDeadline: false
                )
            } else {
                // Past-due task carried forward to subsequent days -> defaults to 24:00前 + 已过期
                return TodayTaskSlot(
                    timeLabel: "24:00前",
                    sortMinutes: 1440,
                    subOrder: 0,
                    isExpired: task.status == "todo",
                    expiredDetail: "原定 \(DateHelper.friendlyDay(dKey)) \(hm)",
                    isNoDeadline: false
                )
            }
        case .dateOnly(let dKey):
            if dKey < todayKey {
                return TodayTaskSlot(
                    timeLabel: "24:00前",
                    sortMinutes: 1440,
                    subOrder: 0,
                    isExpired: task.status == "todo",
                    expiredDetail: "原定 \(DateHelper.friendlyDay(dKey))",
                    isNoDeadline: false
                )
            } else {
                return TodayTaskSlot(
                    timeLabel: "24:00前",
                    sortMinutes: 1440,
                    subOrder: 1,
                    isExpired: false,
                    expiredDetail: nil,
                    isNoDeadline: false
                )
            }
        case .noDeadline:
            return TodayTaskSlot(
                timeLabel: "24:00前",
                sortMinutes: 1440,
                subOrder: 2,
                isExpired: false,
                expiredDetail: nil,
                isNoDeadline: true
            )
        }
    }

    static func listBadge(for task: TaskItem, now: Date = Date()) -> (text: String, isExpired: Bool, isNoDeadline: Bool) {
        let exp = isExpired(task, now: now)
        switch classify(task) {
        case .noDeadline:
            return ("无截止日期", false, true)
        case .dateOnly(let dKey):
            return ("\(DateHelper.friendlyDay(dKey)) 24:00前", exp, false)
        case .dateAndTime(let dKey, let hm):
            return ("\(DateHelper.friendlyDay(dKey)) \(hm)", exp, false)
        }
    }
}
