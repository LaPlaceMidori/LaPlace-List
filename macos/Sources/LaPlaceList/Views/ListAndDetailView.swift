import LaPlaceUI
import SwiftUI

// MARK: - Precision Task List View

struct ListAndDetailView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    @AppStorage("today.layoutMode") private var todayLayout: String = "unified"

    @State private var quickText = ""
    @State private var quickAddKind: String = "task" // "task" | "event" (in Today scope)
    @State private var quickTaskHasTodayDate: Bool = true
    @State private var collapsedGroups: Set<String> = []
    @State private var showEmptyTrashConfirm = false
    @State private var nowTick: Date = Date()
    @FocusState private var quickFocused: Bool

    private var isTodayScope: Bool { store.scope == .today }

    private var activeList: TaskListItem? {
        if case .list(let lid) = store.scope { return store.data?.lists.first(where: { $0.id == lid }) }
        return nil
    }

    private var calendars: [CalendarBookItem] {
        CalendarEventHelper.activeCalendars(store.data?.calendars)
    }

    private var todayEvents: [CalendarEventItem] {
        guard isTodayScope else { return [] }
        let all = CalendarEventHelper.events(
            on: nowTick,
            calendars: store.data?.calendars,
            events: store.data?.calendarEvents
        )
        let q = store.searchText.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return all }
        return all.filter {
            $0.title.lowercased().contains(q)
                || $0.location.lowercased().contains(q)
                || $0.notes.lowercased().contains(q)
        }
    }

    private var visibleTodayEvents: [CalendarEventItem] {
        guard !store.showCompleted else { return todayEvents }
        let td = DateHelper.offsetKey(0, from: nowTick)
        return todayEvents.filter { CalendarEventHelper.liveState($0, on: td, now: nowTick) != .past }
    }

    private var pageTitle: String {
        switch store.scope {
        case .today: return "今天"
        case .tomorrow: return "明天"
        case .next7: return "最近 7 天"
        case .all: return "全部任务"
        case .done: return "已完成"
        case .wontdo: return "已放弃"
        case .trash: return "垃圾桶"
        case .list(let lid): return store.data?.lists.first(where: { $0.id == lid })?.name ?? "清单"
        case .tag(let tg): return "#\(tg)"
        case .filter(let fid): return store.data?.filters.first(where: { $0.id == fid })?.name ?? "过滤器"
        }
    }

    private var pageSubtitle: String {
        if store.scope == .trash {
            let cnt = trashTasks.count
            return cnt > 0 ? "\(cnt) 项已删除" : ""
        }
        if store.scope == .today {
            let f = DateFormatter()
            f.locale = Locale(identifier: "zh_CN")
            f.dateFormat = "M月d日 EEEE"
            let dateStr = f.string(from: nowTick)
            let evCnt = visibleTodayEvents.count
            let taskCnt = openTasks.count
            if evCnt == 0 && taskCnt == 0 { return dateStr }
            return "\(dateStr) · \(evCnt) 项日程 · \(taskCnt) 项待办"
        }
        let cnt = openTasks.count
        return cnt > 0 ? "\(cnt) 项待办" : ""
    }

    private var trashTasks: [TaskItem] {
        var list = store.data?.deletedTasks ?? []
        let q = store.searchText.trimmingCharacters(in: .whitespaces).lowercased()
        if !q.isEmpty {
            list = list.filter {
                $0.title.lowercased().contains(q)
                    || $0.content.lowercased().contains(q)
                    || $0.tags.contains(where: { $0.lowercased().contains(q) })
            }
        }
        return list
    }

    private var scopedTasks: [TaskItem] {
        let all = (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.parent_id == nil }
        let tmr = DateHelper.offsetKey(1)
        let next7 = DateHelper.offsetKey(7)
        func due(_ t: TaskItem) -> String { DateHelper.datePart(t.due_date ?? t.start_date) }

        var list: [TaskItem]
        switch store.scope {
        case .today: list = all.filter { TaskTimeHelper.appearsInToday($0, now: nowTick) }
        case .tomorrow: list = all.filter { due($0) == tmr }
        case .next7: list = all.filter { let d = due($0); return d.isEmpty || d <= next7 }
        case .all: list = all
        case .done: list = all.filter { $0.status == "done" || $0.status == "wontdo" }
        case .wontdo: list = all.filter { $0.status == "wontdo" }
        case .trash: list = []
        case .list(let lid): list = all.filter { $0.list_id == lid }
        case .tag(let tg): list = all.filter { $0.tags.contains(tg) }
        case .filter(let fid):
            list = all
            if let flt = store.data?.filters.first(where: { $0.id == fid }), let conds = flt.rules?.conditions {
                let isOr = flt.rules?.logic == "OR"
                list = all.filter { t in
                    let check: (FilterCondition) -> Bool = { c in
                        switch c.field {
                        case "priority": return c.op == "gte" ? t.priority >= c.value.intValue : t.priority == c.value.intValue
                        case "status": return t.status == c.value.stringValue
                        case "tag": return t.tags.contains(c.value.stringValue)
                        case "list_id": return (t.list_id ?? "") == c.value.stringValue
                        default: return true
                        }
                    }
                    return isOr ? conds.contains(where: check) : conds.allSatisfy(check)
                }
            }
        }

        let q = store.searchText.trimmingCharacters(in: .whitespaces).lowercased()
        if !q.isEmpty {
            list = list.filter {
                $0.title.lowercased().contains(q)
                    || $0.content.lowercased().contains(q)
                    || $0.tags.contains(where: { $0.lowercased().contains(q) })
            }
        }

        switch store.sortMode {
        case "priority": return list.sorted { $0.priority > $1.priority }
        case "due": return list.sorted { ($0.due_date ?? $0.start_date ?? "9999") < ($1.due_date ?? $1.start_date ?? "9999") }
        case "title": return list.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        default: return list.sorted { ($0.is_pinned ? 0 : 1) < ($1.is_pinned ? 0 : 1) }
        }
    }

    private var openTasks: [TaskItem] { scopedTasks.filter { $0.status == "todo" } }
    private var closedTasks: [TaskItem] { scopedTasks.filter { $0.status != "todo" } }

    private struct TaskGroup: Identifiable {
        let id: String
        let title: String?
        let items: [TaskItem]
        let isOverdue: Bool
    }

    private var groups: [TaskGroup] {
        let today = DateHelper.todayKey()
        func due(_ t: TaskItem) -> String { DateHelper.datePart(t.due_date ?? t.start_date) }

        if store.scope == .next7 {
            let todayBucket = openTasks.filter { TaskTimeHelper.appearsInToday($0, now: nowTick) }
                .sorted { a, b in
                    let sa = TaskTimeHelper.todaySlot(for: a, now: nowTick)
                    let sb = TaskTimeHelper.todaySlot(for: b, now: nowTick)
                    if sa.sortMinutes != sb.sortMinutes { return sa.sortMinutes < sb.sortMinutes }
                    if sa.subOrder != sb.subOrder { return sa.subOrder < sb.subOrder }
                    return a.priority > b.priority
                }
            let future = openTasks.filter { !TaskTimeHelper.appearsInToday($0, now: nowTick) }
            var out: [TaskGroup] = []
            if !todayBucket.isEmpty {
                out.append(TaskGroup(id: "day_\(today)", title: "今天", items: todayBucket, isOverdue: false))
            }
            let byDay = Dictionary(grouping: future, by: due)
            for key in byDay.keys.sorted() where !key.isEmpty {
                out.append(TaskGroup(id: "day_\(key)", title: DateHelper.friendlyDay(key), items: byDay[key] ?? [], isOverdue: false))
            }
            return out
        }

        let expired = openTasks.filter { TaskTimeHelper.isExpired($0, now: nowTick) }
        let active = openTasks.filter { !TaskTimeHelper.isExpired($0, now: nowTick) }

        var out: [TaskGroup] = []
        if !expired.isEmpty {
            out.append(TaskGroup(id: "overdue", title: "已过期", items: expired, isOverdue: true))
        }
        if !active.isEmpty {
            let title: String? = expired.isEmpty ? nil : "待办"
            out.append(TaskGroup(id: "main", title: title, items: active, isOverdue: false))
        }
        return out
    }

    private var isDoneScope: Bool { store.scope == .done || store.scope == .wontdo }
    private var isTrashScope: Bool { store.scope == .trash }

    private enum TodayStreamEntry: Identifiable {
        case event(CalendarEventItem, Int)
        case task(TaskItem, TodayTaskSlot)

        var id: String {
            switch self {
            case .event(let ev, _): return "ev_\(ev.id)"
            case .task(let t, _): return "tk_\(t.id)"
            }
        }

        var sortMinutes: Int {
            switch self {
            case .event(_, let mins): return mins
            case .task(_, let slot): return slot.sortMinutes
            }
        }

        var kindOrder: Int {
            switch self {
            case .event: return 0
            case .task: return 1
            }
        }

        var subOrder: Int {
            switch self {
            case .event: return 0
            case .task(_, let slot): return slot.subOrder
            }
        }
    }

    private var calendarMap: [String: CalendarBookItem] {
        CalendarEventHelper.calendarLookup(store.data?.calendars)
    }

    private var pinnedTodaySpecialEvents: [CalendarEventItem] {
        guard isTodayScope else { return [] }
        return visibleTodayEvents.filter { CalendarEventHelper.isPinnedSpecial($0, calendarMap: calendarMap) }
    }

    var body: some View {
        VStack(spacing: 0) {
            headerBar

            // Pinned top special-date strip in Today scope (ONLY holiday & special calendars)
            if isTodayScope && !pinnedTodaySpecialEvents.isEmpty {
                let today = DateHelper.offsetKey(0, from: nowTick)
                VStack(spacing: 4) {
                    ForEach(pinnedTodaySpecialEvents) { ev in
                        TodayScheduleRow(
                            event: ev,
                            calendars: calendars,
                            liveState: CalendarEventHelper.liveState(ev, on: today, now: nowTick),
                            isSelected: store.selectedEventId == ev.id
                        ) {
                            store.selectedTaskId = nil
                            if store.selectedEventId == ev.id && store.showInspector {
                                store.selectedEventId = nil
                            } else {
                                store.selectedEventId = ev.id
                                store.showInspector = true
                            }
                        }
                    }
                }
                .padding(.horizontal, LPListTheme.pagePadding)
                .padding(.vertical, LPTheme.Space.s)
                Divider()
            }

            ScrollViewReader { scrollProxy in
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: 0) {
                        if !isTodayScope && !isDoneScope && !isTrashScope {
                            quickAddBar
                                .padding(.top, 20)
                                .padding(.bottom, 8)
                        } else {
                            Spacer().frame(height: 12)
                        }

                        if isTrashScope {
                            if trashTasks.isEmpty {
                                emptyPlaceholder(
                                    title: store.searchText.isEmpty ? "垃圾桶为空" : "无匹配项",
                                    subtitle: "",
                                    symbol: "trash"
                                )
                            } else {
                                trashBlock(trashTasks)
                            }
                        } else if isDoneScope {
                            if closedTasks.isEmpty {
                                emptyPlaceholder(title: "暂无已完成任务", subtitle: "")
                            } else {
                                taskBlock(closedTasks)
                            }
                        } else if isTodayScope {
                            todayUnifiedBody
                        } else if openTasks.isEmpty && (!store.showCompleted || closedTasks.isEmpty) {
                            emptyPlaceholder(
                                title: store.searchText.isEmpty ? "暂无待办" : "无匹配任务",
                                subtitle: ""
                            )
                        } else {
                            if store.showCompleted && !closedTasks.isEmpty {
                                groupHeader(id: "completed", title: "已完成", count: closedTasks.count, isOverdue: false)
                                    .padding(.top, 8)
                                    .padding(.bottom, 4)

                                if !collapsedGroups.contains("completed") {
                                    taskBlock(closedTasks)
                                        .opacity(0.55)
                                }
                            }

                            Color.clear.frame(height: 1).id("first_active_anchor")

                            ForEach(groups) { g in
                                if let title = g.title {
                                    groupHeader(id: g.id, title: title, count: g.items.count, isOverdue: g.isOverdue)
                                        .padding(.top, 14)
                                        .padding(.bottom, 4)

                                    if !collapsedGroups.contains(g.id) {
                                        taskBlock(g.items)
                                    }
                                } else {
                                    Spacer().frame(height: 8)
                                    taskBlock(g.items)
                                }
                            }
                        }

                        Spacer().frame(height: 36)
                    }
                    .padding(.horizontal, LPListTheme.pagePadding)
                }
                .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
                .contentShape(Rectangle())
                .onTapGesture {
                    quickFocused = false
                }
                .onAppear {
                    DispatchQueue.main.async {
                        scrollProxy.scrollTo("first_active_anchor", anchor: .top)
                    }
                }
                .onChange(of: store.scope) { _, _ in
                    DispatchQueue.main.async {
                        scrollProxy.scrollTo("first_active_anchor", anchor: .top)
                    }
                }
            }
        }
        .lpCanvasBackground()
        .onReceive(Timer.publish(every: 30, on: .main, in: .common).autoconnect()) { tick in
            nowTick = tick
        }
        .onChange(of: store.focusQuickAdd) { _, v in
            if v {
                quickFocused = true
                store.focusQuickAdd = false
            }
        }
        .onExitCommand {
            if store.selectedTaskId != nil {
                store.selectedTaskId = nil
            } else if store.selectedEventId != nil {
                store.selectedEventId = nil
            }
        }
        .onDeleteCommand {
            if let id = store.selectedTaskId {
                Task { await store.deleteTask(id) }
            }
        }
        .confirmationDialog(
            "确定清空垃圾桶吗？",
            isPresented: $showEmptyTrashConfirm,
            titleVisibility: .visible
        ) {
            Button("彻底清空", role: .destructive) {
                Task { await store.emptyTrash() }
            }
        } message: {
            Text("垃圾桶中的所有项目将被永久删除，无法恢复。")
        }
    }

    // MARK: - Unified Today Body (Calendar Schedule + Tasks Together)

    @ViewBuilder
    private var todayUnifiedBody: some View {
        let today = DateHelper.offsetKey(0, from: nowTick)
        let part = CalendarEventHelper.partitionDaySchedule(
            events: visibleTodayEvents,
            calendars: store.data?.calendars,
            dayKey: today,
            now: nowTick
        )
        let pastEvs = part.pastNormal
        let activeEvs = part.activeNormal
        let sortedTodayTasks: [(TaskItem, TodayTaskSlot)] = openTasks
            .map { ($0, TaskTimeHelper.todaySlot(for: $0, now: nowTick)) }
            .sorted { a, b in
                if a.1.sortMinutes != b.1.sortMinutes { return a.1.sortMinutes < b.1.sortMinutes }
                if a.1.subOrder != b.1.subOrder { return a.1.subOrder < b.1.subOrder }
                if a.0.is_pinned != b.0.is_pinned { return a.0.is_pinned && !b.0.is_pinned }
                if a.0.priority != b.0.priority { return a.0.priority > b.0.priority }
                return (a.0.created_at ?? "") < (b.0.created_at ?? "")
            }
        let isEmptyAll = part.pinnedSpecial.isEmpty && part.orderedNormal.isEmpty && sortedTodayTasks.isEmpty && (!store.showCompleted || closedTasks.isEmpty)

        if isEmptyAll {
            let hasHiddenCompleted = !store.showCompleted && (!todayEvents.isEmpty || !closedTasks.isEmpty)
            emptyPlaceholder(
                title: store.searchText.isEmpty
                    ? (hasHiddenCompleted ? "今日已全部完成" : "今天暂无安排")
                    : "无匹配项",
                subtitle: "",
                symbol: "sun.max"
            )
        } else if todayLayout == "grouped" {
            // Grouped Mode: Ended/completed above viewport -> First active anchor -> Active schedules -> Active tasks
            if store.showCompleted && (!pastEvs.isEmpty || !closedTasks.isEmpty) {
                VStack(spacing: 4) {
                    if !pastEvs.isEmpty {
                        scheduleBlock(pastEvs, dayKey: today)
                            .opacity(0.55)
                    }
                    if !closedTasks.isEmpty {
                        taskBlock(closedTasks)
                            .opacity(0.55)
                    }
                }
                .padding(.bottom, 10)
            }

            Color.clear.frame(height: 1).id("first_active_anchor")

            if !activeEvs.isEmpty {
                groupHeader(id: "today_events", title: "今日日程", count: activeEvs.count, isOverdue: false)
                    .padding(.top, 8)
                    .padding(.bottom, 6)
                if !collapsedGroups.contains("today_events") {
                    scheduleBlock(activeEvs, dayKey: today)
                }
            }

            if !sortedTodayTasks.isEmpty {
                groupHeader(id: "today_tasks", title: "今日待办", count: sortedTodayTasks.count, isOverdue: false)
                    .padding(.top, 16)
                    .padding(.bottom, 6)
                if !collapsedGroups.contains("today_tasks") {
                    VStack(spacing: 5) {
                        ForEach(sortedTodayTasks, id: \.0.id) { t, slot in
                            TodayStreamTaskRow(
                                task: t,
                                slot: slot,
                                isSelected: store.selectedTaskId == t.id
                            ) {
                                store.selectedEventId = nil
                                if store.selectedTaskId == t.id && store.showInspector {
                                    store.selectedTaskId = nil
                                } else {
                                    store.selectedTaskId = t.id
                                    store.showInspector = true
                                }
                            }
                            .contextMenu { TaskContextMenu(task: t) }
                        }
                    }
                }
            }
        } else {
            // Default Unified Chronological Stream:
            // Ended timed schedules + completed tasks grayed out ABOVE viewport -> first_active_anchor -> active stream
            let endedEventEntries: [TodayStreamEntry] = store.showCompleted
                ? pastEvs.map { .event($0, CalendarEventHelper.sortMinutes($0)) }
                : []
            let endedTaskEntries: [TodayStreamEntry] = store.showCompleted
                ? closedTasks.map { .task($0, TaskTimeHelper.todaySlot(for: $0, now: nowTick)) }
                : []
            let endedStream: [TodayStreamEntry] = (endedEventEntries + endedTaskEntries).sorted { $0.sortMinutes < $1.sortMinutes }

            let activeEventEntries: [TodayStreamEntry] = activeEvs.map { .event($0, CalendarEventHelper.sortMinutes($0)) }
            let activeTaskEntries: [TodayStreamEntry] = sortedTodayTasks.map { .task($0.0, $0.1) }
            let activeStream: [TodayStreamEntry] = (activeEventEntries + activeTaskEntries).sorted { a, b in
                if a.sortMinutes != b.sortMinutes { return a.sortMinutes < b.sortMinutes }
                if a.kindOrder != b.kindOrder { return a.kindOrder < b.kindOrder }
                if a.subOrder != b.subOrder { return a.subOrder < b.subOrder }
                switch (a, b) {
                case (.event(let ea, _), .event(let eb, _)):
                    return ea.end_at < eb.end_at
                case (.task(let ta, _), .task(let tb, _)):
                    if ta.is_pinned != tb.is_pinned { return ta.is_pinned && !tb.is_pinned }
                    if ta.priority != tb.priority { return ta.priority > tb.priority }
                    return (ta.created_at ?? "") < (tb.created_at ?? "")
                default:
                    return a.kindOrder < b.kindOrder
                }
            }

            if !endedStream.isEmpty {
                VStack(spacing: 5) {
                    ForEach(endedStream) { entry in
                        todayStreamEntryRow(entry, today: today)
                    }
                }
                .opacity(0.55)
                .padding(.bottom, 8)
            }

            Color.clear.frame(height: 1).id("first_active_anchor")

            if !activeStream.isEmpty {
                VStack(spacing: 5) {
                    ForEach(activeStream) { entry in
                        todayStreamEntryRow(entry, today: today)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func todayStreamEntryRow(_ entry: TodayStreamEntry, today: String) -> some View {
        switch entry {
        case .event(let ev, _):
            TodayScheduleRow(
                event: ev,
                calendars: calendars,
                liveState: CalendarEventHelper.liveState(ev, on: today, now: nowTick),
                isSelected: store.selectedEventId == ev.id
            ) {
                store.selectedTaskId = nil
                if store.selectedEventId == ev.id && store.showInspector {
                    store.selectedEventId = nil
                } else {
                    store.selectedEventId = ev.id
                    store.showInspector = true
                }
            }
        case .task(let t, let slot):
            TodayStreamTaskRow(
                task: t,
                slot: slot,
                isSelected: store.selectedTaskId == t.id
            ) {
                store.selectedEventId = nil
                if store.selectedTaskId == t.id && store.showInspector {
                    store.selectedTaskId = nil
                } else {
                    store.selectedTaskId = t.id
                    store.showInspector = true
                }
            }
            .contextMenu { TaskContextMenu(task: t) }
        }
    }

    private func scheduleBlock(_ items: [CalendarEventItem], dayKey: String) -> some View {
        VStack(spacing: 4) {
            ForEach(items) { ev in
                TodayScheduleRow(
                    event: ev,
                    calendars: calendars,
                    liveState: CalendarEventHelper.liveState(ev, on: dayKey, now: nowTick),
                    isSelected: store.selectedEventId == ev.id
                ) {
                    store.selectedTaskId = nil
                    if store.selectedEventId == ev.id && store.showInspector {
                        store.selectedEventId = nil
                    } else {
                        store.selectedEventId = ev.id
                        store.showInspector = true
                    }
                }
            }
        }
    }

    // MARK: - Header Bar (Native In-Canvas Workspace Header)

    private var headerBar: some View {
        LPWorkspaceHeader(title: pageTitle, subtitle: pageSubtitle) {
            if isTodayScope {
                LPSegmented(
                    selection: $todayLayout,
                    options: [
                        LPSegmentedOption("unified", "统一时间流", systemImage: "clock"),
                        LPSegmentedOption("grouped", "分组视图", systemImage: "rectangle.grid.1x2"),
                    ],
                    fill: false
                )
            } else if let l = activeList, l.kind == "task" {
                LPSegmented(
                    selection: Binding(
                        get: { store.activeModule },
                        set: { m in
                            store.activeModule = m
                            Task { await store.updateList(l.id, patch: ["view_mode": m.rawValue]) }
                        }
                    ),
                    options: [
                        LPSegmentedOption(.list, "列表", systemImage: "list.bullet"),
                        LPSegmentedOption(.kanban, "看板", systemImage: "rectangle.split.3x1"),
                    ],
                    fill: false
                )
            }
        } trailing: {
            LPSearchField(
                text: $store.searchText,
                placeholder: isTrashScope ? "搜索垃圾桶…" : (isTodayScope ? "搜索日程与任务…" : "搜索任务…"),
                width: 176
            )

            if isTrashScope {
                if !trashTasks.isEmpty {
                    LPActionButton(title: "清空垃圾桶", symbol: "trash", kind: .secondary, size: .compact) {
                        showEmptyTrashConfirm = true
                    }
                }
            } else {
                Menu {
                    Picker("排序方式", selection: $store.sortMode) {
                        Text("默认排序").tag("default")
                        Text("按截止时间").tag("due")
                        Text("按优先级").tag("priority")
                        Text("按名称").tag("title")
                    }
                    .pickerStyle(.inline)
                    Divider()
                    Toggle("显示已完成", isOn: $store.showCompleted)
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.up.arrow.down")
                            .font(.system(size: 11.5, weight: .medium))
                        Text(sortLabel)
                            .font(LPTheme.Typography.captionEmphasis)
                    }
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 10)
                    .frame(height: 28)
                    .background(
                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                            .fill(ambient.surface(.inset))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                            .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                    )
                }
                .menuIndicator(.hidden)
                .buttonStyle(.plain)
                .fixedSize()

                if !isTodayScope && !isDoneScope {
                    LPActionButton(title: "新建", symbol: "plus", kind: .primary, size: .compact) {
                        if !quickText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            submitQuickAdd()
                        } else {
                            let lid = activeList?.id
                            let defaultDue: String? = {
                                switch store.scope {
                                case .next7: return DateHelper.todayKey()
                                case .tomorrow: return DateHelper.offsetKey(1)
                                default: return nil
                                }
                            }()
                            store.selectedEventId = nil
                            Task {
                                await store.createAndSelectTask(title: "新任务", listId: lid, dueDate: defaultDue)
                            }
                        }
                    }
                }
            }
        }
    }

    private var sortLabel: String {
        switch store.sortMode {
        case "due": return "时间"
        case "priority": return "优先级"
        case "title": return "名称"
        default: return "排序"
        }
    }

    // MARK: - Tactile Quick-Add Bar (Supports Instant Task or Today Schedule Creation)

    private var quickAddBar: some View {
        let shape = RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
        return HStack(spacing: LPTheme.Space.s) {
            if isTodayScope {
                Button {
                    withAnimation(LPTheme.Motion.snappy) {
                        quickAddKind = quickAddKind == "task" ? "event" : "task"
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: quickAddKind == "event" ? "calendar" : "checkmark.circle")
                            .font(.system(size: 11.5, weight: .semibold))
                        Text(quickAddKind == "event" ? "日程" : "待办")
                            .font(LPTheme.Typography.micro)
                    }
                    .foregroundStyle(quickAddKind == "event" ? LPTheme.info : ambient.accent)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(
                        (quickAddKind == "event" ? LPTheme.info : ambient.accent).opacity(0.12),
                        in: RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous)
                    )
                }
                .buttonStyle(.plain)
                .help("点击切换快速新建「待办任务」或「今日日程」")

                if quickAddKind == "task" {
                    Button {
                        withAnimation(LPTheme.Motion.snappy) {
                            quickTaskHasTodayDate.toggle()
                        }
                    } label: {
                        Text(quickTaskHasTodayDate ? "今日 24:00前" : "无截止日期")
                            .font(LPTheme.Typography.micro)
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 4)
                            .background(Color.primary.opacity(0.055), in: RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .help("点击切换默认截止模式：今日 24:00 前截止或无截止日期")
                }
            } else {
                Image(systemName: "plus")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundStyle(quickFocused ? ambient.accent : .secondary)
                    .frame(width: 17)
            }

            TextField(
                isTodayScope && quickAddKind == "event"
                    ? "添加今日日程…"
                    : "添加任务…",
                text: $quickText
            )
            .textFieldStyle(.plain)
            .font(LPTheme.Typography.body)
            .focused($quickFocused)
            .onSubmit(submitQuickAdd)

            if !quickText.trimmingCharacters(in: .whitespaces).isEmpty {
                Button(action: submitQuickAdd) {
                    Text("回车添加 ↵")
                        .font(LPTheme.Typography.micro)
                        .foregroundStyle(ambient.accent)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(ambient.accentTintFill, in: RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous))
                }
                .buttonStyle(.plain)
            } else {
                HStack(spacing: 2) {
                    LPKeyCap("⌘")
                    LPKeyCap("N")
                }
            }
        }
        .padding(.horizontal, LPTheme.Space.m)
        .frame(height: 42)
        .background(shape.fill(ambient.surface(.inset)))
        .overlay(
            shape.strokeBorder(
                quickFocused ? ambient.accent.opacity(0.65) : ambient.hairline,
                lineWidth: quickFocused ? 1.25 : ambient.hairlineWidth
            )
        )
        .shadow(color: quickFocused && !ambient.flatDepth ? ambient.accent.opacity(0.12) : .clear, radius: 6, y: 2)
        .lpAnimation(LPTheme.Motion.hover, value: quickFocused)
    }

    // MARK: - Group Header & Task Rows

    private func groupHeader(id: String, title: String, count: Int, isOverdue: Bool) -> some View {
        let collapsed = collapsedGroups.contains(id)
        return Button {
            withAnimation(LPTheme.Motion.snappy) {
                if collapsed { collapsedGroups.remove(id) } else { collapsedGroups.insert(id) }
            }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: collapsed ? "chevron.right" : "chevron.down")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(.tertiary)
                    .frame(width: 12)

                Text(title)
                    .font(LPTheme.Typography.captionEmphasis)
                    .foregroundStyle(isOverdue ? LPTheme.danger : .secondary)

                Text("\(count)")
                    .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                    .foregroundStyle(.tertiary)

                Spacer()
            }
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func taskBlock(_ items: [TaskItem]) -> some View {
        VStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element.id) { idx, t in
                TaskRow(
                    task: t,
                    isSelected: store.selectedTaskId == t.id,
                    showDivider: idx < items.count - 1
                ) {
                    store.selectedEventId = nil
                    if store.selectedTaskId == t.id && store.showInspector {
                        store.selectedTaskId = nil
                    } else {
                        store.selectedTaskId = t.id
                        store.showInspector = true
                    }
                }
                .contextMenu { TaskContextMenu(task: t) }
            }
        }
    }

    private func trashBlock(_ items: [TaskItem]) -> some View {
        VStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element.id) { idx, t in
                TrashTaskRow(task: t, showDivider: idx < items.count - 1)
            }
        }
    }

    private func emptyPlaceholder(title: String, subtitle: String, symbol: String = "checkmark.circle") -> some View {
        LPEmptyState(
            systemImage: symbol,
            title: title,
            message: subtitle
        )
        .padding(.vertical, LPTheme.Space.xl)
    }

    private func submitQuickAdd() {
        let txt = quickText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !txt.isEmpty else { return }
        quickText = ""

        if isTodayScope && quickAddKind == "event" {
            let parsed = Self.parseQuickTodayEvent(txt)
            let calId = calendars.first?.id ?? "cal_default"
            Task {
                await store.createCalendarEvent(
                    title: parsed.title,
                    calendarId: calId,
                    startAt: parsed.startAt,
                    endAt: parsed.endAt,
                    isAllDay: parsed.isAllDay
                )
            }
            quickFocused = true
            return
        }

        let listId: String? = {
            if case .list(let lid) = store.scope { return lid }
            return nil
        }()
        let defaultDue: String? = {
            switch store.scope {
            case .today: return quickTaskHasTodayDate ? DateHelper.todayKey() : nil
            case .next7: return DateHelper.todayKey()
            case .tomorrow: return DateHelper.offsetKey(1)
            default: return nil
            }
        }()
        Task { await store.quickAddTask(txt, listId: listId, defaultDue: defaultDue) }
        quickFocused = true
    }

    private static func parseQuickTodayEvent(_ raw: String) -> (title: String, startAt: String, endAt: String, isAllDay: Bool) {
        let today = DateHelper.todayKey()
        let parts = raw.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: true)
        if let first = parts.first {
            let token = String(first).replacingOccurrences(of: "：", with: ":").replacingOccurrences(of: "—", with: "-").replacingOccurrences(of: "–", with: "-")
            let rangeParts = token.split(separator: "-")
            if rangeParts.count == 2,
               let (sh, sm) = parseHm(String(rangeParts[0])),
               let (eh, em) = parseHm(String(rangeParts[1])),
               parts.count == 2 {
                let sStr = String(format: "%@T%02d:%02d:00", today, sh, sm)
                let endDay = (eh < sh || (eh == sh && em < sm)) ? DateHelper.offsetKey(1) : today
                let eStr = String(format: "%@T%02d:%02d:00", endDay, eh, em)
                return (String(parts[1]).trimmingCharacters(in: .whitespaces), sStr, eStr, false)
            } else if rangeParts.count == 1,
                      let (sh, sm) = parseHm(token),
                      parts.count == 2 {
                let sStr = String(format: "%@T%02d:%02d:00", today, sh, sm)
                let endHour = (sh + 1) % 24
                let endDay = (sh + 1 >= 24) ? DateHelper.offsetKey(1) : today
                let eStr = String(format: "%@T%02d:%02d:00", endDay, endHour, sm)
                return (String(parts[1]).trimmingCharacters(in: .whitespaces), sStr, eStr, false)
            }
        }
        let nextH = max(8, min(22, Calendar.current.component(.hour, from: Date()) + 1))
        let sStr = String(format: "%@T%02d:00:00", today, nextH)
        let eStr = String(format: "%@T%02d:00:00", today, min(23, nextH + 1))
        return (raw, sStr, eStr, false)
    }

    private static func parseHm(_ s: String) -> (Int, Int)? {
        let segs = s.split(separator: ":")
        guard segs.count == 2,
              let h = Int(segs[0]), (0...23).contains(h),
              let m = Int(segs[1]), (0...59).contains(m) else { return nil }
        return (h, m)
    }
}

// MARK: - Today Unified Schedule Row (No Checkbox — Distinct Calendar Schedule Block)

struct TodayScheduleRow: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let event: CalendarEventItem
    let calendars: [CalendarBookItem]
    let liveState: EventLiveState
    let isSelected: Bool
    let onSelect: () -> Void

    @State private var hovering = false

    private var calendarBook: CalendarBookItem? {
        calendars.first(where: { $0.id == event.calendar_id })
    }

    private var calColor: Color {
        if let c = calendarBook?.color { return Color(hexString: c) }
        return LPTheme.info
    }

    private var isOngoing: Bool { liveState == .ongoing }
    private var isPast: Bool { liveState == .past }

    private var subtitleLine: String {
        let loc = event.location.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = event.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        let validNote = (note == event.title) ? "" : note
        if !loc.isEmpty && !validNote.isEmpty { return "\(loc) · \(validNote)" }
        if !loc.isEmpty { return loc }
        return validNote
    }

    private var bgFill: Color {
        if isSelected { return calColor.opacity(0.14) }
        if isOngoing { return calColor.opacity(0.08) }
        if hovering { return LPTheme.Surface.hover }
        return ambient.surface(.raised)
    }

    private var borderStroke: Color {
        if isSelected { return calColor.opacity(0.45) }
        if isOngoing { return calColor.opacity(0.28) }
        return ambient.hairline
    }

    var body: some View {
        let sub = subtitleLine
        HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 2, style: .continuous)
                .fill(calColor)
                .frame(width: 4, height: sub.isEmpty ? 22 : 34)

            Text(CalendarEventHelper.timeRangeText(event))
                .font(.system(size: 12.5, weight: isOngoing ? .semibold : .medium, design: .monospaced))
                .monospacedDigit()
                .foregroundStyle(isOngoing ? calColor : (isPast ? Color.secondary.opacity(0.65) : Color.secondary))
                .frame(minWidth: 112, alignment: .leading)
                .fixedSize(horizontal: true, vertical: false)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 8) {
                    Text(event.title)
                        .font(.system(size: 14, weight: isOngoing || isSelected ? .semibold : .medium))
                        .foregroundStyle(isPast ? .secondary : .primary)
                        .lineLimit(1)

                    if isOngoing {
                        HStack(spacing: 4) {
                            Circle()
                                .fill(calColor)
                                .frame(width: 5.5, height: 5.5)
                            Text("进行中")
                                .font(.system(size: 11, weight: .semibold))
                        }
                        .foregroundStyle(calColor)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(calColor.opacity(0.14), in: Capsule())
                    }
                }

                if !sub.isEmpty {
                    Text(sub)
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 10)

            HStack(spacing: 8) {
                if let rep = event.repeatRule {
                    HStack(spacing: 3) {
                        Image(systemName: "repeat")
                            .font(.system(size: 10.5))
                        if let u = rep.until, u.count >= 10 {
                            Text("至 \(String(u.prefix(10)))")
                                .font(LPTheme.Typography.micro)
                                .monospacedDigit()
                        }
                    }
                    .foregroundStyle(.tertiary)
                }

                HStack(spacing: 4) {
                    Image(systemName: "calendar")
                        .font(.system(size: 10))
                    Text(calendarBook?.name ?? "日程")
                        .font(.system(size: 11.5, weight: .medium))
                        .lineLimit(1)
                }
                .foregroundStyle(isOngoing ? calColor : .secondary)
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(calColor.opacity(0.10), in: Capsule())
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, sub.isEmpty ? 9 : 8)
        .frame(minHeight: 44)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .fill(bgFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .strokeBorder(borderStroke, lineWidth: isSelected ? 1.0 : ambient.hairlineWidth)
        )
        .opacity(isPast && !isSelected && !hovering ? 0.68 : 1.0)
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .onHover { hovering = $0 }
        .contextMenu {
            Button("查看 / 编辑日程详情") {
                store.selectedTaskId = nil
                store.selectedEventId = event.id
                store.showInspector = true
            }
            Button("在日历视图中打开") {
                store.selectedTaskId = nil
                store.selectedEventId = event.id
                store.showInspector = true
                store.sidebarSelection = .tool(.calendar)
            }
            Divider()
            Button("删除日程", role: .destructive) {
                let eid = event.id
                Task { await store.deleteCalendarEvent(eid) }
            }
        }
    }
}

// MARK: - Today Unified Stream Task Row (Aligned Left Time Rail + Checkable Checkbox + Expired / No-Deadline Badges)

struct TodayStreamTaskRow: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let task: TaskItem
    let slot: TodayTaskSlot
    let isSelected: Bool
    let onSelect: () -> Void

    @State private var hovering = false

    private let expiredRed = LPTheme.danger

    private var listTag: (name: String, color: Color)? {
        guard let lid = task.list_id,
              let l = store.data?.lists.first(where: { $0.id == lid }) else { return nil }
        return (l.name, LPListTheme.listColor(l))
    }

    private var bgFill: Color {
        if isSelected { return ambient.accentSelectionFill }
        if slot.isExpired { return expiredRed.opacity(hovering ? 0.08 : 0.05) }
        if hovering { return LPTheme.Surface.hover }
        return ambient.surface(.raised)
    }

    private var borderStroke: Color {
        if isSelected { return ambient.accent.opacity(0.48) }
        if slot.isExpired { return expiredRed.opacity(0.32) }
        return ambient.hairline
    }

    var body: some View {
        let notePreview = task.content.trimmingCharacters(in: .whitespacesAndNewlines)
        HStack(spacing: 12) {
            PriorityCheckbox(priority: task.priority, status: task.status, size: 17.5) {
                let next = task.status == "todo" ? "done" : "todo"
                Task { await store.updateTask(task.id, patch: ["status": next]) }
            }
            .frame(width: 18)

            Text(slot.timeLabel)
                .font(.system(size: 12.5, weight: slot.isExpired ? .semibold : .medium, design: .monospaced))
                .monospacedDigit()
                .foregroundStyle(slot.isExpired ? expiredRed : Color.secondary)
                .frame(minWidth: 98, alignment: .leading)
                .fixedSize(horizontal: true, vertical: false)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 7) {
                    Text(task.title)
                        .font(.system(size: 14, weight: isSelected ? .semibold : .medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)

                    if slot.isExpired {
                        HStack(spacing: 4) {
                            Image(systemName: "exclamationmark.circle.fill")
                                .font(.system(size: 10))
                            Text(slot.expiredDetail.map { "已过期 · \($0)" } ?? "已过期")
                                .font(.system(size: 11, weight: .semibold))
                        }
                        .foregroundStyle(expiredRed)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(expiredRed.opacity(0.13), in: Capsule())
                    } else if slot.isNoDeadline {
                        Text("无截止日期")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.primary.opacity(0.055), in: Capsule())
                    }
                }

                if !notePreview.isEmpty {
                    Text(notePreview)
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 10)

            HStack(spacing: 8) {
                if task.is_pinned {
                    Image(systemName: "pin.fill")
                        .font(.system(size: 10))
                        .foregroundStyle(store.accentColor)
                }
                if task.repeatRule != nil {
                    Image(systemName: "repeat")
                        .font(.system(size: 10.5))
                        .foregroundStyle(.tertiary)
                }
                if !task.checklist.isEmpty {
                    Text("\(task.checklist.filter(\.done).count)/\(task.checklist.count)")
                        .font(.system(size: 11.5))
                        .monospacedDigit()
                        .foregroundStyle(.tertiary)
                }
                if let lt = listTag {
                    HStack(spacing: 4) {
                        Circle().fill(lt.color).frame(width: 5.5, height: 5.5)
                        Text(lt.name)
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }

                HStack(spacing: 4) {
                    Image(systemName: "checkmark.circle")
                        .font(.system(size: 10))
                    Text("待办")
                        .font(.system(size: 11.5, weight: .medium))
                }
                .foregroundStyle(store.accentColor)
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(store.accentColor.opacity(0.10), in: Capsule())
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, notePreview.isEmpty ? 9 : 8)
        .frame(minHeight: 44)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .fill(bgFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .strokeBorder(borderStroke, lineWidth: isSelected ? 1.0 : ambient.hairlineWidth)
        )
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .onHover { hovering = $0 }
    }
}

// MARK: - Precision Task Row (Checkbox locked at rail, Date locked at trailing)

struct TaskRow: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let task: TaskItem
    let isSelected: Bool
    var showDivider: Bool = true
    let onSelect: () -> Void

    @State private var hovering = false

    private var isClosed: Bool { task.status != "todo" }

    private var badgeInfo: (text: String, isExpired: Bool, isNoDeadline: Bool) {
        TaskTimeHelper.listBadge(for: task)
    }

    private var listTag: (name: String, color: Color)? {
        if case .list = store.scope { return nil }
        guard let lid = task.list_id,
              let l = store.data?.lists.first(where: { $0.id == lid }) else { return nil }
        return (l.name, LPListTheme.listColor(l))
    }

    var body: some View {
        let info = badgeInfo
        VStack(spacing: 0) {
            HStack(spacing: 11) {
                PriorityCheckbox(priority: task.priority, status: task.status, size: 17.5) {
                    let next = task.status == "todo" ? "done" : "todo"
                    Task { await store.updateTask(task.id, patch: ["status": next]) }
                }

                Text(task.title)
                    .font(.system(size: 14, weight: isSelected ? .medium : .regular))
                    .lineLimit(1)
                    .strikethrough(isClosed, color: .secondary.opacity(0.7))
                    .foregroundStyle(isClosed ? .secondary : .primary)

                if info.isExpired && !isClosed {
                    LPStatusBadge("已过期", status: .error)
                }

                Spacer(minLength: 12)

                // Quiet trailing metadata cluster
                HStack(spacing: 8) {
                    if task.is_pinned {
                        Image(systemName: "pin.fill")
                            .font(.system(size: 10))
                            .foregroundStyle(store.accentColor)
                    }
                    if task.repeatRule != nil {
                        Image(systemName: "repeat")
                            .font(.system(size: 10.5))
                            .foregroundStyle(.tertiary)
                    }
                    if !task.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Image(systemName: "text.alignleft")
                            .font(.system(size: 10.5))
                            .foregroundStyle(.tertiary)
                    }
                    if !task.checklist.isEmpty {
                        Text("\(task.checklist.filter(\.done).count)/\(task.checklist.count)")
                            .font(.system(size: 11.5))
                            .monospacedDigit()
                            .foregroundStyle(.tertiary)
                    }
                    if let lt = listTag, !isClosed {
                        HStack(spacing: 4) {
                            Circle().fill(lt.color).frame(width: 5.5, height: 5.5)
                            Text(lt.name)
                                .font(.system(size: 11.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    if !isClosed {
                        Text(info.text)
                            .font(LPTheme.Typography.numeric(12, weight: info.isExpired ? .medium : .regular))
                            .foregroundStyle(
                                info.isExpired
                                    ? LPTheme.danger
                                    : (info.isNoDeadline ? Color.secondary.opacity(0.65) : Color.secondary)
                            )
                    }
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 42)
            .background(
                RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                    .fill(
                        isSelected
                            ? ambient.accentSelectionFill
                            : (hovering ? LPTheme.Surface.hover : Color.clear)
                    )
            )
            .padding(.horizontal, -10)
            .contentShape(Rectangle())
            .onTapGesture(perform: onSelect)
            .onHover { hovering = $0 }

            if showDivider {
                Rectangle()
                    .fill(ambient.hairline.opacity(isSelected ? 0 : 0.8))
                    .frame(height: ambient.hairlineWidth)
                    .padding(.leading, 28)
            }
        }
    }
}

// MARK: - Trash Row

private struct TrashTaskRow: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let task: TaskItem
    let showDivider: Bool
    @State private var hovering = false

    private var listName: String {
        guard let lid = task.list_id else { return "全部任务" }
        return store.data?.lists.first(where: { $0.id == lid })?.name ?? "全部任务"
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 11) {
                Image(systemName: "trash")
                    .font(.system(size: 13.5))
                    .foregroundStyle(.tertiary)
                    .frame(width: 17)

                Text(task.title.isEmpty ? "无标题" : task.title)
                    .font(.system(size: 13.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)

                Spacer(minLength: 12)

                Text(listName)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.tertiary)

                HStack(spacing: 6) {
                    LPActionButton(title: "恢复", kind: .secondary, size: .compact) {
                        Task { await store.restoreTask(task.id) }
                    }
                    LPActionButton(title: "彻底删除", kind: .subtle, size: .compact) {
                        Task { await store.permanentlyDeleteTask(task.id) }
                    }
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 42)
            .background(
                RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                    .fill(hovering ? LPTheme.Surface.hover : Color.clear)
            )
            .padding(.horizontal, -10)
            .contentShape(Rectangle())
            .onHover { hovering = $0 }
            .contextMenu {
                Button("恢复") { Task { await store.restoreTask(task.id) } }
                Divider()
                Button("彻底删除", role: .destructive) {
                    Task { await store.permanentlyDeleteTask(task.id) }
                }
            }

            if showDivider {
                Rectangle()
                    .fill(ambient.hairline.opacity(0.8))
                    .frame(height: ambient.hairlineWidth)
                    .padding(.leading, 28)
            }
        }
    }
}

// MARK: - Context Menu

struct TaskContextMenu: View {
    @EnvironmentObject var store: AppStore
    let task: TaskItem

    var body: some View {
        Button(task.status == "todo" ? "标记完成" : "标记未完成") {
            Task { await store.updateTask(task.id, patch: ["status": task.status == "todo" ? "done" : "todo"]) }
        }
        Divider()
        Menu("截止日期") {
            Button("今天（24:00 前）") { setDate(DateHelper.todayKey()) }
            Button("明天（24:00 前）") { setDate(DateHelper.offsetKey(1)) }
            Button("下周（24:00 前）") { setDate(DateHelper.offsetKey(7)) }
            Divider()
            Button("无截止日期（每日延续）") { setDate(nil) }
        }
        Menu("优先级") {
            ForEach([5, 3, 1, 0], id: \.self) { p in
                Button {
                    Task { await store.updateTask(task.id, patch: ["priority": p]) }
                } label: {
                    if task.priority == p {
                        Label(LPListTheme.priorityLabel(p), systemImage: "checkmark")
                    } else {
                        Text(LPListTheme.priorityLabel(p))
                    }
                }
            }
        }
        Menu("所属清单") {
            Button("无清单（仅在全部任务）") {
                Task { await store.updateTask(task.id, patch: ["list_id": NSNull()]) }
            }
            .disabled(task.list_id == nil)

            let customLists = store.data?.lists.filter { $0.kind == "task" } ?? []
            if !customLists.isEmpty {
                Divider()
                ForEach(customLists) { l in
                    Button(l.name) { Task { await store.updateTask(task.id, patch: ["list_id": l.id]) } }
                        .disabled(l.id == task.list_id)
                }
            }
        }
        Button(task.is_pinned ? "取消置顶" : "置顶任务") {
            Task { await store.updateTask(task.id, patch: ["is_pinned": !task.is_pinned]) }
        }
        Divider()
        Button("删除任务", role: .destructive) {
            Task { await store.deleteTask(task.id) }
        }
    }

    private func setDate(_ key: String?) {
        let v: Any = key ?? NSNull()
        Task { await store.updateTask(task.id, patch: ["due_date": v, "start_date": v, "is_all_day": true]) }
    }
}

// MARK: - Editorial Task Inspector (Linear / Things 3 Style — Only Shown When Selected)

struct TaskInspector: View {
    @EnvironmentObject var store: AppStore

    private var task: TaskItem? {
        guard let id = store.selectedTaskId else { return nil }
        return store.data?.tasks.first(where: { $0.id == id })
    }

    var body: some View {
        if let t = task {
            TaskInspectorContent(task: t)
                .id(t.id)
        }
    }
}

private struct TaskInspectorContent: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    let task: TaskItem

    @State private var title = ""
    @State private var content = ""
    @State private var date = Date()
    @State private var showDatePopover = false
    @State private var repeatUntilDate = Date()
    @State private var showRepeatUntilPopover = false
    @State private var newCheck = ""
    @State private var newTag = ""
    @State private var saveTask: Task<Void, Never>?
    @FocusState private var titleFocused: Bool

    private var hasDate: Bool { !(task.due_date ?? task.start_date ?? "").isEmpty }
    private var hasTime: Bool { !task.is_all_day && (task.start_date ?? task.due_date ?? "").contains("T") }
    private var isTaskExpired: Bool { TaskTimeHelper.isExpired(task) }

    private var currentList: TaskListItem? {
        guard let lid = task.list_id else { return nil }
        return store.data?.lists.first(where: { $0.id == lid })
    }

    var body: some View {
        let customLists = store.data?.lists.filter { $0.kind == "task" } ?? []
        VStack(spacing: 0) {
            // 1. Clean Inspector Header inside native macOS .inspector()
            HStack(spacing: 6) {
                Menu {
                    Button {
                        Task { await store.updateTask(task.id, patch: ["list_id": NSNull()]) }
                    } label: {
                        if task.list_id == nil {
                            Label("无清单（全部任务）", systemImage: "checkmark")
                        } else {
                            Text("无清单（全部任务）")
                        }
                    }
                    if !customLists.isEmpty {
                        Divider()
                        ForEach(customLists) { l in
                            Button {
                                Task { await store.updateTask(task.id, patch: ["list_id": l.id]) }
                            } label: {
                                if l.id == task.list_id {
                                    Label(l.name, systemImage: "checkmark")
                                } else {
                                    Text(l.name)
                                }
                            }
                        }
                    }
                } label: {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(currentList.map { LPListTheme.listColor($0) } ?? ambient.accent)
                            .frame(width: 7, height: 7)
                        Text(currentList?.name ?? "未归属清单")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)
                        Image(systemName: "chevron.down")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.horizontal, 9)
                    .frame(height: 28)
                    .background(
                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                            .fill(ambient.surface(.inset))
                    )
                }
                .menuIndicator(.hidden)
                .buttonStyle(.plain)
                .fixedSize()

                Spacer()

                LPIconButton(
                    symbol: task.is_pinned ? "pin.fill" : "pin",
                    help: task.is_pinned ? "取消置顶" : "置顶",
                    isActive: task.is_pinned
                ) {
                    Task { await store.updateTask(task.id, patch: ["is_pinned": !task.is_pinned]) }
                }

                Menu {
                    if task.repeatRule != nil {
                        Button("跳过本次周期") {
                            Task {
                                try? await store.api?.sendVoid("/api/v1/tasks/\(task.id)/skip", method: "POST")
                                await store.refresh()
                            }
                        }
                        Divider()
                    }
                    Button(task.status == "wontdo" ? "恢复为待办" : "标记为放弃") {
                        Task { await store.updateTask(task.id, patch: ["status": task.status == "wontdo" ? "todo" : "wontdo"]) }
                    }
                    Divider()
                    Button("删除任务", role: .destructive) {
                        Task { await store.deleteTask(task.id) }
                    }
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .frame(width: 28, height: 28)
                }
                .menuIndicator(.hidden)
                .buttonStyle(.plain)
                .fixedSize()

                LPIconButton(symbol: "xmark", help: "关闭详情 (Esc)") {
                    store.selectedTaskId = nil
                }
            }
            .padding(.horizontal, LPTheme.Space.l)
            .padding(.vertical, LPTheme.Space.s)
            .overlay(alignment: .bottom) {
                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
            }

            // 2. Editorial Scrollable Content
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 20) {
                    // Title & Note Sheet
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .top, spacing: 11) {
                            PriorityCheckbox(priority: task.priority, status: task.status, size: 18.5) {
                                Task { await store.updateTask(task.id, patch: ["status": task.status == "todo" ? "done" : "todo"]) }
                            }
                            .padding(.top, 3)

                            TextField("任务标题", text: $title, axis: .vertical)
                                .textFieldStyle(.plain)
                                .font(.system(size: 16.5, weight: .semibold))
                                .focused($titleFocused)
                                .onSubmit(commitTitle)
                                .onChange(of: titleFocused) { _, f in if !f { commitTitle() } }
                        }

                        TextField("添加备注…", text: $content, axis: .vertical)
                            .textFieldStyle(.plain)
                            .font(.system(size: 13))
                            .lineSpacing(3)
                            .lineLimit(3...16)
                            .foregroundStyle(.primary.opacity(0.86))
                            .padding(.leading, 29.5)
                            .onChange(of: content) { _, _ in scheduleContentSave() }
                    }

                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                    // Compact Property Rows
                    VStack(spacing: LPTheme.Space.m - 2) {
                        propertyRow(icon: "calendar", label: "截止日期") {
                            HStack(spacing: 6) {
                                if isTaskExpired {
                                    LPStatusBadge("已过期", status: .error)
                                }

                                Button {
                                    showDatePopover.toggle()
                                } label: {
                                    Text(hasDate ? DateHelper.friendlyDay(DateHelper.datePart(task.due_date ?? task.start_date)) : "无截止日期")
                                        .font(LPTheme.Typography.captionEmphasis)
                                        .foregroundStyle(isTaskExpired ? LPTheme.danger : (hasDate ? .primary : .secondary))
                                        .padding(.horizontal, 10)
                                        .frame(height: 28)
                                        .background(
                                            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                                .fill(ambient.surface(.inset))
                                        )
                                }
                                .buttonStyle(.plain)
                                .popover(isPresented: $showDatePopover, arrowEdge: .bottom) {
                                    VStack(spacing: 10) {
                                        HStack(spacing: 6) {
                                            LPActionButton(title: "今天", size: .compact) {
                                                quickPickDate(0)
                                            }
                                            LPActionButton(title: "明天", size: .compact) {
                                                quickPickDate(1)
                                            }
                                            LPActionButton(title: "下周", size: .compact) {
                                                quickPickDate(7)
                                            }
                                            if hasDate {
                                                LPActionButton(title: "无截止", kind: .subtle, size: .compact) {
                                                    setHasDate(false)
                                                    showDatePopover = false
                                                }
                                            }
                                        }
                                        DatePicker("", selection: $date, displayedComponents: .date)
                                            .datePickerStyle(.graphical)
                                            .labelsHidden()
                                            .onChange(of: date) { _, _ in commitDate(withTime: hasTime) }
                                        if !hasDate {
                                            LPActionButton(title: "设为所选日期（24:00 前）", kind: .primary, size: .compact) {
                                                commitDate(withTime: false)
                                                showDatePopover = false
                                            }
                                        }
                                    }
                                    .padding(12)
                                    .frame(width: 278)
                                }
                            }
                        }

                        if hasDate {
                            propertyRow(icon: "clock", label: "截止时间") {
                                HStack(spacing: 6) {
                                    if hasTime {
                                        LPTimePicker(date: $date)
                                            .onChange(of: date) { _, _ in commitDate(withTime: true) }

                                        Button {
                                            commitDate(withTime: false)
                                        } label: {
                                            Image(systemName: "xmark.circle.fill")
                                                .font(.system(size: 12))
                                                .foregroundStyle(.tertiary)
                                        }
                                        .buttonStyle(.plain)
                                        .help("清除具体时刻（恢复为当天晚上 24:00 前截止）")
                                    } else {
                                        Button {
                                            commitDate(withTime: true)
                                        } label: {
                                            Text("24:00 前 · 设具体时刻")
                                                .font(LPTheme.Typography.caption)
                                                .foregroundStyle(.secondary)
                                                .padding(.horizontal, 10)
                                                .frame(height: 28)
                                                .background(
                                                    RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                                        .fill(ambient.surface(.inset))
                                                )
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                        }

                        propertyRow(icon: "square.grid.2x2", label: "四象限") {
                            let curQ = task.effectiveQuadrant()
                            Menu {
                                ForEach(TaskQuadrant.allCases) { q in
                                    Button {
                                        Task {
                                            await store.updateTask(task.id, patch: ["quadrant": q.rawValue, "priority": q.priority])
                                        }
                                    } label: {
                                        if q == curQ {
                                            Label(q.label, systemImage: "checkmark")
                                        } else {
                                            Text(q.label)
                                        }
                                    }
                                }
                            } label: {
                                HStack(spacing: 6) {
                                    Circle()
                                        .fill(curQ.color)
                                        .frame(width: 7, height: 7)
                                    Text(curQ.label)
                                        .font(LPTheme.Typography.captionEmphasis)
                                        .foregroundStyle(.primary)
                                    Image(systemName: "chevron.up.chevron.down")
                                        .font(.system(size: 9, weight: .semibold))
                                        .foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 28)
                                .background(
                                    RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                        .fill(ambient.surface(.inset))
                                )
                            }
                            .menuIndicator(.hidden)
                            .buttonStyle(.plain)
                            .fixedSize()
                        }

                        propertyRow(icon: "flag", label: "优先级") {
                            LPSegmented(
                                selection: Binding(
                                    get: { task.priority },
                                    set: { p in Task { await store.updateTask(task.id, patch: ["priority": p]) } }
                                ),
                                options: [
                                    LPSegmentedOption(0, "无"),
                                    LPSegmentedOption(1, "低"),
                                    LPSegmentedOption(3, "中"),
                                    LPSegmentedOption(5, "高"),
                                ],
                                fill: false
                            )
                        }

                        propertyRow(icon: "repeat", label: "重复") {
                            Menu {
                                Button("不重复") { setRepeat("") }
                                Divider()
                                Button("每天") { setRepeat("daily") }
                                Button("每个工作日") { setRepeat("workday") }
                                Button("每周") { setRepeat("weekly") }
                                Button("每月") { setRepeat("monthly") }
                                Button("每年") { setRepeat("yearly") }
                                Button("每年（农历）") { setRepeat("lunar_yearly") }
                                Divider()
                                Button("艾宾浩斯记忆曲线") { setRepeat("ebbinghaus") }
                            } label: {
                                HStack(spacing: 4) {
                                    Text(repeatText(task.repeatRule?.type))
                                        .font(LPTheme.Typography.caption)
                                        .foregroundStyle(task.repeatRule == nil ? .secondary : .primary)
                                    Image(systemName: "chevron.up.chevron.down")
                                        .font(.system(size: 9, weight: .semibold))
                                        .foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 28)
                                .background(
                                    RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                        .fill(ambient.surface(.inset))
                                )
                            }
                            .menuIndicator(.hidden)
                            .buttonStyle(.plain)
                            .fixedSize()
                        }

                        if let rep = task.repeatRule, rep.type != "ebbinghaus" {
                            propertyRow(icon: "calendar.badge.clock", label: "重复截止") {
                                if let untilStr = rep.until, untilStr.count >= 10 {
                                    HStack(spacing: 6) {
                                        Button {
                                            showRepeatUntilPopover.toggle()
                                        } label: {
                                            Text(String(untilStr.prefix(10)))
                                                .font(LPTheme.Typography.numeric(12, weight: .medium))
                                                .padding(.horizontal, 10)
                                                .frame(height: 28)
                                                .background(
                                                    RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                                        .fill(ambient.surface(.inset))
                                                )
                                        }
                                        .buttonStyle(.plain)
                                        .popover(isPresented: $showRepeatUntilPopover, arrowEdge: .bottom) {
                                            DatePicker("", selection: $repeatUntilDate, displayedComponents: .date)
                                                .datePickerStyle(.graphical)
                                                .labelsHidden()
                                                .padding(10)
                                                .frame(width: 250)
                                                .onChange(of: repeatUntilDate) { _, newD in
                                                    setRepeatUntil(DateHelper.offsetKey(0, from: newD))
                                                }
                                        }

                                        Button {
                                            setRepeatUntil(nil)
                                        } label: {
                                            Image(systemName: "xmark.circle.fill")
                                                .font(.system(size: 12))
                                                .foregroundStyle(.tertiary)
                                        }
                                        .buttonStyle(.plain)
                                        .help("恢复为永不结束")
                                    }
                                } else {
                                    Button {
                                        let base = max(date, Date())
                                        let defUntil = Calendar.current.date(byAdding: .day, value: 30, to: base) ?? base
                                        repeatUntilDate = defUntil
                                        setRepeatUntil(DateHelper.offsetKey(0, from: defUntil))
                                        showRepeatUntilPopover = true
                                    } label: {
                                        Text("永不结束 · 设截止")
                                            .font(LPTheme.Typography.caption)
                                            .foregroundStyle(.secondary)
                                            .padding(.horizontal, 10)
                                            .frame(height: 28)
                                            .background(
                                                RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                                    .fill(ambient.surface(.inset))
                                            )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }

                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                    // Subtasks / Checklist
                    VStack(alignment: .leading, spacing: LPTheme.Space.m - 2) {
                        HStack {
                            Text("子任务")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)
                            Spacer()
                            if !task.checklist.isEmpty {
                                Text("\(task.checklist.filter(\.done).count)/\(task.checklist.count)")
                                    .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                                    .foregroundStyle(.tertiary)
                            }
                        }

                        if !task.checklist.isEmpty {
                            let ratio = Double(task.checklist.filter(\.done).count) / Double(max(1, task.checklist.count))
                            LPProgressCapsule(progress: ratio, height: 4)
                        }

                        VStack(spacing: 4) {
                            ForEach(task.checklist) { ck in
                                HStack(spacing: 9) {
                                    PriorityCheckbox(priority: 0, status: ck.done ? "done" : "todo", size: 15) {
                                        updateChecklist { items in
                                            items.map { ["id": $0.id, "title": $0.title, "done": $0.id == ck.id ? !$0.done : $0.done] as [String: Any] }
                                        }
                                    }
                                    Text(ck.title)
                                        .font(LPTheme.Typography.callout)
                                        .strikethrough(ck.done, color: .secondary)
                                        .foregroundStyle(ck.done ? .secondary : .primary)
                                    Spacer()
                                    Button {
                                        updateChecklist { items in
                                            items.filter { $0.id != ck.id }.map { ["id": $0.id, "title": $0.title, "done": $0.done] as [String: Any] }
                                        }
                                    } label: {
                                        Image(systemName: "xmark")
                                            .font(.system(size: 9.5, weight: .semibold))
                                            .foregroundStyle(.tertiary)
                                    }
                                    .buttonStyle(.plain)
                                }
                                .padding(.vertical, 3)
                            }

                            HStack(spacing: 9) {
                                Image(systemName: "plus")
                                    .font(.system(size: 11.5, weight: .medium))
                                    .foregroundStyle(.tertiary)
                                    .frame(width: 15)
                                TextField("添加子任务…", text: $newCheck)
                                    .textFieldStyle(.plain)
                                    .font(LPTheme.Typography.callout)
                                    .onSubmit(addChecklist)
                            }
                            .padding(.top, 4)
                        }
                    }

                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                    // Tags
                    VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                        Text("标签")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)

                        LPFlowLayout(spacing: 6, rowSpacing: 6) {
                            ForEach(task.tags, id: \.self) { tg in
                                HStack(spacing: 4) {
                                    Text("#\(tg)")
                                        .font(LPTheme.Typography.caption)
                                    Button {
                                        Task { await store.updateTask(task.id, patch: ["tags": task.tags.filter { $0 != tg }]) }
                                    } label: {
                                        Image(systemName: "xmark")
                                            .font(.system(size: 9, weight: .bold))
                                    }
                                    .buttonStyle(.plain)
                                    .foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, 9)
                                .padding(.vertical, 4)
                                .background(
                                    Capsule(style: .continuous)
                                        .fill(ambient.surface(.inset))
                                )
                            }

                            TextField("+ 添加标签", text: $newTag)
                                .textFieldStyle(.plain)
                                .font(LPTheme.Typography.caption)
                                .frame(width: 82)
                                .padding(.vertical, 4)
                                .onSubmit(addTag)
                        }
                    }
                }
                .padding(22)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .onAppear(perform: syncFromTask)
        .onChange(of: task.title) { _, _ in if !titleFocused { title = task.title } }
        .onDisappear {
            commitTitle()
            flushContent()
        }
    }

    private func propertyRow<Right: View>(icon: String, label: String, @ViewBuilder right: () -> Right) -> some View {
        HStack {
            HStack(spacing: 7) {
                Image(systemName: icon)
                    .font(.system(size: 12.5))
                    .foregroundStyle(.secondary)
                    .frame(width: 16)
                Text(label)
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            right()
        }
        .frame(minHeight: 28)
    }

    private func repeatText(_ type: String?) -> String {
        switch type {
        case "daily": return "每天"
        case "workday": return "每个工作日"
        case "weekly": return "每周"
        case "monthly": return "每月"
        case "yearly": return "每年"
        case "lunar_yearly": return "每年（农历）"
        case "ebbinghaus": return "艾宾浩斯曲线"
        default: return "不重复"
        }
    }

    private func setRepeat(_ val: String) {
        if val.isEmpty {
            Task { await store.updateTask(task.id, patch: ["repeatRule": NSNull()]) }
            return
        }
        var dict: [String: Any] = [
            "type": val,
            "interval": 1,
            "basis": val == "ebbinghaus" ? "completion" : "due",
            "ebbinghausStep": 0,
        ]
        if val != "ebbinghaus", let u = task.repeatRule?.until, u.count >= 10 {
            dict["until"] = String(u.prefix(10))
        }
        Task { await store.updateTask(task.id, patch: ["repeatRule": dict]) }
    }

    private func setRepeatUntil(_ untilKey: String?) {
        guard let rep = task.repeatRule else { return }
        var dict: [String: Any] = [
            "type": rep.type,
            "interval": rep.interval ?? 1,
            "basis": rep.basis ?? "due",
            "ebbinghausStep": rep.ebbinghausStep ?? 0,
        ]
        if let untilKey, untilKey.count >= 10 {
            dict["until"] = String(untilKey.prefix(10))
        }
        Task { await store.updateTask(task.id, patch: ["repeatRule": dict]) }
    }

    private func quickPickDate(_ offset: Int) {
        date = Calendar.current.date(byAdding: .day, value: offset, to: Date()) ?? Date()
        commitDate(withTime: hasTime)
        showDatePopover = false
    }

    private func syncFromTask() {
        title = task.title
        content = task.content
        date = DateHelper.parseDateTime(task.start_date ?? task.due_date) ?? Date()
        if let u = task.repeatRule?.until, let uDate = DateHelper.parseYmd(u) {
            repeatUntilDate = uDate
        } else {
            repeatUntilDate = Calendar.current.date(byAdding: .day, value: 30, to: date) ?? date
        }
    }

    private func commitTitle() {
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, clean != task.title else { return }
        Task { await store.updateTask(task.id, patch: ["title": clean]) }
    }

    private func scheduleContentSave() {
        saveTask?.cancel()
        let snapshot = content
        let id = task.id
        saveTask = Task {
            try? await Task.sleep(for: .milliseconds(700))
            guard !Task.isCancelled else { return }
            if snapshot != store.data?.tasks.first(where: { $0.id == id })?.content {
                await store.updateTask(id, patch: ["content": snapshot])
            }
        }
    }

    private func flushContent() {
        saveTask?.cancel()
        if content != task.content {
            let id = task.id, snapshot = content
            Task { await store.updateTask(id, patch: ["content": snapshot]) }
        }
    }

    private func setHasDate(_ on: Bool) {
        if on {
            date = Date()
            commitDate(withTime: false)
        } else {
            Task { await store.updateTask(task.id, patch: ["due_date": NSNull(), "start_date": NSNull(), "is_all_day": true]) }
        }
    }

    private func commitDate(withTime: Bool) {
        if withTime {
            var d = date
            if !hasTime {
                let cal = Calendar.current
                let hour = min(cal.component(.hour, from: Date()) + 1, 23)
                d = cal.date(bySettingHour: hour, minute: 0, second: 0, of: date) ?? date
                date = d
            }
            let stamp = DateHelper.localDateTimeString(d)
            Task { await store.updateTask(task.id, patch: ["start_date": stamp, "due_date": stamp, "is_all_day": false]) }
        } else {
            let key = DateHelper.offsetKey(0, from: date)
            Task { await store.updateTask(task.id, patch: ["start_date": key, "due_date": key, "is_all_day": true]) }
        }
    }

    private func addTag() {
        let clean = newTag.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "#", with: "")
        newTag = ""
        guard !clean.isEmpty, !task.tags.contains(clean) else { return }
        let exists = store.data?.tags.contains(where: { $0.name == clean }) ?? false
        Task {
            if !exists {
                try? await store.api?.sendVoid("/api/v1/tags", method: "POST", body: ["name": clean, "color": "#2E9E83"])
            }
            await store.updateTask(task.id, patch: ["tags": task.tags + [clean]])
        }
    }

    private func addChecklist() {
        let txt = newCheck.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !txt.isEmpty else { return }
        newCheck = ""
        updateChecklist { items in
            items.map { ["id": $0.id, "title": $0.title, "done": $0.done] as [String: Any] }
                + [["id": "ck_\(Int(Date().timeIntervalSince1970 * 1000))", "title": txt, "done": false]]
        }
    }

    private func updateChecklist(_ transform: ([ChecklistItem]) -> [[String: Any]]) {
        let next = transform(task.checklist)
        Task { await store.updateTask(task.id, patch: ["checklist": next]) }
    }
}
