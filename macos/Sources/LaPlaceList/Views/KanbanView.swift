import LaPlaceUI
import SwiftUI

struct KanbanView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var addingColKey: String?
    @State private var newCardTitle: String = ""
    @State private var editingList: TaskListItem?
    @State private var deletingList: TaskListItem?
    @State private var dropTargetColKey: String?
    @FocusState private var addFieldFocused: Bool

    private let columnWidth: CGFloat = 290

    private var taskLists: [TaskListItem] {
        (store.data?.lists ?? []).filter { $0.kind == "task" }
    }

    private var validListIds: Set<String> {
        Set(taskLists.map(\.id))
    }

    private var allTasks: [TaskItem] {
        (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.parent_id == nil }
    }

    private var unassignedTasks: [TaskItem] {
        let validIds = validListIds
        return allTasks.filter { t in
            guard let lid = t.list_id, !lid.isEmpty else { return true }
            return !validIds.contains(lid)
        }
    }

    private var headerSubtitle: String {
        "\(taskLists.count) 个清单 · \(allTasks.count) 项任务"
    }

    private func orderedTasks(for listId: String?) -> [TaskItem] {
        let matching: [TaskItem]
        if let listId {
            matching = allTasks.filter { $0.list_id == listId }
        } else {
            matching = unassignedTasks
        }
        let openPinned = matching.filter { $0.status == "todo" && $0.is_pinned }
        let openRegular = matching.filter { $0.status == "todo" && !$0.is_pinned }
        let closed = matching.filter { $0.status != "todo" }
        return openPinned + openRegular + closed
    }

    var body: some View {
        let lists = taskLists
        let unassigned = unassignedTasks

        VStack(spacing: 0) {
            LPWorkspaceHeader(
                title: "看板",
                subtitle: headerSubtitle
            ) {
                LPActionButton(title: "新建清单", symbol: "plus", kind: .primary, size: .compact) {
                    store.showNewListSheet = true
                }
            }

            ScrollView(.horizontal) {
                HStack(alignment: .top, spacing: LPTheme.Space.l) {
                    ForEach(lists) { list in
                        column(
                            list: list,
                            title: list.name,
                            dotColor: LPListTheme.listColor(list),
                            colTasks: orderedTasks(for: list.id)
                        )
                    }
                    if lists.isEmpty || !unassigned.isEmpty {
                        column(
                            list: nil,
                            title: "未归属",
                            dotColor: nil,
                            colTasks: orderedTasks(for: nil)
                        )
                    }
                }
                .padding(LPListTheme.pagePadding)
                .frame(maxHeight: .infinity, alignment: .top)
            }
        }
        .lpCanvasBackground()
        .sheet(item: $editingList) { l in
            ListEditorSheet(editing: l)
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
            Text("清单中的任务不会被删除，将移入「未归属」列并保留在「全部任务」中。")
        }
    }

    private func column(
        list: TaskListItem?,
        title: String,
        dotColor: Color?,
        colTasks: [TaskItem]
    ) -> some View {
        let colKey = list?.id ?? "__unassigned__"

        return VStack(alignment: .leading, spacing: LPTheme.Space.m) {
            HStack(alignment: .center, spacing: LPTheme.Space.s) {
                Circle()
                    .fill(dotColor ?? Color.secondary.opacity(0.45))
                    .frame(width: 8, height: 8)
                Text(title)
                    .font(LPTheme.Typography.calloutEmphasis)
                    .lineLimit(1)
                Text("\(colTasks.count)")
                    .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(Capsule().fill(Color.primary.opacity(0.06)))
                Spacer()
                if let list {
                    Menu {
                        Button("编辑清单…") {
                            editingList = list
                        }
                        Divider()
                        Button("删除清单", role: .destructive) {
                            deletingList = list
                        }
                    } label: {
                        Image(systemName: "ellipsis")
                            .font(.system(size: 12))
                            .foregroundStyle(.tertiary)
                            .frame(width: 24, height: 24)
                    }
                    .menuIndicator(.hidden)
                    .buttonStyle(.plain)
                    .fixedSize()
                }
            }
            .padding(.horizontal, LPTheme.Space.xs)

            ScrollView(.vertical, showsIndicators: false) {
                VStack(spacing: LPTheme.Space.s) {
                    ForEach(colTasks) { t in card(t) }
                    addRow(colKey: colKey, listId: list?.id)
                }
                .padding(2)
            }
        }
        .padding(LPTheme.Space.m)
        .frame(width: columnWidth)
        .frame(maxHeight: .infinity, alignment: .top)
        .lpSurface(.inset, radius: LPTheme.Radius.card)
        .overlay {
            if dropTargetColKey == colKey {
                RoundedRectangle(cornerRadius: LPTheme.Radius.card, style: .continuous)
                    .strokeBorder(ambient.accent.opacity(0.65), lineWidth: 1.5)
            }
        }
        .dropDestination(for: String.self) { items, _ in
            guard let taskId = items.first else { return false }
            let targetListId = list?.id
            let currentListId = store.data?.tasks.first(where: { $0.id == taskId })?.list_id
            if currentListId == targetListId {
                return true
            }
            moveTask(taskId, toListId: targetListId)
            return true
        } isTargeted: { targeted in
            if targeted {
                dropTargetColKey = colKey
            } else if dropTargetColKey == colKey {
                dropTargetColKey = nil
            }
        }
    }

    private func card(_ t: TaskItem) -> some View {
        let due = DateHelper.shortDueLabel(t)
        let done = t.status == "done"
        let isClosed = t.status != "todo"
        let selected = store.selectedTaskId == t.id
        let lists = taskLists

        return LPSoftCard(radius: LPTheme.Radius.control, padding: LPTheme.Space.m, shadow: LPTheme.Shadow.hairline) {
            HStack(alignment: .top, spacing: LPTheme.Space.s + 1) {
                PriorityCheckbox(priority: t.priority, status: t.status, size: 16.5) {
                    Task { await store.updateTask(t.id, patch: ["status": done ? "todo" : "done"]) }
                }
                .padding(.top, 1.5)

                VStack(alignment: .leading, spacing: 5) {
                    Text(t.title)
                        .font(LPTheme.Typography.callout)
                        .strikethrough(isClosed)
                        .foregroundStyle(isClosed ? .secondary : .primary)
                        .fixedSize(horizontal: false, vertical: true)

                    if t.is_pinned || !due.text.isEmpty || !t.checklist.isEmpty {
                        HStack(spacing: LPTheme.Space.s) {
                            if t.is_pinned {
                                Image(systemName: "pin.fill")
                                    .font(.system(size: 9.5))
                                    .foregroundStyle(store.accentColor)
                            }
                            if !due.text.isEmpty {
                                Text(due.text)
                                    .font(LPTheme.Typography.micro)
                                    .foregroundStyle(due.isOverdue ? LPTheme.danger : .secondary)
                            }
                            if !t.checklist.isEmpty {
                                Text("\(t.checklist.filter(\.done).count)/\(t.checklist.count)")
                                    .font(LPTheme.Typography.numeric(11, weight: .medium))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .overlay {
            if selected {
                RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                    .strokeBorder(ambient.accent, lineWidth: 1.5)
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous))
        .onTapGesture {
            store.selectedEventId = nil
            store.selectedTaskId = t.id
            store.showInspector = true
        }
        .draggable(t.id)
        .contextMenu {
            Button(done ? "标记未完成" : "标记完成") {
                Task { await store.updateTask(t.id, patch: ["status": done ? "todo" : "done"]) }
            }
            if !lists.isEmpty || t.list_id != nil {
                Menu("移动到…") {
                    ForEach(lists) { target in
                        Button {
                            moveTask(t.id, toListId: target.id)
                        } label: {
                            if target.id == t.list_id {
                                Label(target.name, systemImage: "checkmark")
                            } else {
                                Text(target.name)
                            }
                        }
                        .disabled(target.id == t.list_id)
                    }
                    if !lists.isEmpty {
                        Divider()
                    }
                    Button {
                        moveTask(t.id, toListId: nil)
                    } label: {
                        if t.list_id == nil {
                            Label("未归属", systemImage: "checkmark")
                        } else {
                            Text("未归属")
                        }
                    }
                    .disabled(t.list_id == nil)
                }
            }
            Divider()
            Button("删除任务", role: .destructive) {
                Task { await store.deleteTask(t.id) }
            }
        }
    }

    @ViewBuilder
    private func addRow(colKey: String, listId: String?) -> some View {
        if addingColKey == colKey {
            HStack(spacing: LPTheme.Space.s) {
                Image(systemName: "plus")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(ambient.accent)
                TextField("输入任务标题…", text: $newCardTitle)
                    .textFieldStyle(.plain)
                    .font(LPTheme.Typography.callout)
                    .focused($addFieldFocused)
                    .onSubmit { addCard(listId: listId) }
                    .onExitCommand { cancelAdd() }
            }
            .padding(.horizontal, LPTheme.Space.m)
            .frame(height: 36)
            .background(
                RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                    .fill(ambient.surface(.raised))
            )
            .overlay(
                RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                    .strokeBorder(ambient.accent.opacity(0.6), lineWidth: 1.25)
            )
            .onChange(of: addFieldFocused) { _, focused in
                if !focused && newCardTitle.trimmingCharacters(in: .whitespaces).isEmpty { cancelAdd() }
            }
        } else {
            Button {
                newCardTitle = ""
                addingColKey = colKey
                DispatchQueue.main.async { addFieldFocused = true }
            } label: {
                HStack(spacing: 6) {
                    Image(systemName: "plus").font(.system(size: 11.5, weight: .semibold))
                    Text("添加卡片").font(LPTheme.Typography.captionEmphasis)
                    Spacer()
                }
                .foregroundStyle(.secondary)
                .padding(.horizontal, LPTheme.Space.s)
                .frame(height: 32)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private func cancelAdd() {
        newCardTitle = ""
        addingColKey = nil
    }

    private func addCard(listId: String?) {
        let txt = newCardTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !txt.isEmpty else { return }
        newCardTitle = ""
        addingColKey = nil
        Task { await store.quickAddTask(txt, listId: listId) }
    }

    private func moveTask(_ taskId: String, toListId targetListId: String?) {
        Task {
            let listVal: Any = targetListId ?? NSNull()
            await store.updateTask(
                taskId,
                patch: ["list_id": listVal, "section_id": NSNull()],
                toast: "已移动卡片"
            )
        }
    }
}
