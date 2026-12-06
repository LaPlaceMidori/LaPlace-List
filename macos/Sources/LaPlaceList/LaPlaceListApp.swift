import AppKit
import LaPlaceUI
import SwiftUI

@main
struct LaPlaceListApp: App {
    @StateObject private var store = AppStore()

    init() {
        NSApplication.shared.setActivationPolicy(.regular)
    }

    var body: some Scene {
        Window("LaPlace List", id: "main") {
            RootRouterView()
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
                .onOpenURL { url in
                    store.handleOpenURL(url)
                }
                .frame(minWidth: 1020, minHeight: 620)
        }
        .windowToolbarStyle(.unified(showsTitle: false))
        .defaultSize(width: 1220, height: 780)
        .handlesExternalEvents(matching: Set(["main", "laplace-list"]))
        .commands {
            CommandGroup(replacing: .appSettings) {
                Button("设置…") {
                    store.activeModule = .settings
                }
                .keyboardShortcut(",", modifiers: .command)
                .disabled(store.activeProfile == nil)
            }

            CommandGroup(replacing: .newItem) {
                Button("新建任务") {
                    store.sidebarSelection = .scope(store.scope)
                    store.focusQuickAdd = true
                }
                .keyboardShortcut("n", modifiers: .command)
                .disabled(store.activeProfile == nil)

                Button("新建清单…") { store.showNewListSheet = true }
                    .keyboardShortcut("n", modifiers: [.command, .shift])
                    .disabled(store.activeProfile == nil)

                Button("新建标签…") { store.showNewTagSheet = true }
                    .disabled(store.activeProfile == nil)

                Button("新建过滤器…") { store.showNewFilterSheet = true }
                    .disabled(store.activeProfile == nil)

                Divider()

                Button("导出工作区备份 (.json)…") { store.exportBackupToFile() }
                    .keyboardShortcut("e", modifiers: [.command, .shift])
                    .disabled(store.activeProfile == nil || store.isBackupBusy)

                Button("从备份文件导入同步…") { store.selectBackupFileToImport() }
                    .keyboardShortcut("i", modifiers: [.command, .shift])
                    .disabled(store.activeProfile == nil || store.isBackupBusy)
            }

            CommandMenu("前往") {
                Button("切换侧边栏") {
                    withAnimation(LPTheme.Motion.snappy) { store.showSidebar.toggle() }
                }
                .keyboardShortcut("s", modifiers: [.command, .control])
                .disabled(store.activeProfile == nil)

                Button("切换检查器") {
                    withAnimation(LPTheme.Motion.snappy) { store.showInspector.toggle() }
                }
                .keyboardShortcut("i", modifiers: [.command, .option])
                .disabled(store.activeProfile == nil)

                Divider()

                Button("日历") { store.sidebarSelection = .tool(.calendar) }
                    .keyboardShortcut("1", modifiers: .command)
                    .disabled(store.activeProfile == nil)
                Button("今天") { store.sidebarSelection = .scope(.today) }
                    .keyboardShortcut("2", modifiers: .command)
                    .disabled(store.activeProfile == nil)
                Button("最近 7 天") { store.sidebarSelection = .scope(.next7) }
                    .keyboardShortcut("3", modifiers: .command)
                    .disabled(store.activeProfile == nil)
                Button("全部任务") { store.sidebarSelection = .scope(.all) }
                    .keyboardShortcut("4", modifiers: .command)
                    .disabled(store.activeProfile == nil)
                Button("看板") { store.sidebarSelection = .tool(.kanban) }
                    .keyboardShortcut("5", modifiers: .command)
                    .disabled(store.activeProfile == nil)
                Button("四象限") { store.sidebarSelection = .tool(.matrix) }
                    .keyboardShortcut("6", modifiers: .command)
                    .disabled(store.activeProfile == nil)

                Divider()

                ForEach(MainModule.tools.filter { $0 != .calendar && $0 != .kanban && $0 != .matrix }) { m in
                    Button(m.label) { store.sidebarSelection = .tool(m) }
                        .disabled(store.activeProfile == nil)
                }

                Divider()

                Button("快速打开…") { store.showCmdPalette = true }
                    .keyboardShortcut("k", modifiers: .command)
                    .disabled(store.activeProfile == nil)

                Button("每日简报") { store.showDailyBriefing = true }
                    .keyboardShortcut("b", modifiers: [.command, .shift])
                    .disabled(store.activeProfile == nil)
            }

            CommandGroup(after: .toolbar) {
                Button("立即同步") { Task { await store.refresh() } }
                    .keyboardShortcut("r", modifiers: .command)
                    .disabled(store.activeProfile == nil)
            }
        }

        MenuBarExtra {
            MenuBarQuickView()
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        } label: {
            Image(systemName: "checklist")
        }
        .menuBarExtraStyle(.window)
    }
}

// MARK: - Root Router

struct RootRouterView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    var body: some View {
        ZStack {
            Group {
                if store.activeProfile == nil {
                    ConnectView()
                } else if store.data == nil {
                    VStack(spacing: LPTheme.Space.m) {
                        ProgressView()
                            .controlSize(.regular)
                        Text("正在同步数据…")
                            .font(LPTheme.Typography.callout)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .lpCanvasBackground()
                } else {
                    MainShellView()
                }
            }

            if store.showCmdPalette {
                LPCommandPaletteOverlay(onDismiss: { store.showCmdPalette = false }) {
                    CmdPaletteSheet()
                        .environmentObject(store)
                }
                .transition(.opacity)
                .zIndex(5)
            }

            LPToastOverlay(
                toast: store.currentToast,
                onDismiss: { store.dismissToast() }
            )
            .zIndex(10)
        }
        .lpAnimation(LPTheme.Motion.snappy, value: store.showCmdPalette)
        .sheet(isPresented: $store.showDailyBriefing) {
            DailyBriefingSheet()
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(isPresented: $store.showNewListSheet) {
            ListEditorSheet(editing: nil)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(isPresented: $store.showNewTagSheet) {
            TagEditorSheet(editing: nil)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(isPresented: $store.showNewFilterSheet) {
            FilterEditorSheet(editing: nil)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $store.pendingBackupImport) { draft in
            BackupImportConfirmSheet(draft: draft)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
    }
}

// MARK: - Native macOS 26 NavigationSplitView + Unified Toolbar + Inspector Shell

struct MainShellView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    @State private var showToolbarSyncPopover = false

    private var shouldShowTaskInspector: Bool {
        store.activeModule.usesTaskInspector
            && store.selectedTaskId != nil
            && store.data?.tasks.contains(where: { $0.id == store.selectedTaskId }) == true
    }

    private var selectedInspectableEvent: CalendarEventItem? {
        guard (store.activeModule == .calendar || (store.activeModule == .list && store.scope == .today)),
              let eid = store.selectedEventId else { return nil }
        return (store.data?.calendarEvents ?? []).first(where: { $0.id == eid })
    }

    private var hasInspectorSelection: Bool {
        shouldShowTaskInspector || selectedInspectableEvent != nil
    }

    private var inspectorPresentedBinding: Binding<Bool> {
        Binding(
            get: { store.showInspector && hasInspectorSelection },
            set: { presented in
                store.showInspector = presented
                if !presented && selectedInspectableEvent != nil {
                    store.selectedEventId = nil
                }
            }
        )
    }

    var body: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            SidebarView()
                .navigationSplitViewColumnWidth(min: 208, ideal: 232, max: 300)
        } detail: {
            DetailRouterView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .lpCanvasBackground()
                .toolbar {
                    mainToolbarContent
                }
        }
        .navigationSplitViewStyle(.balanced)
        .inspector(isPresented: inspectorPresentedBinding) {
            inspectorContent
                .inspectorColumnWidth(min: 300, ideal: 340, max: 400)
                .lpCanvasBackground()
        }
        .onChange(of: store.showSidebar) { _, visible in
            let desired: NavigationSplitViewVisibility = visible ? .all : .detailOnly
            if columnVisibility != desired {
                columnVisibility = desired
            }
        }
        .onChange(of: columnVisibility) { _, next in
            let isVisible = next != .detailOnly
            if store.showSidebar != isVisible {
                store.showSidebar = isVisible
            }
        }
        .onAppear {
            columnVisibility = store.showSidebar ? .all : .detailOnly
        }
    }

    @ViewBuilder
    private var inspectorContent: some View {
        if shouldShowTaskInspector {
            TaskInspector()
        } else if let ev = selectedInspectableEvent {
            CalendarEventInspector(
                event: ev,
                calendars: CalendarEventHelper.activeCalendars(store.data?.calendars)
            ) {
                withAnimation(LPTheme.Motion.snappy) {
                    store.selectedEventId = nil
                }
            }
        } else {
            LPEmptyState(
                systemImage: "sidebar.right",
                title: "未选中项目",
                message: ""
            )
        }
    }

    // MARK: - Unified macOS 26 Native Toolbar (Matches Reader macOS 1:1)

    @ToolbarContentBuilder
    private var mainToolbarContent: some ToolbarContent {
        ToolbarSpacer(.flexible, placement: .primaryAction)

        ToolbarItemGroup(placement: .primaryAction) {
            if store.syncState != "online" {
                Button {
                    showToolbarSyncPopover.toggle()
                } label: {
                    Label("连接状态", systemImage: "icloud.slash")
                }
                .help("服务器重连中")
                .popover(isPresented: $showToolbarSyncPopover, arrowEdge: .bottom) {
                    SyncStatusPopoverView()
                        .environmentObject(store)
                        .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                }
            }

            Button {
                store.showCmdPalette = true
            } label: {
                Label("搜索", systemImage: "magnifyingglass")
            }
            .help("快速打开 (⌘K)")

            Button {
                triggerQuickNewTask()
            } label: {
                Label("新建任务", systemImage: "plus")
            }
            .help("新建任务 (⌘N)")

            Menu {
                Button {
                    store.showDailyBriefing = true
                } label: {
                    Label("每日简报", systemImage: "sun.max")
                }

                Button {
                    Task {
                        await store.refresh()
                        store.showToast("数据已同步", kind: .success)
                    }
                } label: {
                    Label("立即同步", systemImage: "arrow.clockwise")
                }
                .disabled(store.isLoading)
            } label: {
                Label("更多", systemImage: "ellipsis.circle")
            }
            .help("更多操作")

            Button {
                withAnimation(LPTheme.Motion.snappy) {
                    store.showInspector.toggle()
                }
            } label: {
                Label("检查器", systemImage: "sidebar.right")
            }
            .help("切换检查器 (⌘⌥I)")
            .disabled(!hasInspectorSelection)
        }
    }

    private func triggerQuickNewTask() {
        if store.activeModule == .list {
            if store.scope == .today || store.scope == .done || store.scope == .trash {
                let due: String? = store.scope == .today ? DateHelper.todayKey() : nil
                store.selectedEventId = nil
                Task { await store.createAndSelectTask(title: "新任务", listId: nil, dueDate: due) }
            } else {
                store.focusQuickAdd = true
            }
        } else {
            store.sidebarSelection = .scope(.all)
            store.focusQuickAdd = true
        }
    }
}

// MARK: - Sync Status Popover

struct SyncStatusPopoverView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        return f
    }()

    private var statusBadge: (text: String, kind: LPStatusKind) {
        if store.syncState == "online" {
            return ("实时在线", .success)
        }
        return ("重连中", .warning)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.m) {
            HStack(spacing: LPTheme.Space.s) {
                LPIconTile(
                    store.syncState == "online" ? "checkmark.icloud" : "exclamationmark.icloud",
                    tint: store.syncState == "online" ? LPTheme.success : LPTheme.warning,
                    size: 30
                )
                VStack(alignment: .leading, spacing: 2) {
                    Text(store.activeProfile?.label ?? "LaPlace 服务器")
                        .font(LPTheme.Typography.calloutEmphasis)
                        .lineLimit(1)
                    Text(store.activeProfile?.serverUrl ?? "—")
                        .font(LPTheme.Typography.micro)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Spacer(minLength: LPTheme.Space.xs)
                LPStatusBadge(statusBadge.text, status: statusBadge.kind)
            }

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            VStack(alignment: .leading, spacing: 6) {
                infoRow("最近同步", store.lastSyncAt.map { Self.timeFormatter.string(from: $0) } ?? "尚未同步")
                if let srv = store.data?.server {
                    infoRow("服务版本", "v\(srv.version)")
                    if let clients = srv.onlineClients {
                        infoRow("在线设备", "\(clients) 台")
                    }
                }
            }

            HStack(spacing: LPTheme.Space.s) {
                LPActionButton(title: "立即同步", symbol: "arrow.clockwise", kind: .primary, size: .compact) {
                    Task {
                        await store.refresh()
                        store.showToast("数据已同步", kind: .success)
                    }
                }
                .disabled(store.isLoading)

                Spacer()

                LPActionButton(title: "服务器设置", kind: .subtle, size: .compact) {
                    store.activeModule = .settings
                }
            }
        }
        .padding(LPTheme.Space.l)
        .frame(width: 286)
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack {
            Text(label)
                .font(LPTheme.Typography.caption)
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .font(LPTheme.Typography.numeric(12, weight: .medium))
                .foregroundStyle(.primary)
        }
    }
}

// MARK: - Unified Sidebar (LaPlaceUI LPSidebarRow + LPSidebarGroupHeader + Footer)

struct SidebarView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @AppStorage("sidebar.lists.expanded") private var listsExpanded = true
    @AppStorage("sidebar.tools.expanded") private var toolsExpanded = true
    @AppStorage("sidebar.tags.expanded") private var tagsExpanded = false
    @AppStorage("sidebar.filters.expanded") private var filtersExpanded = false

    @State private var editingList: TaskListItem?
    @State private var deletingList: TaskListItem?
    @State private var editingTag: TagItem?
    @State private var editingFilter: FilterItem?
    @State private var showFooterSyncPopover = false

    private var todo: [TaskItem] {
        (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.status == "todo" && $0.parent_id == nil }
    }

    private func dueKey(_ t: TaskItem) -> String { DateHelper.datePart(t.due_date ?? t.start_date) }

    var body: some View {
        let today = DateHelper.todayKey()
        let next7 = DateHelper.offsetKey(7)
        let lists = store.data?.lists ?? []
        let tags = store.data?.tags ?? []
        let filters = store.data?.filters ?? []

        let todayTasksCount = todo.filter { TaskTimeHelper.appearsInToday($0) }.count
        let todayActiveEventsCount = CalendarEventHelper.events(
            on: Date(),
            calendars: store.data?.calendars,
            events: store.data?.calendarEvents
        ).filter { CalendarEventHelper.liveState($0, on: today) != .past }.count

        List {
            // 1. Primary Views (Calendar first, then Today & Task Scopes)
            Section("日程与任务") {
                LPSidebarRow(
                    "日历",
                    systemImage: "calendar",
                    badge: todayActiveEventsCount,
                    isSelected: store.sidebarSelection == .tool(.calendar),
                    iconTint: store.sidebarSelection == .tool(.calendar) ? nil : LPTheme.danger
                ) {
                    store.sidebarSelection = .tool(.calendar)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))

                LPSidebarRow(
                    "今天",
                    systemImage: "sun.max.fill",
                    badge: todayTasksCount + todayActiveEventsCount,
                    isSelected: store.sidebarSelection == .scope(.today),
                    iconTint: store.sidebarSelection == .scope(.today) ? nil : LPTheme.warning
                ) {
                    store.sidebarSelection = .scope(.today)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))

                LPSidebarRow(
                    "最近 7 天",
                    systemImage: "calendar.badge.clock",
                    badge: todo.filter { let d = dueKey($0); return d.isEmpty || d <= next7 }.count,
                    isSelected: store.sidebarSelection == .scope(.next7),
                    iconTint: store.sidebarSelection == .scope(.next7) ? nil : LPTheme.info
                ) {
                    store.sidebarSelection = .scope(.next7)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))

                LPSidebarRow(
                    "全部任务",
                    systemImage: "square.stack",
                    badge: todo.count,
                    isSelected: store.sidebarSelection == .scope(.all)
                ) {
                    store.sidebarSelection = .scope(.all)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))

                LPSidebarRow(
                    "已完成",
                    systemImage: "checkmark.circle",
                    isSelected: store.sidebarSelection == .scope(.done)
                ) {
                    store.sidebarSelection = .scope(.done)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))

                LPSidebarRow(
                    "垃圾桶",
                    systemImage: "trash",
                    badge: (store.data?.deletedTasks ?? []).count,
                    isSelected: store.sidebarSelection == .scope(.trash)
                ) {
                    store.sidebarSelection = .scope(.trash)
                }
                .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
            }

            // 2. User Lists
            Section {
                if listsExpanded {
                    ForEach(lists) { l in
                        let selected = store.sidebarSelection == .scope(.list(l.id))
                        LPSidebarRow(
                            l.name,
                            dotColor: LPListTheme.listColor(l),
                            badge: todo.filter { $0.list_id == l.id }.count,
                            isSelected: selected
                        ) {
                            store.sidebarSelection = .scope(.list(l.id))
                        }
                        .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                        .contextMenu {
                            Button("编辑清单…") { editingList = l }
                            Divider()
                            Button("删除清单", role: .destructive) { deletingList = l }
                        }
                    }
                }
            } header: {
                LPSidebarGroupHeader(
                    "清单",
                    count: listsExpanded ? nil : lists.count,
                    isExpanded: $listsExpanded,
                    addHelp: "新建清单"
                ) {
                    listsExpanded = true
                    store.showNewListSheet = true
                }
            }

            // 3. Workspace Tools
            Section {
                if toolsExpanded {
                    ForEach(MainModule.tools.filter { $0 != .calendar }) { m in
                        let active = store.sidebarSelection == .tool(m)
                        LPSidebarRow(
                            m.label,
                            systemImage: m.symbol,
                            isSelected: active
                        ) {
                            store.sidebarSelection = .tool(m)
                        }
                        .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                    }
                }
            } header: {
                LPSidebarGroupHeader("工作区", isExpanded: $toolsExpanded)
            }

            // 4. Tags
            Section {
                if tagsExpanded {
                    if tags.isEmpty {
                        Button {
                            store.showNewTagSheet = true
                        } label: {
                            Text("新建标签")
                                .font(LPTheme.Typography.caption)
                                .foregroundStyle(.tertiary)
                                .padding(.horizontal, LPTheme.Space.l)
                                .padding(.vertical, LPTheme.Space.xs)
                        }
                        .buttonStyle(.plain)
                        .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                    } else {
                        ForEach(tags) { tg in
                            let active = store.sidebarSelection == .scope(.tag(tg.name))
                            let tagColor = tg.color.map { Color(hexString: $0) }
                            LPSidebarRow(
                                tg.name,
                                systemImage: "number",
                                badge: todo.filter { $0.tags.contains(tg.name) }.count,
                                isSelected: active,
                                iconTint: active ? nil : tagColor
                            ) {
                                store.sidebarSelection = .scope(.tag(tg.name))
                            }
                            .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                            .contextMenu {
                                Button("编辑标签…") { editingTag = tg }
                                Divider()
                                Button("删除标签", role: .destructive) {
                                    Task { await store.deleteTag(tg) }
                                }
                            }
                        }
                    }
                }
            } header: {
                LPSidebarGroupHeader(
                    "标签",
                    count: tags.isEmpty ? nil : tags.count,
                    isExpanded: $tagsExpanded,
                    addHelp: "新建标签"
                ) {
                    tagsExpanded = true
                    store.showNewTagSheet = true
                }
            }

            // 5. Filters
            Section {
                if filtersExpanded {
                    if filters.isEmpty {
                        Button {
                            store.showNewFilterSheet = true
                        } label: {
                            Text("新建过滤器")
                                .font(LPTheme.Typography.caption)
                                .foregroundStyle(.tertiary)
                                .padding(.horizontal, LPTheme.Space.l)
                                .padding(.vertical, LPTheme.Space.xs)
                        }
                        .buttonStyle(.plain)
                        .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                    } else {
                        ForEach(filters) { f in
                            let active = store.sidebarSelection == .scope(.filter(f.id))
                            let fltColor = f.color.map { Color(hexString: $0) }
                            LPSidebarRow(
                                f.name,
                                systemImage: "line.3.horizontal.decrease",
                                isSelected: active,
                                iconTint: active ? nil : fltColor
                            ) {
                                store.sidebarSelection = .scope(.filter(f.id))
                            }
                            .listRowInsets(EdgeInsets(top: 1, leading: 6, bottom: 1, trailing: 6))
                            .contextMenu {
                                Button("编辑过滤器…") { editingFilter = f }
                                Divider()
                                Button("删除过滤器", role: .destructive) {
                                    Task { await store.deleteFilter(f.id) }
                                }
                            }
                        }
                    }
                }
            } header: {
                LPSidebarGroupHeader(
                    "过滤器",
                    count: filters.isEmpty ? nil : filters.count,
                    isExpanded: $filtersExpanded,
                    addHelp: "新建过滤器"
                ) {
                    filtersExpanded = true
                    store.showNewFilterSheet = true
                }
            }
        }
        .listStyle(.sidebar)
        .listItemTint(.monochrome)
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .bottom)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            sidebarFooter
        }
        .navigationTitle("LaPlace List")
        .sheet(item: $editingList) { l in
            ListEditorSheet(editing: l)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $editingTag) { tg in
            TagEditorSheet(editing: tg)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $editingFilter) { f in
            FilterEditorSheet(editing: f)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .confirmationDialog(
            "删除清单“\(deletingList?.name ?? "")”？",
            isPresented: Binding(get: { deletingList != nil }, set: { if !$0 { deletingList = nil } }),
            titleVisibility: .visible
        ) {
            Button("删除", role: .destructive) {
                if let l = deletingList { Task { await store.deleteList(l.id) } }
                deletingList = nil
            }
        } message: {
            Text("清单中的任务不会被删除，仍保留在「全部任务」中。")
        }
    }

    // MARK: - Unified Sidebar Footer (Sync Capsule + App Switcher + New List + Settings)

    private var syncFooterState: (icon: String, title: String, subtitle: String, tint: Color) {
        if store.isLoading {
            return ("arrow.triangle.2.circlepath.icloud", "正在同步…", store.activeProfile?.label ?? "同步中", LPTheme.info)
        }
        if store.syncState == "online" {
            return ("checkmark.icloud", "实时已连接", store.activeProfile?.label ?? "LaPlace 服务器", LPTheme.success)
        }
        return ("exclamationmark.icloud", "正在重连…", store.activeProfile?.label ?? "检查服务器连接", LPTheme.warning)
    }

    private var sidebarFooter: some View {
        let state = syncFooterState
        let settingsSelected = store.activeModule == .settings

        return VStack(alignment: .leading, spacing: LPTheme.Space.s) {
            LPSidebarSyncCapsule(
                icon: state.icon,
                title: state.title,
                subtitle: state.subtitle,
                tint: state.tint,
                isSyncing: store.isLoading,
                helpText: "云同步状态与操作 (⌘R)"
            ) {
                showFooterSyncPopover.toggle()
            }
            .popover(isPresented: $showFooterSyncPopover, arrowEdge: .trailing) {
                SyncStatusPopoverView()
                    .environmentObject(store)
                    .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
            }

            HStack(spacing: LPTheme.Space.xs) {
                LPAppSwitcherMenu(currentApp: .list, showsLabel: false)

                SidebarFooterPillButton(
                    title: "新建清单",
                    systemImage: "plus",
                    isSelected: false,
                    help: "新建清单 (⌘⇧N)"
                ) {
                    store.showNewListSheet = true
                }

                Spacer(minLength: 0)

                SidebarFooterPillButton(
                    title: "设置",
                    systemImage: "gearshape",
                    isSelected: settingsSelected,
                    help: "设置 (⌘,)"
                ) {
                    store.activeModule = .settings
                }
            }
        }
        .padding(.horizontal, LPTheme.Space.m)
        .padding(.top, LPTheme.Space.s)
        .padding(.bottom, LPTheme.Space.m)
    }
}

// MARK: - Detail Router

private struct SidebarFooterPillButton: View {
    let title: String
    let systemImage: String
    let isSelected: Bool
    let help: String
    let action: () -> Void

    @State private var hovering = false
    @LPAmbient private var ambient

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
        Button(action: action) {
            HStack(spacing: 4) {
                Image(systemName: systemImage)
                    .font(.system(size: 11.5, weight: isSelected ? .semibold : .medium))
                Text(title)
                    .font(LPTheme.Typography.captionEmphasis)
                    .lineLimit(1)
            }
            .foregroundStyle(isSelected ? ambient.accent : (hovering ? Color.primary : Color.secondary))
            .padding(.horizontal, LPTheme.Space.s)
            .frame(minHeight: 28)
            .background(
                shape.fill(
                    isSelected
                        ? ambient.accentSelectionFill
                        : (hovering ? LPTheme.Surface.hover : Color.clear)
                )
            )
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .lpAnimation(LPTheme.Motion.hover, value: hovering)
        .help(help)
    }
}

struct DetailRouterView: View {
    @EnvironmentObject var store: AppStore

    var body: some View {
        switch store.activeModule {
        case .list:      ListAndDetailView()
        case .kanban:    KanbanView()
        case .matrix:    MatrixView()
        case .calendar:  CalendarView()
        case .countdown: CountdownView()
        case .stats:     StatsView()
        case .ai:        AiView()
        case .sticky:    StickyNotesView()
        case .settings:  SettingsView()
        }
    }
}

// MARK: - List Editor Sheet

struct ListEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let editing: TaskListItem?

    @State private var name = ""
    @State private var colorHex = "#2E9E83"
    @State private var symbol = "list.bullet"
    @State private var kind = "task"
    @State private var viewMode = "list"

    private let colors = LPListTheme.colorHexPalette
    private let symbols = [
        "list.bullet", "checklist", "star.fill", "flag.fill", "bookmark.fill", "folder.fill",
        "briefcase.fill", "house.fill", "cart.fill", "book.fill", "graduationcap.fill", "heart.fill",
        "airplane", "dumbbell.fill", "lightbulb.fill", "hammer.fill", "gift.fill", "doc.text",
    ]

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                Text(editing == nil ? "新建清单" : "编辑清单")
                    .lpTitle2()

                HStack(spacing: LPTheme.Space.m) {
                    LPIconBadge(symbol: symbol, color: Color(hexString: colorHex), size: 38)
                    LPTextField(placeholder: "清单名称", text: $name, onSubmit: save)
                }

                VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                    Text("主题颜色")
                        .font(LPTheme.Typography.captionEmphasis)
                        .foregroundStyle(.secondary)
                    HStack(spacing: 10) {
                        ForEach(colors, id: \.self) { c in
                            let selected = colorHex.uppercased() == c.uppercased()
                            Button { colorHex = c } label: {
                                ZStack {
                                    Circle()
                                        .fill(Color(hexString: c))
                                        .frame(width: 20, height: 20)
                                    if selected {
                                        Circle()
                                            .strokeBorder(Color(hexString: c), lineWidth: 1.75)
                                            .frame(width: 26, height: 26)
                                    }
                                }
                                .frame(width: 28, height: 28)
                                .contentShape(Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                    Text("图标")
                        .font(LPTheme.Typography.captionEmphasis)
                        .foregroundStyle(.secondary)
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: LPTheme.Space.s), count: 9), spacing: LPTheme.Space.s) {
                        ForEach(symbols, id: \.self) { s in
                            Button { symbol = s } label: {
                                Image(systemName: s)
                                    .font(.system(size: 13, weight: .medium))
                                    .frame(width: 30, height: 30)
                                    .foregroundStyle(symbol == s ? Color.white : Color.secondary)
                                    .background(
                                        symbol == s ? Color(hexString: colorHex) : ambient.surface(.inset),
                                        in: RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                    )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                HStack {
                    Text("默认视图")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    LPSegmented(
                        selection: $viewMode,
                        options: [
                            LPSegmentedOption("list", "列表"),
                            LPSegmentedOption("kanban", "看板"),
                        ],
                        fill: false
                    )
                }
            }
            .padding(LPTheme.Space.xl)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: editing == nil ? "创建清单" : "保存", kind: .primary, size: .compact) { save() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 420)
        .lpCanvasBackground()
        .onAppear {
            if let l = editing {
                name = l.name
                colorHex = l.color ?? colorHex
                symbol = LPListTheme.listSymbol(l)
                kind = "task"
                viewMode = l.view_mode == "kanban" ? "kanban" : "list"
            }
        }
    }

    private func save() {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty else { return }
        Task {
            if let l = editing {
                await store.updateList(l.id, patch: ["name": n, "color": colorHex, "icon": symbol, "view_mode": viewMode])
            } else {
                await store.createList(name: n, symbol: symbol, color: colorHex, kind: "task", viewMode: viewMode)
            }
        }
        dismiss()
    }
}

// MARK: - Tag Editor Sheet

struct TagEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let editing: TagItem?

    @State private var name = ""
    @State private var colorHex = "#2E9E83"
    private let colors = LPListTheme.colorHexPalette

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                Text(editing == nil ? "新建标签" : "编辑标签")
                    .lpTitle2()

                LPTextField(placeholder: "标签名称", text: $name, symbol: "number", onSubmit: save)

                VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                    Text("标签颜色")
                        .font(LPTheme.Typography.captionEmphasis)
                        .foregroundStyle(.secondary)
                    HStack(spacing: 10) {
                        ForEach(colors, id: \.self) { c in
                            let selected = colorHex.uppercased() == c.uppercased()
                            Button { colorHex = c } label: {
                                ZStack {
                                    Circle()
                                        .fill(Color(hexString: c))
                                        .frame(width: 20, height: 20)
                                    if selected {
                                        Circle()
                                            .strokeBorder(Color(hexString: c), lineWidth: 1.75)
                                            .frame(width: 26, height: 26)
                                    }
                                }
                                .frame(width: 28, height: 28)
                                .contentShape(Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .padding(LPTheme.Space.xl)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: editing == nil ? "创建" : "保存", kind: .primary, size: .compact, action: save)
                    .keyboardShortcut(.defaultAction)
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "#", with: "").isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 390)
        .lpCanvasBackground()
        .onAppear {
            if let tg = editing {
                name = tg.name
                colorHex = tg.color ?? colorHex
            }
        }
    }

    private func save() {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "#", with: "")
        guard !clean.isEmpty else { return }
        let color = colorHex
        Task {
            if let tg = editing {
                await store.updateTag(tg.id, name: clean, color: color)
            } else {
                await store.createTag(name: clean, color: color)
            }
        }
        dismiss()
    }
}

// MARK: - Filter Editor Sheet

struct FilterEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let editing: FilterItem?

    private struct DraftCondition: Identifiable {
        let id = UUID()
        var field: String = "priority"
        var op: String = "gte"
        var stringVal: String = ""
        var intVal: Int = 3
    }

    @State private var name = ""
    @State private var colorHex = "#2563EB"
    @State private var logic = "AND"
    @State private var conditions: [DraftCondition] = [DraftCondition()]

    private let colors = LPListTheme.colorHexPalette

    var body: some View {
        let taskLists = (store.data?.lists ?? []).filter { $0.kind == "task" }
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                    Text(editing == nil ? "新建过滤器" : "编辑过滤器")
                        .lpTitle2()

                    LPTextField(placeholder: "过滤器名称", text: $name, symbol: "line.3.horizontal.decrease")

                    HStack {
                        Text("标识颜色")
                            .font(LPTheme.Typography.callout)
                            .foregroundStyle(.secondary)
                        Spacer()
                        HStack(spacing: 6) {
                            ForEach(colors, id: \.self) { c in
                                let selected = colorHex.uppercased() == c.uppercased()
                                Button { colorHex = c } label: {
                                    ZStack {
                                        Circle()
                                            .fill(Color(hexString: c))
                                            .frame(width: 18, height: 18)
                                        if selected {
                                            Circle()
                                                .strokeBorder(Color(hexString: c), lineWidth: 1.5)
                                                .frame(width: 24, height: 24)
                                        }
                                    }
                                    .frame(width: 26, height: 26)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    HStack {
                        Text("匹配逻辑")
                            .font(LPTheme.Typography.callout)
                            .foregroundStyle(.secondary)
                        Spacer()
                        LPSegmented(
                            selection: $logic,
                            options: [
                                LPSegmentedOption("AND", "满足全部"),
                                LPSegmentedOption("OR", "满足任一"),
                            ],
                            fill: false
                        )
                    }

                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                    VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                        HStack {
                            Text("过滤规则")
                                .font(LPTheme.Typography.calloutEmphasis)
                                .foregroundStyle(.secondary)
                            Spacer()
                            LPActionButton(title: "添加条件", symbol: "plus", kind: .subtle, size: .compact) {
                                conditions.append(DraftCondition())
                            }
                        }

                        ForEach($conditions) { $cond in
                            HStack(spacing: LPTheme.Space.s) {
                                LPMenuPicker(
                                    selection: $cond.field,
                                    options: [
                                        .init(value: "priority", label: "优先级"),
                                        .init(value: "tag", label: "标签包含"),
                                        .init(value: "list_id", label: "所属清单"),
                                        .init(value: "status", label: "任务状态"),
                                    ],
                                    width: 112,
                                    height: 32
                                )
                                .onChange(of: cond.field) { _, f in
                                    switch f {
                                    case "priority": cond.op = "gte"; cond.intVal = 3
                                    case "status": cond.op = "eq"; cond.stringVal = "todo"
                                    case "list_id": cond.op = "eq"; cond.stringVal = taskLists.first?.id ?? ""
                                    default: cond.op = "eq"; cond.stringVal = store.data?.tags.first?.name ?? ""
                                    }
                                }

                                switch cond.field {
                                case "priority":
                                    LPMenuPicker(
                                        selection: $cond.op,
                                        options: [
                                            .init(value: "gte", label: "≥"),
                                            .init(value: "eq", label: "="),
                                        ],
                                        width: 64,
                                        height: 32
                                    )
                                    LPMenuPicker(
                                        selection: $cond.intVal,
                                        options: [
                                            .init(value: 5, label: "高优先级"),
                                            .init(value: 3, label: "中优先级"),
                                            .init(value: 1, label: "低优先级"),
                                            .init(value: 0, label: "无优先级"),
                                        ],
                                        height: 32
                                    )
                                case "status":
                                    LPMenuPicker(
                                        selection: $cond.stringVal,
                                        options: [
                                            .init(value: "todo", label: "待办"),
                                            .init(value: "done", label: "已完成"),
                                            .init(value: "wontdo", label: "已放弃"),
                                        ],
                                        height: 32
                                    )
                                case "list_id":
                                    LPMenuPicker(
                                        selection: $cond.stringVal,
                                        options: [.init(value: "", label: "未归属清单")] + taskLists.map { .init(value: $0.id, label: $0.name) },
                                        height: 32
                                    )
                                default:
                                    LPTextField(placeholder: "标签名称（不含 #）", text: $cond.stringVal, height: 32)
                                }

                                if conditions.count > 1 {
                                    LPIconButton(symbol: "minus.circle", help: "移除条件", size: 28) {
                                        let cid = cond.id
                                        conditions.removeAll { $0.id == cid }
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(LPTheme.Space.xl)
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: editing == nil ? "创建过滤器" : "保存", kind: .primary, size: .compact, action: save)
                    .keyboardShortcut(.defaultAction)
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || conditions.isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 500, height: 430)
        .lpCanvasBackground()
        .onAppear {
            if let f = editing {
                name = f.name
                colorHex = f.color ?? colorHex
                logic = f.rules?.logic ?? "AND"
                if let existing = f.rules?.conditions, !existing.isEmpty {
                    conditions = existing.map { c in
                        DraftCondition(
                            field: c.field,
                            op: c.op,
                            stringVal: c.value.stringValue,
                            intVal: c.value.intValue
                        )
                    }
                }
            }
        }
    }

    private func save() {
        let clean = name.trimmingCharacters(in: .whitespaces)
        guard !clean.isEmpty else { return }
        let condDicts: [[String: Any]] = conditions.map { c in
            let val: Any = c.field == "priority"
                ? c.intVal
                : c.stringVal.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "#", with: "")
            return ["field": c.field, "op": c.field == "priority" ? c.op : "eq", "value": val]
        }
        let rules: [String: Any] = ["logic": logic, "conditions": condDicts]
        let editId = editing?.id
        let color = colorHex
        Task {
            await store.saveFilter(id: editId, name: clean, color: color, rules: rules)
        }
        dismiss()
    }
}

// MARK: - Menu Bar Companion

struct MenuBarQuickView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient
    @State private var quickInput = ""

    private var todayTasks: [TaskItem] {
        (store.data?.tasks ?? [])
            .filter { $0.kind == "task" && $0.status == "todo" && TaskTimeHelper.appearsInToday($0) }
            .sorted { a, b in
                let sa = TaskTimeHelper.todaySlot(for: a)
                let sb = TaskTimeHelper.todaySlot(for: b)
                if sa.sortMinutes != sb.sortMinutes { return sa.sortMinutes < sb.sortMinutes }
                if sa.subOrder != sb.subOrder { return sa.subOrder < sb.subOrder }
                return a.priority > b.priority
            }
    }

    private var activeEvents: [CalendarEventItem] {
        let td = DateHelper.todayKey()
        return CalendarEventHelper.events(
            on: Date(),
            calendars: store.data?.calendars,
            events: store.data?.calendarEvents
        ).filter { CalendarEventHelper.liveState($0, on: td) != .past }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: LPTheme.Space.s) {
                LaPlaceEmblemView(size: 18, tint: ambient.accent)
                Text("今天")
                    .font(LPTheme.Typography.headline)
                Spacer()
                Text("\(activeEvents.count) 日程 · \(todayTasks.count) 待办")
                    .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, LPTheme.Space.l)
            .padding(.top, LPTheme.Space.m)
            .padding(.bottom, LPTheme.Space.s + 2)

            if store.activeProfile != nil {
                LPTextField("添加今日任务…", text: $quickInput, symbol: "plus", height: 32) {
                    let t = quickInput.trimmingCharacters(in: .whitespaces)
                    guard !t.isEmpty else { return }
                    quickInput = ""
                    Task { await store.quickAddTask(t, defaultDue: DateHelper.todayKey()) }
                }
                .padding(.horizontal, LPTheme.Space.l)
                .padding(.bottom, LPTheme.Space.m)

                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                if todayTasks.isEmpty && activeEvents.isEmpty {
                    Text("今日日程与待办已全部完成")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, LPTheme.Space.xl)
                } else {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(activeEvents.prefix(4)) { ev in
                            let ongoing = CalendarEventHelper.liveState(ev, on: DateHelper.todayKey()) == .ongoing
                            HStack(spacing: LPTheme.Space.s + 1) {
                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                    .fill(ambient.accent)
                                    .frame(width: 3.5, height: 14)
                                Text(ev.title)
                                    .font(ongoing ? LPTheme.Typography.calloutEmphasis : LPTheme.Typography.callout)
                                    .lineLimit(1)
                                Spacer(minLength: 6)
                                if ongoing {
                                    LPStatusBadge("进行中", status: .info)
                                } else {
                                    Text(CalendarEventHelper.timeRangeText(ev))
                                        .font(LPTheme.Typography.numeric(11, weight: .medium))
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .padding(.horizontal, LPTheme.Space.l)
                            .padding(.vertical, 7)
                        }

                        ForEach(todayTasks.prefix(6)) { t in
                            let slot = TaskTimeHelper.todaySlot(for: t)
                            HStack(spacing: LPTheme.Space.s) {
                                PriorityCheckbox(priority: t.priority, status: t.status, size: 15.5) {
                                    Task { await store.updateTask(t.id, patch: ["status": "done"]) }
                                }
                                Text(t.title)
                                    .font(LPTheme.Typography.callout)
                                    .lineLimit(1)
                                if slot.isExpired {
                                    LPStatusBadge("已过期", status: .error)
                                }
                                Spacer(minLength: 4)
                                Text(slot.timeLabel)
                                    .font(LPTheme.Typography.numeric(11, weight: .medium))
                                    .foregroundStyle(slot.isExpired ? LPTheme.danger : Color.secondary)
                            }
                            .padding(.horizontal, LPTheme.Space.l)
                            .padding(.vertical, 7)
                        }
                    }
                    .padding(.vertical, LPTheme.Space.xs)
                }
            } else {
                Text("尚未连接服务器")
                    .font(LPTheme.Typography.callout)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, LPTheme.Space.l)
                    .padding(.bottom, LPTheme.Space.m)
            }

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack {
                Button("打开主窗口") {
                    NSApp.activate(ignoringOtherApps: true)
                    NSApp.windows.first(where: { $0.canBecomeMain })?.makeKeyAndOrderFront(nil)
                }
                .buttonStyle(.plain)
                .font(LPTheme.Typography.captionEmphasis)
                .foregroundStyle(ambient.accent)

                Spacer()

                Button("退出") { NSApp.terminate(nil) }
                    .buttonStyle(.plain)
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, LPTheme.Space.l)
            .padding(.vertical, LPTheme.Space.s + 2)
        }
        .frame(width: 316)
    }
}
