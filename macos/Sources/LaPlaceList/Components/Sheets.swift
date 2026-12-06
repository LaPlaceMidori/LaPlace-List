import LaPlaceUI
import SwiftUI

// MARK: - Command Palette Content (Hosted inside Floating Liquid Glass LPCommandPaletteOverlay)

struct CmdPaletteSheet: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var query: String = ""
    @State private var selection: Int = 0
    @FocusState private var fieldFocused: Bool

    private struct PaletteItem: Identifiable {
        enum Icon {
            case badge(String, Color)
            case plain(String)
        }
        let id: String
        let section: String
        let icon: Icon
        let title: String
        let detail: String
        let perform: @MainActor () -> Void
    }

    private var items: [PaletteItem] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        var result: [PaletteItem] = []

        let smart: [(TaskScope, String, String, Color)] = [
            (.today, "今天", "sun.max.fill", LPTheme.warning),
            (.tomorrow, "明天", "sunrise.fill", LPTheme.warning),
            (.next7, "最近 7 天", "calendar", LPTheme.danger),
            (.all, "全部任务", "square.stack.fill", .secondary),
            (.done, "已完成", "checkmark.circle", LPTheme.success),
            (.wontdo, "已放弃", "xmark.circle", .secondary),
            (.trash, "垃圾桶", "trash", .secondary),
        ]

        if !q.isEmpty {
            let tasks = (store.data?.tasks ?? []).filter {
                $0.title.lowercased().contains(q) || $0.content.lowercased().contains(q)
            }.prefix(8)
            for t in tasks {
                let symbol = t.status == "done" ? "checkmark.circle.fill" : "circle"
                result.append(PaletteItem(
                    id: "task-\(t.id)",
                    section: "任务",
                    icon: .plain(symbol),
                    title: t.title.isEmpty ? "无标题" : t.title,
                    detail: DateHelper.shortDueLabel(t).text
                ) { open(task: t) })
            }

            let events = (store.data?.calendarEvents ?? []).filter {
                $0.title.lowercased().contains(q) || $0.location.lowercased().contains(q) || $0.notes.lowercased().contains(q)
            }.prefix(6)
            for ev in events {
                result.append(PaletteItem(
                    id: "event-\(ev.id)",
                    section: "日历日程",
                    icon: .badge("calendar", LPTheme.danger),
                    title: ev.title,
                    detail: String(ev.start_at.prefix(10))
                ) {
                    store.selectedTaskId = nil
                    store.selectedEventId = ev.id
                    store.showInspector = true
                    store.sidebarSelection = .tool(.calendar)
                })
            }
        }

        for (scope, label, symbol, color) in smart where q.isEmpty || label.lowercased().contains(q) {
            result.append(PaletteItem(id: "scope-\(label)", section: "前往", icon: .badge(symbol, color), title: label, detail: "") {
                store.sidebarSelection = .scope(scope)
            })
        }

        for l in store.data?.lists ?? [] where !q.isEmpty && l.name.lowercased().contains(q) {
            result.append(PaletteItem(id: "list-\(l.id)", section: "清单", icon: .badge(LPListTheme.listSymbol(l), LPListTheme.listColor(l)), title: l.name, detail: "") {
                store.sidebarSelection = .scope(.list(l.id))
            })
        }

        for m in MainModule.tools where q.isEmpty || m.label.lowercased().contains(q) || m.rawValue.contains(q) {
            result.append(PaletteItem(id: "tool-\(m.rawValue)", section: "工作区", icon: .badge(m.symbol, m.tint), title: m.label, detail: "") {
                store.sidebarSelection = .tool(m)
            })
        }

        if q.isEmpty || "设置".contains(q) || "settings".contains(q) {
            result.append(PaletteItem(id: "sys-settings", section: "系统", icon: .badge("gearshape", .secondary), title: "设置", detail: "⌘,") {
                store.activeModule = .settings
            })
        }

        return result
    }

    var body: some View {
        let results = items
        VStack(spacing: 0) {
            HStack(spacing: LPTheme.Space.m) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(ambient.accent)

                TextField("搜索任务、日程或跳转视图…", text: $query)
                    .textFieldStyle(.plain)
                    .font(.system(size: 16, weight: .regular))
                    .focused($fieldFocused)
                    .onSubmit { activate(results, at: selection) }
                    .onKeyPress(.downArrow) {
                        if !results.isEmpty { selection = min(selection + 1, results.count - 1) }
                        return .handled
                    }
                    .onKeyPress(.upArrow) {
                        selection = max(selection - 1, 0)
                        return .handled
                    }

                if !query.isEmpty {
                    Button {
                        query = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 14))
                            .foregroundStyle(.tertiary)
                    }
                    .buttonStyle(.plain)
                }

                LPKeyCap("ESC")
            }
            .padding(.horizontal, LPTheme.Space.l)
            .padding(.vertical, LPTheme.Space.m + 2)

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            if results.isEmpty {
                LPEmptyState(
                    systemImage: "magnifyingglass",
                    title: "无匹配结果",
                    message: ""
                )
                .frame(maxWidth: .infinity, minHeight: 260)
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 2) {
                            ForEach(Array(results.enumerated()), id: \.element.id) { idx, item in
                                if idx == 0 || results[idx - 1].section != item.section {
                                    Text(item.section)
                                        .lpOverline()
                                        .padding(.horizontal, LPTheme.Space.m)
                                        .padding(.top, idx == 0 ? LPTheme.Space.s : LPTheme.Space.m)
                                        .padding(.bottom, LPTheme.Space.xxs)
                                }
                                row(item, selected: idx == selection)
                                    .id(item.id)
                                    .onTapGesture { activate(results, at: idx) }
                                    .onHover { if $0 { selection = idx } }
                            }
                        }
                        .padding(LPTheme.Space.s)
                    }
                    .onChange(of: selection) { _, idx in
                        guard results.indices.contains(idx) else { return }
                        proxy.scrollTo(results[idx].id)
                    }
                }
            }
        }
        .frame(minHeight: 360)
        .onAppear { fieldFocused = true }
        .onChange(of: query) { _, _ in selection = 0 }
        .onExitCommand { store.showCmdPalette = false }
    }

    private func row(_ item: PaletteItem, selected: Bool) -> some View {
        let shape = RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
        return HStack(spacing: LPTheme.Space.m - 2) {
            switch item.icon {
            case .badge(let symbol, let color):
                LPIconTile(symbol, tint: selected ? ambient.accent : color, size: 24)
            case .plain(let symbol):
                Image(systemName: symbol)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(selected ? ambient.accent : .secondary)
                    .frame(width: 24, height: 24)
            }

            Text(item.title)
                .font(selected ? LPTheme.Typography.calloutEmphasis : LPTheme.Typography.callout)
                .foregroundStyle(selected ? ambient.accent : Color.primary)
                .lineLimit(1)

            Spacer(minLength: LPTheme.Space.s)

            if !item.detail.isEmpty {
                Text(item.detail)
                    .font(LPTheme.Typography.numeric(12, weight: .regular))
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, LPTheme.Space.m - 2)
        .padding(.vertical, 7)
        .background(shape.fill(selected ? ambient.accentSelectionFill : Color.clear))
        .contentShape(shape)
    }

    private func activate(_ results: [PaletteItem], at idx: Int) {
        guard results.indices.contains(idx) else { return }
        results[idx].perform()
        store.showCmdPalette = false
    }

    private func open(task t: TaskItem) {
        store.scope = t.list_id.map { .list($0) } ?? .all
        store.activeModule = .list
        store.selectedEventId = nil
        store.selectedTaskId = t.id
        store.showInspector = true
    }
}

// MARK: - Daily Briefing Sheet

struct DailyBriefingSheet: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    private var today: String { DateHelper.todayKey() }

    private var todoToday: [TaskItem] {
        (store.data?.tasks ?? []).filter {
            $0.kind == "task" && $0.status == "todo" && TaskTimeHelper.appearsInToday($0)
        }
        .sorted { a, b in
            let sa = TaskTimeHelper.todaySlot(for: a)
            let sb = TaskTimeHelper.todaySlot(for: b)
            if sa.sortMinutes != sb.sortMinutes { return sa.sortMinutes < sb.sortMinutes }
            if sa.subOrder != sb.subOrder { return sa.subOrder < sb.subOrder }
            return a.priority > b.priority
        }
    }

    private var overdueCount: Int {
        todoToday.filter { TaskTimeHelper.isExpired($0) }.count
    }

    private var doneTodayCount: Int {
        (store.data?.tasks ?? []).filter { $0.status == "done" && DateHelper.datePart($0.completed_at) == today }.count
    }

    private var todayEvents: [CalendarEventItem] {
        CalendarEventHelper.events(on: Date(), calendars: store.data?.calendars, events: store.data?.calendarEvents)
    }

    private var activeTodayEvents: [CalendarEventItem] {
        let td = today
        return todayEvents.filter { CalendarEventHelper.liveState($0, on: td) != .past }
    }

    private var eventCount: Int { todayEvents.count }

    private var greeting: String {
        let h = Calendar.current.component(.hour, from: Date())
        switch h {
        case 0..<5:   return "夜深了"
        case 5..<11:  return "早上好"
        case 11..<13: return "中午好"
        case 13..<18: return "下午好"
        default:      return "晚上好"
        }
    }

    private var dateText: String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = "M月d日 EEEE"
        return f.string(from: Date())
    }

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.xl) {
            VStack(alignment: .leading, spacing: LPTheme.Space.xs) {
                Text(greeting)
                    .lpTitle()
                Text(dateText)
                    .font(LPTheme.Typography.callout)
                    .foregroundStyle(.secondary)
            }

            LPSoftCard(padding: LPTheme.Space.l) {
                HStack(spacing: LPTheme.Space.m) {
                    LPMetric(value: "\(todoToday.count)", label: "待办", valueTint: ambient.accent)
                    LPMetric(value: "\(overdueCount)", label: "已过期", valueTint: overdueCount > 0 ? LPTheme.danger : nil)
                    LPMetric(value: "\(doneTodayCount)", label: "已完成", valueTint: LPTheme.success)
                    LPMetric(value: "\(eventCount)", label: "日程", valueTint: LPTheme.info)
                }
            }

            VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                LPSectionHeader("今日重点")
                if todoToday.isEmpty && activeTodayEvents.isEmpty {
                    Text("今天暂无剩余日程或待办")
                        .font(LPTheme.Typography.body)
                        .foregroundStyle(.secondary)
                        .padding(.vertical, LPTheme.Space.s)
                } else {
                    VStack(spacing: 0) {
                        let topEvents = Array(activeTodayEvents.prefix(3))
                        ForEach(Array(topEvents.enumerated()), id: \.element.id) { idx, ev in
                            HStack(spacing: LPTheme.Space.m - 2) {
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(ambient.accent)
                                    .frame(width: 3.5, height: 16)
                                Text(ev.title)
                                    .font(LPTheme.Typography.body)
                                    .lineLimit(1)
                                Spacer()
                                Text(CalendarEventHelper.timeRangeText(ev))
                                    .font(LPTheme.Typography.numeric(12, weight: .medium))
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.vertical, 8)
                            if idx < topEvents.count - 1 || !todoToday.isEmpty {
                                Rectangle()
                                    .fill(ambient.hairline)
                                    .frame(height: ambient.hairlineWidth)
                                    .padding(.leading, 14)
                            }
                        }

                        let top = Array(todoToday.prefix(4))
                        ForEach(Array(top.enumerated()), id: \.element.id) { idx, t in
                            taskRow(t)
                            if idx < top.count - 1 {
                                Rectangle()
                                    .fill(ambient.hairline)
                                    .frame(height: ambient.hairlineWidth)
                                    .padding(.leading, 27)
                            }
                        }
                    }

                    let extraCount = max(0, activeTodayEvents.count - 3) + max(0, todoToday.count - 4)
                    if extraCount > 0 {
                        Text("还有 \(extraCount) 项今日安排")
                            .font(LPTheme.Typography.caption)
                            .foregroundStyle(.tertiary)
                    }
                }
            }

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "稍后", kind: .secondary, size: .compact) {
                    store.showDailyBriefing = false
                }
                .keyboardShortcut(.cancelAction)

                LPActionButton(title: "开始今天", symbol: "arrow.right", kind: .primary, size: .compact) {
                    store.sidebarSelection = .scope(.today)
                    store.showDailyBriefing = false
                }
                .keyboardShortcut(.defaultAction)
            }
        }
        .padding(LPTheme.Space.xl)
        .frame(width: 460)
        .lpCanvasBackground()
    }

    private func taskRow(_ t: TaskItem) -> some View {
        let slot = TaskTimeHelper.todaySlot(for: t)
        return HStack(spacing: LPTheme.Space.m - 2) {
            PriorityCheckbox(priority: t.priority, status: t.status) {
                Task { await store.updateTask(t.id, patch: ["status": "done"]) }
            }
            Text(t.title)
                .font(LPTheme.Typography.body)
                .lineLimit(1)
            if slot.isExpired {
                LPStatusBadge("已过期", status: .error)
            } else if slot.isNoDeadline {
                LPStatusBadge("无截止", status: .neutral)
            }
            Spacer()
            Text(slot.timeLabel)
                .font(LPTheme.Typography.numeric(12, weight: .medium))
                .foregroundStyle(slot.isExpired ? LPTheme.danger : Color.secondary)
        }
        .padding(.vertical, 8)
        .contentShape(Rectangle())
        .contextMenu {
            Button("完成") {
                Task { await store.updateTask(t.id, patch: ["status": "done"]) }
            }
            Button("移到今天") {
                let td = DateHelper.todayKey()
                Task { await store.updateTask(t.id, patch: ["due_date": td, "start_date": td]) }
            }
            Button("推迟到明天") {
                let tm = DateHelper.offsetKey(1)
                Task { await store.updateTask(t.id, patch: ["due_date": tm, "start_date": tm]) }
            }
            Button("放弃") {
                Task { await store.updateTask(t.id, patch: ["status": "wontdo"]) }
            }
            Divider()
            Button("删除", role: .destructive) {
                Task { await store.deleteTask(t.id) }
            }
        }
    }
}
