import AppKit
import LaPlaceUI
import SwiftUI

/// Pure Independent Calendar Module (日 / 周 / 月 / 年 / 日程)
/// Strictly separated from Tasks (待办事项) and Countdowns — manages dedicated Calendar Books & Calendar Events,
/// synced two-way over CalDAV (RFC 4791 / 6578 / 5545).
struct CalendarView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    @State private var mode: String = "week" // day | week | month | year | agenda
    @State private var anchor: Date = Date()
    @State private var showCalendarsPopover: Bool = false
    @State private var showCaldavSheet: Bool = false

    @State private var newEventDraft: EventDraft? = nil
    @State private var activeBookSheet: BookSheetMode? = nil
    @State private var editingCalendarBook: CalendarBookItem? = nil

    enum BookSheetMode: String, Identifiable {
        case local
        case subscribe
        var id: String { rawValue }
    }

    /// Comfortable spacious timeline height per hour (72 = compact, 96 = standard, 124 = spacious)
    @AppStorage("calendar.hourHeight") private var hourHeightRaw: Int = 96
    private var hourHeight: CGFloat { CGFloat(hourHeightRaw) }
    private let gutterWidth: CGFloat = 64

    struct EventDraft: Identifiable {
        let id = UUID()
        var dateKey: String
        var startHour: Int?
        var isAllDay: Bool
    }

    // MARK: - Independent Calendar Data

    private var calendars: [CalendarBookItem] {
        let raw = store.data?.calendars ?? []
        if raw.isEmpty {
            return [CalendarBookItem(id: "cal_default", name: "默认日历", color: "#3B82F6", is_default: 1, is_visible: 1)]
        }
        return raw
    }

    private var visibleCalendarIds: Set<String> {
        Set(calendars.filter { $0.is_visible != 0 }.map(\.id))
    }

    private var events: [CalendarEventItem] {
        let vis = visibleCalendarIds
        return (store.data?.calendarEvents ?? []).filter { vis.contains($0.calendar_id) }
    }

    private var selectedEvent: CalendarEventItem? {
        guard let eid = store.selectedEventId else { return nil }
        return (store.data?.calendarEvents ?? []).first(where: { $0.id == eid })
    }

    private func calendarColor(for calId: String) -> Color {
        if let c = calendars.first(where: { $0.id == calId }) {
            return Color(hexString: c.color)
        }
        return store.accentColor
    }

    private func color(for ev: CalendarEventItem) -> Color {
        calendarColor(for: ev.calendar_id)
    }

    private var showLunar: Bool { store.data?.preferences.showLunar ?? true }
    private var weekStartsSunday: Bool { (store.data?.preferences.weekStart ?? 1) == 0 }

    private var weekdayNames: [String] {
        weekStartsSunday
            ? ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]
            : ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]
    }

    private func startOfWeek(_ date: Date) -> Date {
        let cal = Calendar.current
        let dow = cal.component(.weekday, from: date)
        let shift = weekStartsSunday ? -(dow - 1) : -((dow + 5) % 7)
        return cal.startOfDay(for: cal.date(byAdding: .day, value: shift, to: date) ?? date)
    }

    private struct DayInfo: Identifiable {
        var id: String { key }
        let key: String
        let date: Date
        let weekday: String
        let num: Int
        let isToday: Bool
    }

    private func dayInfo(_ d: Date) -> DayInfo {
        let cal = Calendar.current
        let key = DateHelper.offsetKey(0, from: d)
        let names = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]
        return DayInfo(
            key: key,
            date: d,
            weekday: names[cal.component(.weekday, from: d) - 1],
            num: cal.component(.day, from: d),
            isToday: key == DateHelper.todayKey()
        )
    }

    private var weekDays: [DayInfo] {
        let start = startOfWeek(anchor)
        return (0..<7).map { dayInfo(Calendar.current.date(byAdding: .day, value: $0, to: start) ?? start) }
    }

    // MARK: - Multi-day & Recurrence Matching

    private func occursOn(_ ev: CalendarEventItem, dayKey: String, date: Date) -> Bool {
        CalendarEventHelper.occursOn(ev, dayKey: dayKey, date: date)
    }

    private func startTime(_ ev: CalendarEventItem) -> String {
        ev.is_all_day ? "" : DateHelper.timePart(ev.start_at)
    }

    private func endTime(_ ev: CalendarEventItem) -> String {
        ev.is_all_day ? "" : DateHelper.timePart(ev.end_at)
    }

    private func allDayEvents(on d: DayInfo) -> [CalendarEventItem] {
        events.filter { ($0.is_all_day || startTime($0).isEmpty) && occursOn($0, dayKey: d.key, date: d.date) }
    }

    private func timedEvents(on d: DayInfo) -> [CalendarEventItem] {
        events.filter { !$0.is_all_day && !startTime($0).isEmpty && occursOn($0, dayKey: d.key, date: d.date) }
            .sorted { startTime($0) < startTime($1) }
    }

    private func allEvents(on d: DayInfo) -> [CalendarEventItem] {
        allDayEvents(on: d) + timedEvents(on: d)
    }

    private func select(_ ev: CalendarEventItem) {
        withAnimation(LPTheme.Motion.snappy) {
            store.selectedTaskId = nil
            store.selectedEventId = ev.id
            store.showInspector = true
        }
    }

    private func openNewEvent(dateKey: String? = nil, hour: Int? = nil, allDay: Bool = false) {
        let key = dateKey ?? DateHelper.offsetKey(0, from: anchor)
        let defaultHour = hour ?? max(8, min(22, Calendar.current.component(.hour, from: Date()) + 1))
        newEventDraft = EventDraft(dateKey: key, startHour: allDay ? nil : defaultHour, isAllDay: allDay)
    }

    // MARK: - Body

    var body: some View {
        let hInfo = headingTexts
        VStack(spacing: 0) {
            LPWorkspaceHeader(title: hInfo.title, subtitle: hInfo.subtitle) {
                LPSegmented(
                    selection: $mode,
                    options: [
                        LPSegmentedOption("day", "日"),
                        LPSegmentedOption("week", "周"),
                        LPSegmentedOption("month", "月"),
                        LPSegmentedOption("year", "年"),
                        LPSegmentedOption("agenda", "日程"),
                    ],
                    fill: false
                )
            } trailing: {
                HStack(spacing: 2) {
                    LPIconButton(symbol: "chevron.left", help: "上一页") { shiftAnchor(-1) }
                    LPActionButton(title: "今天", kind: .secondary, size: .compact) { anchor = Date() }
                    LPIconButton(symbol: "chevron.right", help: "下一页") { shiftAnchor(1) }
                }

                LPActionButton(title: "日历", symbol: "calendar", kind: .secondary, size: .compact) {
                    showCalendarsPopover.toggle()
                }
                .popover(isPresented: $showCalendarsPopover, arrowEdge: .bottom) {
                    calendarManagementPopover
                        .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                }

                LPActionButton(title: "新建日程", symbol: "plus", kind: .primary, size: .compact) {
                    openNewEvent()
                }
            }

            Group {
                switch mode {
                case "day": dayView
                case "month": monthView
                case "year": yearView
                case "agenda": agendaView
                default: weekView
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .lpCanvasBackground()
        .sheet(item: $newEventDraft) { draft in
            CalendarEventEditorSheet(draft: draft, calendars: calendars)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $activeBookSheet) { sheetMode in
            CalendarBookEditorSheet(editing: nil, initialTab: sheetMode.rawValue)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $editingCalendarBook) { cal in
            CalendarBookEditorSheet(editing: cal, initialTab: "local")
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(isPresented: $showCaldavSheet) {
            CalDAVConfigPopover(onClose: { showCaldavSheet = false })
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
    }

    // MARK: - Unified Calendar Books Popover

    private var calendarManagementPopover: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.m) {
            HStack {
                Text("日历本")
                    .font(LPTheme.Typography.calloutEmphasis)
                Spacer()
                if visibleCalendarIds.count < calendars.count {
                    Button("全部显示") {
                        let hidden = calendars.filter { $0.is_visible == 0 }
                        Task {
                            for cal in hidden {
                                await store.updateCalendar(cal.id, patch: ["is_visible": true])
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .font(LPTheme.Typography.captionEmphasis)
                    .foregroundStyle(store.accentColor)
                } else {
                    Text("\(visibleCalendarIds.count)/\(calendars.count)")
                        .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }

            VStack(spacing: 4) {
                ForEach(calendars) { cal in
                    let active = cal.is_visible != 0
                    let isSub = (cal.is_subscribed ?? 0) != 0
                    let c = Color(hexString: cal.color)
                    HStack(spacing: LPTheme.Space.s) {
                        Button {
                            Task { await store.updateCalendar(cal.id, patch: ["is_visible": !active]) }
                        } label: {
                            HStack(spacing: LPTheme.Space.s) {
                                Image(systemName: active ? "checkmark.circle.fill" : "circle")
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(c)
                                Text(cal.name)
                                    .font(active ? LPTheme.Typography.calloutEmphasis : LPTheme.Typography.callout)
                                    .foregroundStyle(active ? .primary : .secondary)
                                    .lineLimit(1)
                                if cal.isPinnedSpecial {
                                    Text(cal.effectiveCalendarType.shortLabel)
                                        .font(LPTheme.Typography.micro)
                                        .foregroundStyle(c)
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 1.5)
                                        .background(c.opacity(0.12), in: Capsule())
                                }
                                if isSub {
                                    Image(systemName: "globe.asia.australia.fill")
                                        .font(.system(size: 11))
                                        .foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 4)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

                        Menu {
                            if isSub, let subId = cal.subscription_id, !subId.isEmpty {
                                Button {
                                    Task { await store.syncCalendarSubscription(subId) }
                                } label: {
                                    Label("立即同步", systemImage: "arrow.clockwise")
                                }
                                Divider()
                            }
                            Button {
                                showCalendarsPopover = false
                                editingCalendarBook = cal
                            } label: {
                                Label("编辑…", systemImage: "pencil")
                            }
                            if cal.is_default == 0 {
                                Divider()
                                Button(role: .destructive) {
                                    Task {
                                        if isSub, let subId = cal.subscription_id, !subId.isEmpty {
                                            await store.unsubscribeCalendar(subId)
                                        } else {
                                            await store.deleteCalendar(cal.id)
                                        }
                                    }
                                } label: {
                                    Label(isSub ? "取消订阅" : "删除", systemImage: "trash")
                                }
                            }
                        } label: {
                            Image(systemName: "ellipsis")
                                .font(.system(size: 12))
                                .foregroundStyle(.tertiary)
                                .frame(width: 24, height: 24)
                                .contentShape(Rectangle())
                        }
                        .menuIndicator(.hidden)
                        .buttonStyle(.plain)
                        .fixedSize()
                    }
                    .padding(.horizontal, LPTheme.Space.s)
                    .frame(height: 30)
                    .background(
                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                            .fill(active ? c.opacity(0.08) : Color.clear)
                    )
                }
            }

            HStack(spacing: LPTheme.Space.s) {
                LPActionButton(title: "新建日历本", symbol: "plus", kind: .secondary, size: .compact) {
                    showCalendarsPopover = false
                    activeBookSheet = .local
                }
                LPActionButton(title: "节假日订阅", symbol: "globe.asia.australia.fill", kind: .secondary, size: .compact) {
                    showCalendarsPopover = false
                    activeBookSheet = .subscribe
                }
            }

            if mode == "week" || mode == "day" {
                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
                HStack {
                    Text("行高")
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    LPSegmented(
                        selection: $hourHeightRaw,
                        options: [
                            LPSegmentedOption(72, "紧凑"),
                            LPSegmentedOption(96, "适中"),
                            LPSegmentedOption(124, "宽松"),
                        ],
                        fill: false
                    )
                }
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            Button {
                showCalendarsPopover = false
                showCaldavSheet = true
            } label: {
                HStack(spacing: LPTheme.Space.s) {
                    Image(systemName: "arrow.triangle.2.circlepath")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(ambient.accent)
                    Text("CalDAV 同步")
                        .font(LPTheme.Typography.callout)
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(.tertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .padding(LPTheme.Space.l)
        .frame(width: 288)
    }

    // MARK: - Heading

    private var headingTexts: (title: String, subtitle: String) {
        let cal = Calendar.current
        let y = cal.component(.year, from: anchor)
        let m = cal.component(.month, from: anchor)
        let d = cal.component(.day, from: anchor)
        let title: String
        var subtitle: String = ""
        switch mode {
        case "year":
            title = "\(y)年"
        case "day":
            title = "\(y)年\(m)月\(d)日"
            subtitle = dayInfo(anchor).weekday + (showLunar ? " · " + DateHelper.chineseLunarDay(anchor) : "")
        case "week", "agenda":
            let days = weekDays
            let m1 = cal.component(.month, from: days.first?.date ?? anchor)
            let m2 = cal.component(.month, from: days.last?.date ?? anchor)
            let y2 = cal.component(.year, from: days.last?.date ?? anchor)
            title = m1 == m2 ? "\(y2)年\(m2)月" : "\(y2)年\(m1)月–\(m2)月"
        default:
            title = "\(y)年\(m)月"
        }
        return (title, subtitle)
    }

    // MARK: - Month View

    private var monthView: some View {
        let cal = Calendar.current
        let comps = cal.dateComponents([.year, .month], from: anchor)
        let first = cal.date(from: comps) ?? anchor
        let start = startOfWeek(first)
        let offset = cal.dateComponents([.day], from: start, to: first).day ?? 0
        let daysInMonth = cal.range(of: .day, in: .month, for: first)?.count ?? 30
        let rows = Int(ceil(Double(offset + daysInMonth) / 7.0))
        let curMonth = comps.month ?? 1

        return VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(weekdayNames, id: \.self) { w in
                    Text(w)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .trailing)
                        .padding(.trailing, 10)
                        .padding(.vertical, 8)
                }
            }
            Divider()
            GeometryReader { geo in
                let rowH = geo.size.height / CGFloat(max(rows, 1))
                VStack(spacing: 0) {
                    ForEach(0..<rows, id: \.self) { r in
                        HStack(spacing: 0) {
                            ForEach(0..<7, id: \.self) { c in
                                let d = cal.date(byAdding: .day, value: r * 7 + c, to: start) ?? start
                                monthCell(d, inMonth: cal.component(.month, from: d) == curMonth, height: rowH)
                                if c < 6 { Divider() }
                            }
                        }
                        .frame(height: rowH)
                        if r < rows - 1 { Divider() }
                    }
                }
            }
        }
    }

    private func monthCell(_ d: Date, inMonth: Bool, height: CGFloat) -> some View {
        let info = dayInfo(d)
        let dayEvents = allEvents(on: info)
        let capacity = max(1, min(4, Int((height - 36) / 25)))
        let showCount = dayEvents.count > capacity ? capacity - 1 : capacity
        let shown = Array(dayEvents.prefix(showCount))
        let hidden = max(0, dayEvents.count - shown.count)

        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Spacer(minLength: 0)
                if showLunar {
                    Text(DateHelper.chineseLunarDay(d))
                        .font(.system(size: 11.5))
                        .foregroundStyle(.tertiary)
                }
                Text("\(info.num)")
                    .font(.system(size: 14, weight: info.isToday ? .semibold : .regular))
                    .monospacedDigit()
                    .foregroundStyle(info.isToday ? AnyShapeStyle(.white) : (inMonth ? AnyShapeStyle(.primary) : AnyShapeStyle(.tertiary)))
                    .frame(minWidth: 26, minHeight: 26)
                    .background {
                        if info.isToday { Circle().fill(store.accentColor) }
                    }
            }
            ForEach(shown) { ev in
                monthEventBar(ev)
            }
            if hidden > 0 {
                Text("还有 \(hidden) 项日程")
                    .font(.system(size: 11.5, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 6)
            }
            Spacer(minLength: 0)
        }
        .padding(6)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(inMonth ? Color.clear : Color.secondary.opacity(0.035))
        .contentShape(Rectangle())
        .onTapGesture(count: 2) {
            openNewEvent(dateKey: info.key, allDay: true)
        }
        .contextMenu {
            Button("在此日期新建全天日程…") {
                openNewEvent(dateKey: info.key, allDay: true)
            }
            Button("在此日期新建定时日程…") {
                openNewEvent(dateKey: info.key, hour: 9, allDay: false)
            }
            Divider()
            Button("查看当日时间轴") {
                anchor = d
                mode = "day"
            }
        }
    }

    private func monthEventBar(_ ev: CalendarEventItem) -> some View {
        let c = color(for: ev)
        let st = startTime(ev)
        let selected = store.selectedEventId == ev.id
        return HStack(spacing: 5) {
            if st.isEmpty {
                RoundedRectangle(cornerRadius: 1.5).fill(c).frame(width: 3.5, height: 13)
            } else {
                Circle().fill(c).frame(width: 6.5, height: 6.5)
            }
            Text(ev.title)
                .lineLimit(1)
                .foregroundStyle(.primary)
            Spacer(minLength: 3)
            if !st.isEmpty {
                Text(st).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .font(.system(size: 12.5, weight: .medium))
        .padding(.horizontal, 6)
        .frame(maxWidth: .infinity, minHeight: 22, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 5, style: .continuous)
                .fill(st.isEmpty || selected ? c.opacity(selected ? 0.28 : 0.14) : c.opacity(0.08))
        )
        .contentShape(Rectangle())
        .onTapGesture { select(ev) }
    }

    // MARK: - Week View

    private var weekView: some View {
        let days = weekDays
        let hasAnyAllDay = days.contains { !allDayEvents(on: $0).isEmpty }
        return VStack(spacing: 0) {
            HStack(spacing: 0) {
                Color.clear.frame(width: gutterWidth, height: 1)
                ForEach(days) { d in
                    HStack(spacing: 7) {
                        Text(d.weekday)
                            .font(.system(size: 13.5, weight: .medium))
                            .foregroundStyle(d.isToday ? store.accentColor : .secondary)
                        Text("\(d.num)")
                            .font(.system(size: 17.5, weight: d.isToday ? .semibold : .medium, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(d.isToday ? Color.white : Color.primary)
                            .frame(minWidth: 32, minHeight: 32)
                            .background {
                                if d.isToday { Circle().fill(store.accentColor) }
                            }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 9)
                    .contentShape(Rectangle())
                    .onTapGesture(count: 2) {
                        anchor = d.date
                        mode = "day"
                    }
                }
            }
            Divider()
            if hasAnyAllDay {
                allDayRow(days)
                Divider()
            }
            timeGrid(days, isSingleDay: false)
        }
    }

    private func allDayRow(_ days: [DayInfo]) -> some View {
        HStack(alignment: .top, spacing: 0) {
            Text("全天")
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.secondary)
                .frame(width: gutterWidth - 10, alignment: .trailing)
                .padding(.trailing, 10)
                .padding(.top, 7)
            ForEach(days) { d in
                let items = allDayEvents(on: d)
                VStack(alignment: .leading, spacing: 3) {
                    ForEach(items.prefix(3)) { ev in allDayBar(ev) }
                    if items.count > 3 {
                        Text("还有 \(items.count - 3) 项")
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 6)
                    }
                }
                .padding(4)
                .frame(maxWidth: .infinity, minHeight: 32, alignment: .topLeading)
                .overlay(alignment: .leading) {
                    Rectangle().fill(ambient.hairline).frame(width: ambient.hairlineWidth)
                }
                .contentShape(Rectangle())
                .onTapGesture(count: 2) {
                    openNewEvent(dateKey: d.key, allDay: true)
                }
            }
        }
    }

    private func allDayBar(_ ev: CalendarEventItem) -> some View {
        let c = color(for: ev)
        let selected = store.selectedEventId == ev.id
        return Text(ev.title)
            .font(.system(size: 12.5, weight: .medium))
            .lineLimit(1)
            .foregroundStyle(.primary)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 22, alignment: .leading)
            .background(c.opacity(selected ? 0.30 : 0.16), in: RoundedRectangle(cornerRadius: 5, style: .continuous))
            .overlay(alignment: .leading) {
                RoundedRectangle(cornerRadius: 1.5).fill(c).frame(width: 3.5).padding(.vertical, 2)
            }
            .contentShape(Rectangle())
            .onTapGesture { select(ev) }
    }

    private func timeGrid(_ days: [DayInfo], isSingleDay: Bool) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                HStack(alignment: .top, spacing: 0) {
                    VStack(spacing: 0) {
                        ForEach(0..<24, id: \.self) { h in
                            Text(h == 0 ? "" : String(format: "%02d:00", h))
                                .font(.system(size: 12, weight: .medium, design: .rounded))
                                .monospacedDigit()
                                .foregroundStyle(.secondary)
                                .frame(width: gutterWidth - 10, height: hourHeight, alignment: .topTrailing)
                                .padding(.trailing, 10)
                                .offset(y: -8)
                                .id(h)
                        }
                    }

                    ForEach(days) { d in
                        dayColumn(d, isSingleDay: isSingleDay)
                            .overlay(alignment: .leading) {
                                Rectangle().fill(ambient.hairline).frame(width: ambient.hairlineWidth)
                            }
                    }
                }
                .padding(.top, 10)
                .padding(.bottom, 20)
            }
            .onAppear {
                DispatchQueue.main.async {
                    proxy.scrollTo(7, anchor: .top)
                }
            }
        }
    }

    private struct TimedSlice: Identifiable {
        let id: String
        let event: CalendarEventItem
        let startMin: Int
        let endMin: Int
        let timeLabel: String
        var colIndex: Int = 0
        var colCount: Int = 1
        var topY: CGFloat = 0
        var height: CGFloat = 20
    }

    private func timedSlices(on d: DayInfo) -> [TimedSlice] {
        var slices: [TimedSlice] = []
        let prevDate = Calendar.current.date(byAdding: .day, value: -1, to: d.date) ?? d.date
        let prevKey = DateHelper.offsetKey(0, from: prevDate)

        for ev in events where !ev.is_all_day && !startTime(ev).isEmpty {
            let st = startTime(ev)
            let et = endTime(ev)
            let sMin = parseMinutes(st)
            let eMin = parseMinutes(et)
            let crossesMidnight = !et.isEmpty && eMin < sMin

            if crossesMidnight && eMin > 0 && occursOn(ev, dayKey: prevKey, date: prevDate) {
                slices.append(TimedSlice(
                    id: "\(ev.id)-cont-\(d.key)",
                    event: ev,
                    startMin: 0,
                    endMin: eMin,
                    timeLabel: "00:00–\(et)"
                ))
            }

            if occursOn(ev, dayKey: d.key, date: d.date) {
                if crossesMidnight {
                    slices.append(TimedSlice(
                        id: "\(ev.id)-main-\(d.key)",
                        event: ev,
                        startMin: sMin,
                        endMin: 24 * 60,
                        timeLabel: "\(st)–次日\(et)"
                    ))
                } else {
                    let finalEnd = eMin > sMin ? eMin : min(24 * 60, sMin + 30)
                    slices.append(TimedSlice(
                        id: "\(ev.id)-main-\(d.key)",
                        event: ev,
                        startMin: sMin,
                        endMin: finalEnd,
                        timeLabel: et > st ? "\(st)–\(et)" : st
                    ))
                }
            }
        }
        return slices.sorted { $0.startMin < $1.startMin }
    }

    private func positionedTimedSlices(on d: DayInfo) -> [TimedSlice] {
        var raw = timedSlices(on: d)
        guard !raw.isEmpty else { return [] }
        raw.sort { a, b in
            if a.startMin != b.startMin { return a.startMin < b.startMin }
            return a.endMin > b.endMin
        }

        // Partition into connected true-overlap clusters (adjacent end == start stays full-width!)
        var clusters: [[TimedSlice]] = []
        var curCluster: [TimedSlice] = []
        var curMaxEnd = -1
        for sl in raw {
            if curCluster.isEmpty {
                curCluster = [sl]
                curMaxEnd = sl.endMin
            } else if sl.startMin < curMaxEnd {
                curCluster.append(sl)
                if sl.endMin > curMaxEnd { curMaxEnd = sl.endMin }
            } else {
                clusters.append(curCluster)
                curCluster = [sl]
                curMaxEnd = sl.endMin
            }
        }
        if !curCluster.isEmpty { clusters.append(curCluster) }

        var laned: [TimedSlice] = []
        for cluster in clusters {
            var laneEnds: [Int] = []
            var assigned: [(TimedSlice, Int)] = []
            for sl in cluster {
                if let col = laneEnds.firstIndex(where: { $0 <= sl.startMin }) {
                    laneEnds[col] = sl.endMin
                    assigned.append((sl, col))
                } else {
                    let col = laneEnds.count
                    laneEnds.append(sl.endMin)
                    assigned.append((sl, col))
                }
            }
            let totalCols = max(1, laneEnds.count)
            for (var sl, col) in assigned {
                sl.colIndex = col
                sl.colCount = totalCols
                laned.append(sl)
            }
        }

        let gap: CGFloat = 2.5
        let minReadable: CGFloat = 20
        for i in 0..<laned.count {
            let sl = laned[i]
            let y = CGFloat(sl.startMin) / 60.0 * hourHeight + 1
            let rawSlotH = CGFloat(sl.endMin - sl.startMin) / 60.0 * hourHeight

            var nextStartMin: Int?
            if i + 1 < laned.count {
                for j in (i + 1)..<laned.count {
                    let other = laned[j]
                    if other.startMin < sl.endMin { continue }
                    let sharesSpace = other.colCount == 1 || sl.colCount == 1 || other.colIndex == sl.colIndex
                    if sharesSpace {
                        nextStartMin = other.startMin
                        break
                    }
                }
            }

            let maxAllowed: CGFloat = nextStartMin.map {
                CGFloat($0 - sl.startMin) / 60.0 * hourHeight - gap
            } ?? .infinity

            let h = max(12, min(maxAllowed, max(min(minReadable, maxAllowed), rawSlotH - gap)))
            laned[i].topY = y
            laned[i].height = h
        }
        return laned
    }

    private func dayColumn(_ d: DayInfo, isSingleDay: Bool) -> some View {
        let slices = positionedTimedSlices(on: d)
        return ZStack(alignment: .topLeading) {
            VStack(spacing: 0) {
                ForEach(0..<24, id: \.self) { h in
                    Rectangle()
                        .fill(Color.clear)
                        .frame(height: hourHeight)
                        .overlay(alignment: .top) {
                            Rectangle().fill(ambient.hairline.opacity(0.85)).frame(height: ambient.hairlineWidth)
                        }
                        .overlay(alignment: .center) {
                            Rectangle().fill(ambient.hairline.opacity(0.35)).frame(height: ambient.hairlineWidth)
                        }
                        .contentShape(Rectangle())
                        .onTapGesture(count: 2) {
                            openNewEvent(dateKey: d.key, hour: h, allDay: false)
                        }
                        .dropDestination(for: String.self) { items, _ in
                            moveEvent(items.first, toDay: d.key, hour: h)
                        }
                }
            }

            GeometryReader { geo in
                let hPad: CGFloat = isSingleDay ? 8 : 3.5
                let colGap: CGFloat = 3
                let trackW = max(40, geo.size.width - hPad * 2)
                ForEach(slices) { sl in
                    let totalGaps = colGap * CGFloat(max(0, sl.colCount - 1))
                    let cardW = max(32, (trackW - totalGaps) / CGFloat(max(1, sl.colCount)))
                    let x = hPad + CGFloat(sl.colIndex) * (cardW + colGap)
                    timedBlock(sl, isSingleDay: isSingleDay, width: cardW)
                        .offset(x: x, y: sl.topY)
                }
            }

            if d.isToday {
                nowIndicator
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func timedBlock(_ sl: TimedSlice, isSingleDay: Bool, width: CGFloat) -> some View {
        let ev = sl.event
        let c = color(for: ev)
        let h = sl.height
        let selected = store.selectedEventId == ev.id
        let titleSize: CGFloat = isSingleDay ? (h < 28 ? 12.5 : 14) : (h < 36 ? 12 : 13.5)
        let subSize: CGFloat = isSingleDay ? 12.5 : 11.5

        return Group {
            if h < 42 {
                // Compact single-line horizontal layout for 15–25 min slots (zero clipping or vertical overflow)
                HStack(spacing: 6) {
                    Text(ev.title)
                        .font(.system(size: titleSize, weight: .semibold))
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    if sl.colCount == 1 {
                        Text(sl.timeLabel)
                            .font(.system(size: 11.5, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                .padding(.leading, 11)
                .padding(.trailing, 8)
                .frame(width: width, height: h, alignment: .leading)
            } else {
                // Spacious multi-row card for 30+ min slots
                VStack(alignment: .leading, spacing: 3) {
                    Text(ev.title)
                        .font(.system(size: titleSize, weight: .semibold))
                        .lineLimit(h > 72 ? 2 : 1)

                    HStack(spacing: 5) {
                        Text(sl.timeLabel)
                            .monospacedDigit()
                        if !ev.location.isEmpty {
                            Text("· \(ev.location)")
                                .lineLimit(1)
                        }
                    }
                    .font(.system(size: subSize, weight: .medium))
                    .foregroundStyle(.secondary)

                    if h >= 92 && !ev.notes.isEmpty {
                        Text(ev.notes)
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary.opacity(0.85))
                            .lineLimit(h >= 140 ? 3 : 2)
                            .padding(.top, 2)
                    }
                }
                .padding(.leading, 12)
                .padding(.trailing, 8)
                .padding(.vertical, 6)
                .frame(width: width, height: h, alignment: .topLeading)
            }
        }
        .foregroundStyle(.primary)
        .background(c.opacity(selected ? 0.24 : 0.13), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 7, style: .continuous)
                .strokeBorder(c.opacity(selected ? 0.55 : 0.24), lineWidth: 1)
        )
        .overlay(alignment: .leading) {
            RoundedRectangle(cornerRadius: 2).fill(c).frame(width: 4).padding(.vertical, 3).padding(.leading, 2)
        }
        .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
        .contentShape(Rectangle())
        .onTapGesture { select(ev) }
        .draggable(ev.id)
    }

    private var nowIndicator: some View {
        let cal = Calendar.current
        let now = Date()
        let minutes = cal.component(.hour, from: now) * 60 + cal.component(.minute, from: now)
        return HStack(spacing: 0) {
            Circle().fill(.red).frame(width: 7, height: 7)
            Rectangle().fill(.red).frame(height: 1)
        }
        .offset(x: -3, y: CGFloat(minutes) / 60.0 * hourHeight - 3.5)
        .allowsHitTesting(false)
    }

    // MARK: - Day View (Timeline + Pure Daily Schedule Overview)

    private var dayView: some View {
        let d = dayInfo(anchor)
        let dayAllDay = allDayEvents(on: d)
        let now = Date()
        let part = CalendarEventHelper.partitionDaySchedule(
            events: allEvents(on: d),
            calendars: calendars,
            dayKey: d.key,
            now: now
        )
        let firstActiveId = part.firstActiveEventId
        let totalCount = part.totalCount
        return HStack(spacing: 0) {
            VStack(spacing: 0) {
                if !dayAllDay.isEmpty {
                    allDayRow([d])
                    Divider()
                }
                timeGrid([d], isSingleDay: true)
            }
            .frame(minWidth: 420, maxWidth: .infinity)

            if selectedEvent == nil || !store.showInspector {
                Rectangle().fill(ambient.hairline).frame(width: ambient.hairlineWidth)

                VStack(alignment: .leading, spacing: 0) {
                    LPSectionHeader("当日日程") {
                        Text("\(totalCount) 项")
                            .font(LPTheme.Typography.numeric(12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, LPTheme.Space.l)
                    .padding(.top, LPTheme.Space.l)
                    .padding(.bottom, LPTheme.Space.m)

                    if !part.pinnedSpecial.isEmpty {
                        VStack(spacing: 5) {
                            ForEach(part.pinnedSpecial) { ev in
                                allDayBar(ev)
                            }
                        }
                        .padding(.horizontal, LPTheme.Space.l)
                        .padding(.bottom, LPTheme.Space.m)
                        Divider()
                    }

                    if totalCount == 0 {
                        LPEmptyState(
                            systemImage: "calendar.badge.plus",
                            title: "暂无日程",
                            message: "",
                            actionTitle: "新建日程"
                        ) {
                            openNewEvent(dateKey: d.key)
                        }
                    } else if !part.orderedNormal.isEmpty {
                        ScrollViewReader { proxy in
                            ScrollView {
                                VStack(spacing: LPTheme.Space.s) {
                                    ForEach(part.orderedNormal) { ev in
                                        let live = CalendarEventHelper.liveState(ev, on: d.key, now: now)
                                        dayOverviewRow(ev, liveState: live)
                                            .id(ev.id)
                                    }
                                }
                                .padding(.horizontal, LPTheme.Space.l)
                                .padding(.vertical, LPTheme.Space.m)
                            }
                            .onAppear {
                                if let target = firstActiveId {
                                    DispatchQueue.main.async {
                                        proxy.scrollTo(target, anchor: .top)
                                    }
                                }
                            }
                            .onChange(of: d.key) { _, _ in
                                if let target = firstActiveId {
                                    DispatchQueue.main.async {
                                        proxy.scrollTo(target, anchor: .top)
                                    }
                                }
                            }
                        }
                    } else {
                        Spacer(minLength: 0)
                    }
                }
                .frame(width: 320)
                .background(ambient.surface(.canvas))
            }
        }
    }

    private func dayOverviewRow(_ ev: CalendarEventItem, liveState: EventLiveState = .upcoming) -> some View {
        let isPast = liveState == .past
        let isOngoing = liveState == .ongoing
        let c = isPast ? Color.secondary : color(for: ev)
        let rangeLabel = timeRangeLabel(ev, spaced: false)
        return LPSoftCard(radius: LPTheme.Radius.control, padding: LPTheme.Space.m, shadow: LPTheme.Shadow.hairline) {
            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: LPTheme.Space.s) {
                    RoundedRectangle(cornerRadius: 2)
                        .fill(c)
                        .frame(width: 4, height: 16)
                    Text(ev.title)
                        .font(LPTheme.Typography.calloutEmphasis)
                        .foregroundStyle(isPast ? .secondary : .primary)
                        .lineLimit(1)
                    Spacer(minLength: 6)
                    Text(isOngoing ? "进行中 · \(rangeLabel)" : rangeLabel)
                        .font(LPTheme.Typography.numeric(12, weight: .medium))
                        .foregroundStyle(isOngoing ? store.accentColor : .secondary)
                }
                if !ev.location.isEmpty {
                    HStack(spacing: 5) {
                        Image(systemName: "mappin.and.ellipse")
                            .font(.system(size: 11))
                        Text(ev.location)
                            .lineLimit(1)
                    }
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .padding(.leading, 12)
                }
                if !ev.notes.isEmpty {
                    Text(ev.notes)
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                        .padding(.leading, 12)
                }
            }
        }
        .opacity(isPast ? 0.52 : 1.0)
        .contentShape(RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous))
        .onTapGesture { select(ev) }
    }

    // MARK: - Year View

    private var yearView: some View {
        let cal = Calendar.current
        let year = cal.component(.year, from: anchor)
        let today = DateHelper.todayKey()

        return ScrollView {
            VStack(alignment: .trailing, spacing: LPTheme.Space.m) {
                HStack {
                    Spacer()
                    LPHeatmapLegend(lessLabel: "少", moreLabel: "多")
                }

                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: LPTheme.Space.l), count: 3), spacing: LPTheme.Space.l) {
                    ForEach(1...12, id: \.self) { m in
                        let first = cal.date(from: DateComponents(year: year, month: m, day: 1)) ?? Date()
                        let daysCount = cal.range(of: .day, in: .month, for: first)?.count ?? 30
                        let lead = cal.dateComponents([.day], from: startOfWeek(first), to: first).day ?? 0
                        LPSoftCard(padding: LPTheme.Space.l) {
                            VStack(alignment: .leading, spacing: LPTheme.Space.m - 2) {
                                Text("\(m)月")
                                    .font(LPTheme.Typography.headline)
                                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 7), spacing: 4) {
                                    ForEach(weekdayNames, id: \.self) { w in
                                        Text(String(w.suffix(1)))
                                            .font(LPTheme.Typography.micro)
                                            .foregroundStyle(.tertiary)
                                    }
                                    ForEach(0..<lead, id: \.self) { _ in
                                        Color.clear.frame(height: 26)
                                    }
                                    ForEach(1...daysCount, id: \.self) { day in
                                        let key = String(format: "%04d-%02d-%02d", year, m, day)
                                        let d = DateHelper.parseYmd(key) ?? first
                                        let cnt = events.filter { occursOn($0, dayKey: key, date: d) }.count
                                        RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous)
                                            .fill(LPHeatmapScale.color(level: min(4, cnt), accent: ambient.accent, isDark: ambient.isDark, eInk: ambient.eInk))
                                            .frame(height: 26)
                                            .overlay {
                                                Text("\(day)")
                                                    .font(LPTheme.Typography.numeric(11.5, weight: key == today ? .bold : .regular))
                                                    .foregroundStyle(cnt >= 3 ? AnyShapeStyle(.white) : AnyShapeStyle(.primary.opacity(0.85)))
                                            }
                                            .overlay {
                                                if key == today {
                                                    RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous)
                                                        .strokeBorder(Color.primary.opacity(0.65), lineWidth: 1.2)
                                                }
                                            }
                                            .contentShape(Rectangle())
                                            .onTapGesture {
                                                anchor = d
                                                mode = "day"
                                            }
                                            .help(cnt > 0 ? "\(cnt) 项日程" : "")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .padding(LPListTheme.pagePadding)
        }
    }

    // MARK: - Agenda View

    private var agendaView: some View {
        let now = Date()
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                ForEach(weekDays) { d in
                    let part = CalendarEventHelper.partitionDaySchedule(
                        events: allEvents(on: d),
                        calendars: calendars,
                        dayKey: d.key,
                        now: now
                    )
                    HStack(alignment: .top, spacing: 22) {
                        VStack(alignment: .trailing, spacing: 3) {
                            Text("\(d.num)")
                                .font(.system(size: 26, weight: .bold, design: .rounded))
                                .monospacedDigit()
                                .foregroundStyle(d.isToday ? AnyShapeStyle(store.accentColor) : AnyShapeStyle(.primary))
                            Text(d.weekday)
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                        .frame(width: 60, alignment: .trailing)

                        VStack(alignment: .leading, spacing: 8) {
                            if part.totalCount == 0 {
                                Text("无日程")
                                    .font(.system(size: 13.5))
                                    .foregroundStyle(.tertiary)
                                    .padding(.top, 8)
                            } else {
                                if !part.pinnedSpecial.isEmpty {
                                    VStack(spacing: 5) {
                                        ForEach(part.pinnedSpecial) { ev in
                                            allDayBar(ev)
                                        }
                                    }
                                }
                                ForEach(part.orderedNormal) { ev in
                                    let isPast = CalendarEventHelper.liveState(ev, on: d.key, now: now) == .past
                                    agendaEventRow(ev)
                                        .opacity(isPast ? 0.52 : 1.0)
                                }
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.vertical, 16)
                    Divider()
                }
            }
            .frame(maxWidth: 920)
            .padding(.horizontal, 28)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity)
        }
    }

    private func agendaEventRow(_ ev: CalendarEventItem) -> some View {
        let c = color(for: ev)
        let isSelected = store.selectedEventId == ev.id
        let rangeLabel = timeRangeLabel(ev, spaced: true)
        return HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 2)
                .fill(c)
                .frame(width: 4, height: 22)
            VStack(alignment: .leading, spacing: 3) {
                Text(ev.title)
                    .font(.system(size: 14.5, weight: .semibold))
                    .lineLimit(1)
                if !ev.location.isEmpty {
                    Label(ev.location, systemImage: "mappin.and.ellipse")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else if !ev.notes.isEmpty {
                    Text(ev.notes)
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 10)
            Text(rangeLabel)
                .font(.system(size: 13, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(.secondary)
        }
        .padding(.vertical, 11)
        .padding(.horizontal, 14)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .fill(isSelected ? c.opacity(0.15) : ambient.surface(.raised))
        )
        .overlay(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .strokeBorder(isSelected ? c.opacity(0.45) : ambient.hairline, lineWidth: isSelected ? 1.0 : ambient.hairlineWidth)
        )
        .contentShape(Rectangle())
        .onTapGesture { select(ev) }
    }

    private func timeRangeLabel(_ ev: CalendarEventItem, spaced: Bool) -> String {
        let st = startTime(ev)
        if st.isEmpty { return "全天" }
        let et = endTime(ev)
        if et > st {
            return spaced ? "\(st) – \(et)" : "\(st)–\(et)"
        }
        if !et.isEmpty && et < st {
            return spaced ? "\(st) – 次日 \(et)" : "\(st)–次日\(et)"
        }
        return st
    }

    // MARK: - Helpers

    @discardableResult
    private func moveEvent(_ eventId: String?, toDay day: String, hour: Int) -> Bool {
        guard let eid = eventId,
              let ev = (store.data?.calendarEvents ?? []).first(where: { $0.id == eid }) else {
            return false
        }
        let origStart = parseMinutes(startTime(ev))
        let origEnd = parseMinutes(endTime(ev))
        let durMin = max(30, origEnd > origStart ? origEnd - origStart : 60)
        let startTotal = hour * 60
        let endTotal = min(23 * 60 + 55, startTotal + durMin)
        let sStr = String(format: "%@T%02d:%02d:00", day, startTotal / 60, startTotal % 60)
        let eStr = String(format: "%@T%02d:%02d:00", day, endTotal / 60, endTotal % 60)
        Task {
            await store.updateCalendarEvent(
                eid,
                patch: ["start_at": sStr, "end_at": eStr, "is_all_day": false],
                toast: String(format: "日程已移至 %02d:00", hour)
            )
        }
        return true
    }

    private func parseMinutes(_ hhmm: String) -> Int {
        let parts = hhmm.split(separator: ":").compactMap { Int($0) }
        guard parts.count >= 2 else { return 9 * 60 }
        return parts[0] * 60 + parts[1]
    }

    private func shiftAnchor(_ delta: Int) {
        let cal = Calendar.current
        switch mode {
        case "day": anchor = cal.date(byAdding: .day, value: delta, to: anchor) ?? anchor
        case "month": anchor = cal.date(byAdding: .month, value: delta, to: anchor) ?? anchor
        case "year": anchor = cal.date(byAdding: .year, value: delta, to: anchor) ?? anchor
        default: anchor = cal.date(byAdding: .day, value: delta * 7, to: anchor) ?? anchor
        }
    }
}

// MARK: - Dedicated Calendar Event Inspector (Right Pane)

fileprivate enum EventReminderCodec {
    static func decode(raw: [Int]?, fallbackLead: Int) -> (choice: String, leadMinutes: Int) {
        let safeFallback = max(1, min(1440, fallbackLead))
        guard let raw, !raw.isEmpty else {
            return ("default", safeFallback)
        }
        if raw.contains(-1) {
            return ("none", safeFallback)
        }
        let hasZero = raw.contains(0)
        let positive = raw.filter { $0 > 0 }.max()
        if let pos = positive, hasZero {
            return ("both", max(1, min(1440, pos)))
        }
        if let pos = positive {
            return ("lead_only", max(1, min(1440, pos)))
        }
        if hasZero {
            return ("ontime_only", safeFallback)
        }
        return ("default", safeFallback)
    }

    static func encode(choice: String, leadMinutes: Int) -> [Int] {
        let clamped = max(1, min(1440, leadMinutes))
        switch choice {
        case "both":
            return [clamped, 0]
        case "lead_only":
            return [clamped]
        case "ontime_only":
            return [0]
        case "none":
            return [-1]
        default:
            return []
        }
    }

    static func menuOptions(defaultSummary: String) -> [LPMenuPicker<String>.Option] {
        [
            .init(value: "default", label: "跟随默认（\(defaultSummary)）"),
            .init(value: "both", label: "提前 + 准点双重"),
            .init(value: "lead_only", label: "仅提前提醒"),
            .init(value: "ontime_only", label: "仅准点提醒"),
            .init(value: "none", label: "此日程不提醒"),
        ]
    }
}

fileprivate struct EventLeadMinutesRow: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    @Binding var leadMinutes: Int
    var onChanged: (() -> Void)? = nil

    private let presets: [Int] = [5, 10, 15, 30, 60]

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
            HStack(spacing: 5) {
                Text("提前时长")
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                ForEach(presets, id: \.self) { p in
                    LPSettingsChip("\(p)分", isSelected: leadMinutes == p) {
                        leadMinutes = p
                        onChanged?()
                    }
                }
            }

            HStack(spacing: 6) {
                Text("自定义分钟")
                    .font(LPTheme.Typography.micro)
                    .foregroundStyle(.tertiary)
                Spacer()
                LPStepper(
                    value: Binding(
                        get: { leadMinutes },
                        set: { next in
                            leadMinutes = next
                            onChanged?()
                        }
                    ),
                    in: 1...1440,
                    step: 1,
                    unit: "分"
                )
            }
        }
        .padding(LPTheme.Space.m - 2)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                .fill(ambient.surface(.inset))
        )
    }
}

struct CalendarEventInspector: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let event: CalendarEventItem
    let calendars: [CalendarBookItem]
    var onClose: () -> Void

    @State private var title: String = ""
    @State private var calendarId: String = "cal_default"
    @State private var isAllDay: Bool = false
    @State private var startDate: Date = Date()
    @State private var endDate: Date = Date()
    @State private var repeatType: String = ""
    @State private var hasRepeatUntil: Bool = false
    @State private var repeatUntilDate: Date = Date()
    @State private var reminderChoice: String = "default"
    @State private var reminderLeadMinutes: Int = 10
    @State private var location: String = ""
    @State private var notes: String = ""

    @State private var showStartPopover: Bool = false
    @State private var showEndPopover: Bool = false
    @State private var showUntilPopover: Bool = false

    private let repeatOptions: [LPMenuPicker<String>.Option] = [
        .init(value: "", label: "不重复"),
        .init(value: "daily", label: "每天"),
        .init(value: "workday", label: "每个工作日"),
        .init(value: "weekly", label: "每周"),
        .init(value: "monthly", label: "每月"),
        .init(value: "yearly", label: "每年"),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                HStack(spacing: 6) {
                    let liveCals = store.data?.calendars ?? []
                    let activeCal = (liveCals.isEmpty ? calendars : liveCals).first(where: { $0.id == calendarId })
                    Circle()
                        .fill(Color(hexString: activeCal?.color ?? "#3B82F6"))
                        .frame(width: 8, height: 8)
                    Text("日程详情")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                LPIconButton(symbol: "xmark", help: "关闭详情", size: 24, action: onClose)
            }
            .padding(.horizontal, LPTheme.Space.l)
            .padding(.vertical, LPTheme.Space.s)
            .overlay(alignment: .bottom) {
                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
            }

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    LPTextField(placeholder: "日程标题", text: $title) {
                        commit()
                    }

                    inspectorRow(icon: "calendar", label: "日历本") {
                        CalendarBookMenuPicker(
                            selection: $calendarId,
                            fallbackCalendars: calendars
                        )
                        .onChange(of: calendarId) { _, _ in commit() }
                    }

                    inspectorRow(icon: "sun.max", label: "全天日程") {
                        Toggle("", isOn: $isAllDay)
                            .labelsHidden()
                            .toggleStyle(.switch)
                            .controlSize(.small)
                            .onChange(of: isAllDay) { _, _ in commit() }
                    }

                    inspectorRow(icon: "clock", label: "开始") {
                        HStack(spacing: 6) {
                            datePill(date: $startDate, isPresented: $showStartPopover)
                            if !isAllDay {
                                LPTimePicker(date: $startDate)
                            }
                        }
                        .onChange(of: startDate) { _, newStart in
                            if endDate < newStart {
                                endDate = Calendar.current.date(byAdding: .hour, value: 1, to: newStart) ?? newStart
                            }
                            commit()
                        }
                    }

                    inspectorRow(icon: "clock.badge.checkmark", label: "结束") {
                        HStack(spacing: 6) {
                            datePill(date: $endDate, isPresented: $showEndPopover)
                            if !isAllDay {
                                LPTimePicker(date: $endDate)
                            }
                        }
                        .onChange(of: endDate) { _, _ in commit() }
                    }

                    inspectorRow(icon: "repeat", label: "重复") {
                        LPMenuPicker(selection: $repeatType, options: repeatOptions)
                            .onChange(of: repeatType) { _, newType in
                                if newType.isEmpty { hasRepeatUntil = false }
                                commit()
                            }
                    }

                    if !repeatType.isEmpty {
                        inspectorRow(icon: "calendar.badge.clock", label: "重复截止") {
                            if hasRepeatUntil {
                                HStack(spacing: 6) {
                                    datePill(date: $repeatUntilDate, isPresented: $showUntilPopover)
                                        .onChange(of: repeatUntilDate) { _, _ in commit() }

                                    Button {
                                        hasRepeatUntil = false
                                        commit()
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .font(.system(size: 12.5))
                                            .foregroundStyle(.tertiary)
                                    }
                                    .buttonStyle(.plain)
                                    .help("清除截止日期（恢复为永不结束）")
                                }
                            } else {
                                Button {
                                    let base = max(startDate, Date())
                                    repeatUntilDate = Calendar.current.date(byAdding: .day, value: 30, to: base) ?? base
                                    hasRepeatUntil = true
                                    commit()
                                    showUntilPopover = true
                                } label: {
                                    Text("永不结束 · 设截止")
                                        .font(LPTheme.Typography.caption)
                                        .foregroundStyle(.secondary)
                                        .padding(.horizontal, 10)
                                        .frame(height: 28)
                                        .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    if !isAllDay {
                        inspectorRow(icon: "bell.badge", label: "通知提醒") {
                            LPMenuPicker(
                                selection: $reminderChoice,
                                options: EventReminderCodec.menuOptions(
                                    defaultSummary: store.data?.preferences.defaultSummaryLabel ?? "提前 10 分钟 + 准点"
                                )
                            )
                            .onChange(of: reminderChoice) { _, _ in commit() }
                        }

                        if reminderChoice == "both" || reminderChoice == "lead_only" {
                            EventLeadMinutesRow(leadMinutes: $reminderLeadMinutes) {
                                commit()
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        Text("地点")
                            .font(.system(size: 11.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        LPTextField(placeholder: "添加会议室或地址…", text: $location, symbol: "mappin.and.ellipse", height: 32) {
                            commit()
                        }
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        Text("备注")
                            .font(.system(size: 11.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        TextField("添加日程说明或议程…", text: $notes, axis: .vertical)
                            .textFieldStyle(.plain)
                            .font(LPTheme.Typography.callout)
                            .lineLimit(3...8)
                            .padding(LPTheme.Space.m - 2)
                            .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                    }

                    HStack {
                        LPActionButton(title: "保存修改", symbol: "checkmark", kind: .primary, size: .compact) {
                            commit(showSavedToast: true)
                        }
                        Spacer()
                        LPActionButton(title: "删除日程", symbol: "trash", kind: .destructive, size: .compact) {
                            let eid = event.id
                            Task { await store.deleteCalendarEvent(eid) }
                        }
                    }
                    .padding(.top, 4)
                }
                .padding(16)
            }
        }
        .onAppear { syncFromEvent(event) }
        .onChange(of: event.id) { _, _ in syncFromEvent(event) }
        .onChange(of: event.updated_at) { _, _ in syncFromEvent(event) }
    }

    private func inspectorRow<Right: View>(icon: String, label: String, @ViewBuilder right: () -> Right) -> some View {
        HStack {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .frame(width: 15)
                Text(label)
                    .font(.system(size: 12.5))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            right()
        }
    }

    private func datePill(date: Binding<Date>, isPresented: Binding<Bool>) -> some View {
        Button {
            isPresented.wrappedValue.toggle()
        } label: {
            Text(DateHelper.offsetKey(0, from: date.wrappedValue))
                .font(LPTheme.Typography.numeric(12, weight: .medium))
                .padding(.horizontal, 10)
                .frame(height: 28)
                .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
        }
        .buttonStyle(.plain)
        .popover(isPresented: isPresented, arrowEdge: .bottom) {
            DatePicker("", selection: date, displayedComponents: .date)
                .datePickerStyle(.graphical)
                .labelsHidden()
                .padding(10)
                .frame(width: 250)
        }
    }

    private func syncFromEvent(_ ev: CalendarEventItem) {
        title = ev.title
        calendarId = ev.calendar_id
        isAllDay = ev.is_all_day
        startDate = DateHelper.parseDateTime(ev.start_at) ?? Date()
        endDate = DateHelper.parseDateTime(ev.end_at) ?? startDate.addingTimeInterval(3600)
        repeatType = ev.repeatRule?.type ?? ""
        if let untilStr = ev.repeatRule?.until, let uDate = DateHelper.parseYmd(untilStr) {
            hasRepeatUntil = true
            repeatUntilDate = uDate
        } else {
            hasRepeatUntil = false
            repeatUntilDate = Calendar.current.date(byAdding: .day, value: 30, to: startDate) ?? startDate
        }
        let fallbackLead = store.data?.preferences.effectiveLeadMinutes ?? 10
        let decodedRem = EventReminderCodec.decode(raw: ev.reminders, fallbackLead: fallbackLead)
        reminderChoice = decodedRem.choice
        reminderLeadMinutes = decodedRem.leadMinutes
        location = ev.location
        notes = ev.notes
    }

    private func commit(showSavedToast: Bool = false) {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty else { return }
        let startStr = isAllDay
            ? DateHelper.offsetKey(0, from: startDate)
            : DateHelper.localDateTimeString(startDate)
        let effectiveEnd = endDate < startDate ? startDate : endDate
        let endStr = isAllDay
            ? DateHelper.offsetKey(0, from: effectiveEnd)
            : DateHelper.localDateTimeString(effectiveEnd)
        let repVal: Any = {
            guard !repeatType.isEmpty else { return NSNull() }
            var dict: [String: Any] = ["type": repeatType, "interval": 1]
            if hasRepeatUntil {
                let effectiveUntil = repeatUntilDate < startDate ? startDate : repeatUntilDate
                dict["until"] = DateHelper.offsetKey(0, from: effectiveUntil)
            }
            return dict
        }()
        let remArr = isAllDay ? [] : EventReminderCodec.encode(choice: reminderChoice, leadMinutes: reminderLeadMinutes)
        let patch: [String: Any] = [
            "title": cleanTitle,
            "calendar_id": calendarId,
            "is_all_day": isAllDay,
            "start_at": startStr,
            "end_at": endStr,
            "repeatRule": repVal,
            "reminders": remArr,
            "location": location,
            "notes": notes,
        ]
        let eid = event.id
        Task {
            await store.updateCalendarEvent(eid, patch: patch, toast: showSavedToast ? "已保存日程修改" : nil)
        }
    }
}

// MARK: - New Calendar Event Modal Sheet

struct CalendarEventEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let draft: CalendarView.EventDraft
    let calendars: [CalendarBookItem]

    @State private var title: String = ""
    @State private var calendarId: String = "cal_default"
    @State private var isAllDay: Bool = false
    @State private var startDate: Date = Date()
    @State private var endDate: Date = Date()
    @State private var repeatType: String = ""
    @State private var hasRepeatUntil: Bool = false
    @State private var repeatUntilDate: Date = Date()
    @State private var reminderChoice: String = "default"
    @State private var reminderLeadMinutes: Int = 10
    @State private var location: String = ""
    @State private var notes: String = ""

    @State private var showStartPopover: Bool = false
    @State private var showEndPopover: Bool = false
    @State private var showUntilPopover: Bool = false
    @State private var hasInitialized: Bool = false

    private let repeatOptions: [LPMenuPicker<String>.Option] = [
        .init(value: "", label: "不重复"),
        .init(value: "daily", label: "每天"),
        .init(value: "workday", label: "每个工作日"),
        .init(value: "weekly", label: "每周"),
        .init(value: "monthly", label: "每月"),
        .init(value: "yearly", label: "每年"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("新建日历日程")
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                LPIconButton(symbol: "xmark", help: "关闭", size: 24) { dismiss() }
            }
            .padding(.horizontal, 22)
            .padding(.top, 18)
            .padding(.bottom, 14)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    LPTextField(placeholder: "日程标题", text: $title, symbol: "calendar", onSubmit: create)

                HStack {
                    Text("所属日历本")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    CalendarBookMenuPicker(
                        selection: $calendarId,
                        fallbackCalendars: calendars
                    )
                }

                HStack {
                    Text("全天日程")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Toggle("", isOn: $isAllDay)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.small)
                }

                HStack {
                    Text("开始时间")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 6) {
                        sheetDatePill(date: $startDate, isPresented: $showStartPopover)
                        if !isAllDay {
                            LPTimePicker(date: $startDate)
                        }
                    }
                    .onChange(of: startDate) { _, newStart in
                        if endDate <= newStart {
                            endDate = Calendar.current.date(byAdding: .hour, value: 1, to: newStart) ?? newStart
                        }
                    }
                }

                HStack {
                    Text("结束时间")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 6) {
                        sheetDatePill(date: $endDate, isPresented: $showEndPopover)
                        if !isAllDay {
                            LPTimePicker(date: $endDate)
                        }
                    }
                }

                HStack {
                    Text("重复周期")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    LPMenuPicker(selection: $repeatType, options: repeatOptions)
                        .onChange(of: repeatType) { _, newType in
                            if newType.isEmpty { hasRepeatUntil = false }
                        }
                }

                if !repeatType.isEmpty {
                    HStack {
                        Text("重复截止日期")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        Spacer()
                        if hasRepeatUntil {
                            HStack(spacing: 6) {
                                sheetDatePill(date: $repeatUntilDate, isPresented: $showUntilPopover)
                                Button {
                                    hasRepeatUntil = false
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .font(.system(size: 12.5))
                                        .foregroundStyle(.tertiary)
                                }
                                .buttonStyle(.plain)
                                .help("恢复为永不结束")
                            }
                        } else {
                            Button {
                                repeatUntilDate = Calendar.current.date(byAdding: .day, value: 30, to: startDate) ?? startDate
                                hasRepeatUntil = true
                                showUntilPopover = true
                            } label: {
                                Text("永不结束 · 设截止日期")
                                    .font(LPTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .padding(.horizontal, 10)
                                    .frame(height: 28)
                                    .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                if !isAllDay {
                    HStack {
                        Text("通知提醒")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        Spacer()
                        LPMenuPicker(
                            selection: $reminderChoice,
                            options: EventReminderCodec.menuOptions(
                                defaultSummary: store.data?.preferences.defaultSummaryLabel ?? "提前 10 分钟 + 准点"
                            )
                        )
                    }

                    if reminderChoice == "both" || reminderChoice == "lead_only" {
                        EventLeadMinutesRow(leadMinutes: $reminderLeadMinutes)
                    }
                }

                LPTextField(placeholder: "地点（可选）", text: $location, symbol: "mappin.and.ellipse", height: 32)
                LPTextField(placeholder: "备注说明（可选）", text: $notes, symbol: "text.alignleft", height: 32)
                }
                .padding(22)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: "创建日程", kind: .primary, size: .compact, action: create)
                    .keyboardShortcut(.defaultAction)
                    .disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 460, height: 510)
        .lpCanvasBackground()
        .onAppear {
            guard !hasInitialized else { return }
            hasInitialized = true
            let liveCals = store.data?.calendars ?? []
            calendarId = (liveCals.isEmpty ? calendars : liveCals).first?.id ?? "cal_default"
            isAllDay = draft.isAllDay
            reminderLeadMinutes = store.data?.preferences.effectiveLeadMinutes ?? 10
            let baseDay = DateHelper.parseYmd(draft.dateKey) ?? Date()
            let h = draft.startHour ?? 9
            var comps = Calendar.current.dateComponents([.year, .month, .day], from: baseDay)
            comps.hour = h
            comps.minute = 0
            let s = Calendar.current.date(from: comps) ?? baseDay
            startDate = s
            endDate = Calendar.current.date(byAdding: .hour, value: 1, to: s) ?? s
        }
    }

    private func sheetDatePill(date: Binding<Date>, isPresented: Binding<Bool>) -> some View {
        Button {
            isPresented.wrappedValue.toggle()
        } label: {
            HStack(spacing: 5) {
                Image(systemName: "calendar")
                    .font(.system(size: 11.5))
                    .foregroundStyle(ambient.accent)
                Text(DateHelper.offsetKey(0, from: date.wrappedValue))
                    .font(LPTheme.Typography.numeric(12, weight: .medium))
            }
            .padding(.horizontal, 10)
            .frame(height: 28)
            .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
        }
        .buttonStyle(.plain)
        .popover(isPresented: isPresented, arrowEdge: .bottom) {
            DatePicker("", selection: date, displayedComponents: .date)
                .datePickerStyle(.graphical)
                .labelsHidden()
                .padding(10)
                .frame(width: 250)
        }
    }

    private func create() {
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let sStr = isAllDay ? DateHelper.offsetKey(0, from: startDate) : DateHelper.localDateTimeString(startDate)
        let effectiveEnd = endDate < startDate ? startDate : endDate
        let eStr = isAllDay ? DateHelper.offsetKey(0, from: effectiveEnd) : DateHelper.localDateTimeString(effectiveEnd)
        let cid = calendarId
        let ad = isAllDay
        let loc = location
        let nt = notes
        let rt = repeatType
        let ru: String = {
            guard !rt.isEmpty && hasRepeatUntil else { return "" }
            let u = repeatUntilDate < startDate ? startDate : repeatUntilDate
            return DateHelper.offsetKey(0, from: u)
        }()
        let remArr = ad ? [] : EventReminderCodec.encode(choice: reminderChoice, leadMinutes: reminderLeadMinutes)
        dismiss()
        Task {
            await store.createCalendarEvent(
                title: clean,
                calendarId: cid,
                startAt: sStr,
                endAt: eStr,
                isAllDay: ad,
                location: loc,
                notes: nt,
                repeatType: rt,
                repeatUntil: ru,
                reminders: remArr
            )
        }
    }
}

// MARK: - Inline Calendar Book Picker with Quick Create

private struct CalendarBookMenuPicker: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    @Binding var selection: String
    let fallbackCalendars: [CalendarBookItem]

    @State private var hovering = false
    @State private var showQuickCreate = false
    @State private var recentlyCreated: [CalendarBookItem] = []

    private var availableCalendars: [CalendarBookItem] {
        let live = store.data?.calendars ?? []
        var base = live.isEmpty ? fallbackCalendars : live
        if base.isEmpty {
            base = [CalendarBookItem(id: "cal_default", name: "默认日历", color: "#3B82F6", is_default: 1, is_visible: 1)]
        }
        let existingIds = Set(base.map(\.id))
        let extras = recentlyCreated.filter { !existingIds.contains($0.id) }
        return extras.isEmpty ? base : base + extras
    }

    private var currentCalendar: CalendarBookItem? {
        availableCalendars.first(where: { $0.id == selection })
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        Menu {
            ForEach(availableCalendars) { cal in
                Button {
                    selection = cal.id
                } label: {
                    if cal.id == selection {
                        Label(cal.name, systemImage: "checkmark")
                    } else {
                        Text(cal.name)
                    }
                }
            }
            Divider()
            Button {
                showQuickCreate = true
            } label: {
                Label("新建日历…", systemImage: "plus")
            }
        } label: {
            HStack(spacing: 7) {
                Circle()
                    .fill(Color(hexString: currentCalendar?.color ?? "#3B82F6"))
                    .frame(width: 8, height: 8)
                Text(currentCalendar?.name ?? "默认日历")
                    .font(LPTheme.Typography.callout)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Spacer(minLength: 6)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 11)
            .frame(height: 32)
            .background(
                shape.fill(hovering && !ambient.eInk ? LPTheme.Surface.hover : ambient.surface(.inset))
            )
            .overlay(
                shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            )
            .contentShape(shape)
        }
        .menuIndicator(.hidden)
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .lpAnimation(LPTheme.Motion.hover, value: hovering)
        .popover(isPresented: $showQuickCreate, arrowEdge: .bottom) {
            QuickCreateCalendarPopover(
                onCancel: { showQuickCreate = false },
                onCreated: { created in
                    recentlyCreated.removeAll(where: { $0.id == created.id })
                    recentlyCreated.append(created)
                    selection = created.id
                    showQuickCreate = false
                }
            )
            .environmentObject(store)
            .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
            .tint(store.accentColor)
        }
    }
}

private struct QuickCreateCalendarPopover: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    var onCancel: () -> Void
    var onCreated: (CalendarBookItem) -> Void

    @State private var name: String = ""
    @State private var colorHex: String = "#3B82F6"
    @State private var calendarType: CalendarBookType = .normal
    @State private var isSubmitting: Bool = false

    private let palette: [String] = [
        "#3B82F6", "#2E9E83", "#8B5CF6", "#F59E0B", "#EC4899", "#EF4444",
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("新建日历")
                    .font(.system(size: 14, weight: .semibold))
                Spacer()
                LPIconButton(symbol: "xmark", help: "关闭", size: 22) {
                    if !isSubmitting { onCancel() }
                }
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            VStack(alignment: .leading, spacing: 6) {
                Text("日历名称")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                LPTextField(placeholder: "例如：工作、学习、家庭", text: $name, symbol: "calendar", onSubmit: submit)
                    .disabled(isSubmitting)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("日历属性")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                LPSegmented(
                    selection: $calendarType,
                    options: CalendarBookType.allCases.map { LPSegmentedOption($0, $0.label) },
                    fill: true
                )
                .disabled(isSubmitting)
            }

            HStack {
                Text("颜色")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                HStack(spacing: 8) {
                    ForEach(palette, id: \.self) { hex in
                        Button {
                            if !isSubmitting { colorHex = hex }
                        } label: {
                            Circle()
                                .fill(Color(hexString: hex))
                                .frame(width: 20, height: 20)
                                .overlay(Circle().strokeBorder(.white, lineWidth: colorHex.uppercased() == hex ? 2.5 : 0))
                                .shadow(color: .black.opacity(colorHex.uppercased() == hex ? 0.2 : 0), radius: 2)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) {
                    if !isSubmitting { onCancel() }
                }
                .disabled(isSubmitting)

                if isSubmitting {
                    HStack(spacing: 6) {
                        ProgressView().controlSize(.small)
                        Text("创建中…")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 10)
                } else {
                    LPActionButton(title: "创建", kind: .primary, size: .compact, action: submit)
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .padding(LPTheme.Space.l)
        .frame(width: 340)
        .lpCanvasBackground()
    }

    private func submit() {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, !isSubmitting else { return }
        let hex = colorHex
        let selectedType = calendarType
        isSubmitting = true
        Task {
            let created = await store.createCalendar(name: clean, color: hex, calendarType: selectedType)
            isSubmitting = false
            if let created {
                onCreated(created)
            }
        }
    }
}

// MARK: - Calendar Book (Category) Editor Sheet

private struct CalendarBookEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let editing: CalendarBookItem?
    var initialTab: String = "local"

    @State private var tabMode: String // "local" | "subscribe"
    @State private var name: String
    @State private var colorHex: String
    @State private var calendarType: CalendarBookType

    // Third-party subscription states
    @State private var customSubUrl: String = ""
    @State private var customSubName: String = ""
    @State private var customSubColor: String = "#EF4444"
    @State private var busyKey: String? = nil

    init(editing: CalendarBookItem?, initialTab: String = "local") {
        self.editing = editing
        self.initialTab = initialTab
        self._tabMode = State(initialValue: editing == nil ? initialTab : "local")
        self._name = State(initialValue: editing?.name ?? "")
        self._colorHex = State(initialValue: editing?.color ?? "#3B82F6")
        self._calendarType = State(initialValue: editing?.effectiveCalendarType ?? .normal)
    }

    private let palette: [String] = [
        "#3B82F6", "#2E9E83", "#8B5CF6", "#F59E0B", "#EC4899", "#EF4444",
    ]

    private var presets: [CalendarPresetItem] {
        let srv = store.data?.calendarPresets ?? []
        return srv.isEmpty ? CalendarPresetItem.fallbackPresets : srv
    }

    private var subscriptions: [CalendarSubscriptionItem] {
        store.data?.calendarSubscriptions ?? []
    }

    private var customSubscriptions: [CalendarSubscriptionItem] {
        subscriptions.filter { $0.preset_key.isEmpty }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                if editing != nil {
                    Text("编辑日历本")
                        .lpTitle2()
                } else {
                    LPSegmented(
                        selection: $tabMode,
                        options: [
                            LPSegmentedOption("local", "新建本地日历", systemImage: "calendar"),
                            LPSegmentedOption("subscribe", "第三方日历导入", systemImage: "globe.asia.australia.fill"),
                        ],
                        fill: false
                    )
                }
                Spacer()
                LPIconButton(symbol: "xmark", help: "关闭") { dismiss() }
            }
            .padding(.horizontal, LPTheme.Space.xl)
            .padding(.vertical, LPTheme.Space.l)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            if editing != nil || tabMode == "local" {
                localBookForm
            } else {
                thirdPartySubscriptionBody
            }
        }
        .frame(width: editing == nil ? 600 : 440, height: editing == nil ? 560 : nil)
        .lpCanvasBackground()
    }

    // MARK: - Local Calendar Book Form

    private var localBookForm: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 18) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("日历本名称")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    LPTextField(placeholder: "日历名称", text: $name, symbol: "calendar", onSubmit: save)
                }

                HStack {
                    Text("日历主题色")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 10) {
                        ForEach(palette, id: \.self) { hex in
                            Button { colorHex = hex } label: {
                                Circle()
                                    .fill(Color(hexString: hex))
                                    .frame(width: 22, height: 22)
                                    .overlay(Circle().strokeBorder(.white, lineWidth: colorHex.uppercased() == hex ? 2.5 : 0))
                                    .shadow(color: .black.opacity(colorHex.uppercased() == hex ? 0.2 : 0), radius: 2)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                HStack {
                    Text("日历属性")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    LPSegmented(
                        selection: $calendarType,
                        options: CalendarBookType.allCases.map { LPSegmentedOption($0, $0.label) },
                        fill: false
                    )
                }

                if editing == nil {
                    let previewColor = Color(hexString: colorHex)
                    let previewName = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "我的新日历" : name.trimmingCharacters(in: .whitespacesAndNewlines)

                    VStack(alignment: .leading, spacing: 10) {
                        Text("样式预览")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                        HStack(spacing: 12) {
                            HStack(spacing: 6) {
                                Image(systemName: "checkmark.circle.fill")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(previewColor)
                                Text(previewName)
                                    .font(.system(size: 13, weight: .medium))
                            }
                            .padding(.horizontal, 12)
                            .frame(height: 28)
                            .background(previewColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: 7, style: .continuous).strokeBorder(previewColor.opacity(0.30), lineWidth: 1))

                            Text("示例日程 · 10:00–11:00")
                                .font(.system(size: 12.5, weight: .medium))
                                .padding(.horizontal, 12)
                                .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)
                                .background(previewColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                                .overlay(alignment: .leading) {
                                    RoundedRectangle(cornerRadius: 2).fill(previewColor).frame(width: 3.5).padding(.vertical, 4).padding(.leading, 3)
                                }
                        }
                    }
                    .padding(14)
                    .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                }
            }
            .padding(22)

            if editing == nil {
                Spacer(minLength: 0)
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: editing == nil ? "创建日历本" : "保存", kind: .primary, size: .compact, action: save)
                    .keyboardShortcut(.defaultAction)
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(.horizontal, LPTheme.Space.xl)
            .padding(.vertical, LPTheme.Space.l)
        }
        .frame(maxWidth: .infinity, maxHeight: editing == nil ? .infinity : nil)
    }

    // MARK: - Third-Party Holiday Presets & Custom .ics Import

    private var thirdPartySubscriptionBody: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    // Section 1: Built-in Country/Region Presets
                    VStack(alignment: .leading, spacing: 10) {
                        Text("节假日日历")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundStyle(.secondary)

                        VStack(spacing: 8) {
                            ForEach(presets) { preset in
                                let existing = subscriptions.first(where: { $0.preset_key == preset.key })
                                let isBusy = busyKey == preset.key
                                HStack(spacing: 12) {
                                    Text(preset.flag)
                                        .font(.system(size: 22))
                                        .frame(width: 28)

                                    VStack(alignment: .leading, spacing: 3) {
                                        HStack(spacing: 6) {
                                            Circle()
                                                .fill(Color(hexString: existing?.color ?? preset.defaultColor))
                                                .frame(width: 7, height: 7)
                                            Text(preset.name)
                                                .font(.system(size: 13, weight: .semibold))
                                                .lineLimit(1)
                                        }
                                        Text(preset.description)
                                            .font(.system(size: 11.5))
                                            .foregroundStyle(.secondary)
                                            .fixedSize(horizontal: false, vertical: true)
                                        if let sub = existing {
                                            Text("已导入 \(sub.synced_years) 年 · 共 \(sub.event_count) 项节假日")
                                                .font(.system(size: 11, weight: .medium))
                                                .foregroundStyle(Color(hex: 0x2E9E83))
                                        }
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)

                                    if isBusy {
                                        ProgressView()
                                            .controlSize(.small)
                                            .frame(width: 68)
                                    } else if let sub = existing {
                                        HStack(spacing: 6) {
                                            LPActionButton(title: "同步", symbol: "arrow.clockwise", kind: .secondary, size: .compact) {
                                                busyKey = preset.key
                                                Task {
                                                    await store.syncCalendarSubscription(sub.id)
                                                    busyKey = nil
                                                }
                                            }
                                            LPIconButton(symbol: "trash", help: "取消订阅并移除") {
                                                busyKey = preset.key
                                                Task {
                                                    await store.unsubscribeCalendar(sub.id)
                                                    busyKey = nil
                                                }
                                            }
                                        }
                                    } else {
                                        LPActionButton(title: "一键导入", symbol: "plus.circle.fill", kind: .primary, size: .compact) {
                                            busyKey = preset.key
                                            Task {
                                                _ = await store.subscribeThirdPartyCalendar(
                                                    presetKey: preset.key,
                                                    name: preset.name,
                                                    color: preset.defaultColor
                                                )
                                                busyKey = nil
                                            }
                                        }
                                    }
                                }
                                .padding(12)
                                .background(ambient.surface(.raised), in: RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                            }
                        }
                    }

                    // Section 2: Custom .ics / webcal:// URL Import
                    VStack(alignment: .leading, spacing: 10) {
                        Text("自定义订阅链接")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundStyle(.secondary)

                        VStack(alignment: .leading, spacing: 10) {
                            LPTextField(
                                placeholder: "https://… 或 webcal://…",
                                text: $customSubUrl,
                                symbol: "link",
                                height: 32
                            )

                            HStack(spacing: 10) {
                                LPTextField(
                                    placeholder: "日历名称（可选）",
                                    text: $customSubName,
                                    symbol: "tag",
                                    height: 32
                                )

                                HStack(spacing: 6) {
                                    ForEach(palette, id: \.self) { hex in
                                        Button { customSubColor = hex } label: {
                                            Circle()
                                                .fill(Color(hexString: hex))
                                                .frame(width: 17, height: 17)
                                                .overlay(Circle().strokeBorder(.white, lineWidth: customSubColor.uppercased() == hex ? 2 : 0))
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }

                            HStack {
                                Spacer()
                                if busyKey == "__custom__" {
                                    ProgressView().controlSize(.small)
                                } else {
                                    LPActionButton(title: "导入链接", symbol: "tray.and.arrow.down.fill", kind: .primary, size: .compact) {
                                        importCustomUrl()
                                    }
                                    .disabled(customSubUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                                }
                            }
                        }
                        .padding(12)
                        .background(ambient.surface(.raised), in: RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                    }

                    if !customSubscriptions.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("已添加的自定义链接订阅")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)
                            ForEach(customSubscriptions) { sub in
                                HStack {
                                    Circle().fill(Color(hexString: sub.color)).frame(width: 8, height: 8)
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(sub.name).font(LPTheme.Typography.calloutEmphasis)
                                        Text("\(sub.synced_years) 年 · \(sub.event_count) 项 · \(sub.url)")
                                            .font(LPTheme.Typography.micro)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                            .truncationMode(.middle)
                                    }
                                    Spacer()
                                    LPActionButton(title: "同步", kind: .secondary, size: .compact) {
                                        Task { await store.syncCalendarSubscription(sub.id) }
                                    }
                                    LPIconButton(symbol: "trash", help: "取消订阅") {
                                        Task { await store.unsubscribeCalendar(sub.id) }
                                    }
                                }
                                .padding(10)
                                .background(ambient.surface(.raised), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                            }
                        }
                    }
                }
                .padding(LPTheme.Space.xl)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack {
                Text("已订阅 \(subscriptions.count) 个第三方日历")
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                LPActionButton(title: "完成", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
            }
            .padding(.horizontal, LPTheme.Space.xl)
            .padding(.vertical, LPTheme.Space.l)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func importCustomUrl() {
        let u = customSubUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !u.isEmpty else { return }
        let n = customSubName.trimmingCharacters(in: .whitespacesAndNewlines)
        let col = customSubColor
        busyKey = "__custom__"
        Task {
            let ok = await store.subscribeThirdPartyCalendar(
                url: u,
                name: n.isEmpty ? "自定义订阅日历" : n,
                color: col
            )
            busyKey = nil
            if ok {
                customSubUrl = ""
                customSubName = ""
            }
        }
    }

    private func save() {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let hex = colorHex
        let selectedType = calendarType
        let editId = editing?.id
        dismiss()
        Task {
            if let editId {
                await store.updateCalendar(editId, patch: [
                    "name": clean,
                    "color": hex,
                    "calendar_type": selectedType.rawValue,
                ])
            } else {
                await store.createCalendar(name: clean, color: hex, calendarType: selectedType)
            }
        }
    }
}

// MARK: - CalDAV Two-Way Sync Configuration Popover (Xiaomi / Apple / DAVx5)

struct CalDAVConfigPopover: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    var onClose: (() -> Void)? = nil

    private var caldavUrl: String {
        store.api?.caldavUrl() ?? "\(store.activeProfile?.serverUrl ?? "http://127.0.0.1:3721")/caldav/"
    }

    private var currentPassword: String {
        store.activeProfile?.apiKey ?? ""
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: LPTheme.Space.s) {
                LPIconTile("calendar.badge.clock", tint: ambient.accent, size: 30)
                Text("CalDAV 同步")
                    .font(LPTheme.Typography.calloutEmphasis)
                Spacer()
                if let onClose {
                    LPIconButton(symbol: "xmark", help: "关闭", size: 24, action: onClose)
                }
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            copyRow(label: "服务器地址", value: caldavUrl, mono: true)
            copyRow(label: "用户名", value: "laplace@local", mono: true)

            VStack(alignment: .leading, spacing: 4) {
                Text("密码")
                    .font(LPTheme.Typography.micro)
                    .foregroundStyle(.secondary)

                HStack(spacing: 8) {
                    Text("••••••••••••••••••••••••")
                        .font(.system(size: 12, design: .monospaced))
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer()
                    LPActionButton(title: "复制密钥", kind: .secondary, size: .compact) {
                        copyText(currentPassword, toast: "已复制账户密钥")
                    }
                }
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
            }

            HStack {
                Text(".ics 订阅")
                    .font(LPTheme.Typography.micro)
                    .foregroundStyle(.secondary)
                Spacer()
                Button("复制订阅链接") {
                    if let url = store.api?.icsFeedUrl() {
                        copyText(url, toast: "已复制 .ics 订阅链接")
                    }
                }
                .font(LPTheme.Typography.captionEmphasis)
                .buttonStyle(.plain)
                .foregroundStyle(ambient.accent)
            }
        }
        .padding(LPTheme.Space.l)
        .frame(width: 400)
        .lpCanvasBackground()
    }

    private func copyRow(label: String, value: String, mono: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label)
                .font(LPTheme.Typography.micro)
                .foregroundStyle(.secondary)
            HStack(spacing: 8) {
                Text(value)
                    .font(mono ? .system(size: 12, design: .monospaced) : LPTheme.Typography.caption)
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .textSelection(.enabled)
                Spacer()
                LPActionButton(title: "复制", kind: .secondary, size: .compact) {
                    copyText(value, toast: "已复制\(label)")
                }
            }
            .padding(.horizontal, 10)
            .frame(height: 32)
            .background(ambient.surface(.inset), in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous))
        }
    }

    private func copyText(_ s: String, toast: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(s, forType: .string)
        store.showToast(toast)
    }
}
