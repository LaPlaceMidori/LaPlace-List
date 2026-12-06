import LaPlaceUI
import SwiftUI

struct KanbanView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var addingColKey: String?
    @State private var newCardTitle: String = ""
    @State private var showNewSection = false
    @State private var newSecName: String = ""
    @State private var selectedBoardListId: String = ""
    @FocusState private var addFieldFocused: Bool

    private let columnWidth: CGFloat = 290

    private var taskLists: [TaskListItem] {
        (store.data?.lists ?? []).filter { $0.kind == "task" }
    }

    private var isScopedList: Bool {
        if case .list = store.scope { return true }
        return false
    }

    private var activeList: TaskListItem? {
        if case .list(let id) = store.scope { return taskLists.first(where: { $0.id == id }) }
        if selectedBoardListId == "__unassigned__" { return nil }
        if !selectedBoardListId.isEmpty, let picked = taskLists.first(where: { $0.id == selectedBoardListId }) {
            return picked
        }
        return taskLists.first(where: { $0.view_mode == "kanban" })
            ?? taskLists.first
    }

    private var activeListId: String? {
        activeList?.id
    }

    private var sections: [SectionItem] {
        (store.data?.sections ?? []).filter { $0.list_id == activeListId }
    }

    private var tasks: [TaskItem] {
        (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.list_id == activeListId }
    }

    var body: some View {
        VStack(spacing: 0) {
            LPWorkspaceHeader(
                title: activeList?.name ?? "看板",
                subtitle: "\(tasks.filter { $0.status == "todo" }.count) 项进行中"
            ) {
                LPSegmented(
                    selection: Binding(
                        get: { store.activeModule },
                        set: { m in
                            store.activeModule = m
                            if let l = activeList {
                                Task { await store.updateList(l.id, patch: ["view_mode": m.rawValue]) }
                            }
                        }
                    ),
                    options: [
                        LPSegmentedOption(.list, "列表", systemImage: "list.bullet"),
                        LPSegmentedOption(.kanban, "看板", systemImage: "rectangle.split.3x1"),
                    ],
                    fill: false
                )
            } trailing: {
                if !isScopedList && !taskLists.isEmpty {
                    Menu {
                        Button {
                            selectedBoardListId = "__unassigned__"
                        } label: {
                            if activeListId == nil {
                                Label("全部任务（未归属清单）", systemImage: "checkmark")
                            } else {
                                Text("全部任务（未归属清单）")
                            }
                        }
                        Divider()
                        ForEach(taskLists) { l in
                            Button {
                                selectedBoardListId = l.id
                            } label: {
                                if l.id == activeListId {
                                    Label(l.name, systemImage: "checkmark")
                                } else {
                                    Text(l.name)
                                }
                            }
                        }
                    } label: {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(activeList.map { LPListTheme.listColor($0) } ?? ambient.accent)
                                .frame(width: 7, height: 7)
                            Text(activeList?.name ?? "全部任务")
                                .font(LPTheme.Typography.captionEmphasis)
                            Image(systemName: "chevron.down")
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundStyle(.tertiary)
                        }
                        .foregroundStyle(.primary)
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
                }

                LPActionButton(title: "新建分组", symbol: "plus", kind: .primary, size: .compact) {
                    showNewSection = true
                }
            }

            ScrollView(.horizontal) {
                HStack(alignment: .top, spacing: LPTheme.Space.l) {
                    ForEach(sections) { sec in
                        column(id: sec.id, title: sec.name)
                    }
                    if tasks.contains(where: { $0.section_id == nil }) || sections.isEmpty {
                        column(id: nil, title: "未分组")
                    }
                }
                .padding(LPListTheme.pagePadding)
                .frame(maxHeight: .infinity, alignment: .top)
            }
        }
        .lpCanvasBackground()
        .sheet(isPresented: $showNewSection) {
            newSectionSheet
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
    }

    private func column(id: String?, title: String) -> some View {
        let colTasks = tasks.filter { id == nil ? $0.section_id == nil : $0.section_id == id }
        let colKey = id ?? "__none__"

        return VStack(alignment: .leading, spacing: LPTheme.Space.m) {
            HStack(alignment: .center, spacing: LPTheme.Space.s) {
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
                if let secId = id {
                    Menu {
                        Button("删除分组", role: .destructive) {
                            Task {
                                try? await store.api?.sendVoid("/api/v1/sections/\(secId)", method: "DELETE")
                                await store.refresh()
                            }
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
                    addRow(colKey: colKey, sectionId: id)
                }
                .padding(2)
            }
        }
        .padding(LPTheme.Space.m)
        .frame(width: columnWidth)
        .frame(maxHeight: .infinity, alignment: .top)
        .lpSurface(.inset, radius: LPTheme.Radius.card)
        .dropDestination(for: String.self) { items, _ in
            guard let taskId = items.first else { return false }
            let val: Any = id ?? NSNull()
            Task { await store.updateTask(taskId, patch: ["section_id": val], toast: "已移动卡片") }
            return true
        }
    }

    private func card(_ t: TaskItem) -> some View {
        let due = DateHelper.shortDueLabel(t)
        let done = t.status == "done"
        let selected = store.selectedTaskId == t.id

        return LPSoftCard(radius: LPTheme.Radius.control, padding: LPTheme.Space.m, shadow: LPTheme.Shadow.hairline) {
            HStack(alignment: .top, spacing: LPTheme.Space.s + 1) {
                PriorityCheckbox(priority: t.priority, status: t.status, size: 16.5) {
                    Task { await store.updateTask(t.id, patch: ["status": t.status == "done" ? "todo" : "done"]) }
                }
                .padding(.top, 1.5)

                VStack(alignment: .leading, spacing: 5) {
                    Text(t.title)
                        .font(LPTheme.Typography.callout)
                        .strikethrough(done)
                        .foregroundStyle(done ? .secondary : .primary)
                        .fixedSize(horizontal: false, vertical: true)

                    if !due.text.isEmpty || !t.checklist.isEmpty {
                        HStack(spacing: LPTheme.Space.s) {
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
            if !sections.isEmpty {
                Menu("移动到分组") {
                    ForEach(sections) { sec in
                        Button(sec.name) {
                            Task { await store.updateTask(t.id, patch: ["section_id": sec.id]) }
                        }
                        .disabled(sec.id == t.section_id)
                    }
                    Divider()
                    Button("未分组") {
                        Task { await store.updateTask(t.id, patch: ["section_id": NSNull()]) }
                    }
                    .disabled(t.section_id == nil)
                }
            }
            Divider()
            Button("删除任务", role: .destructive) {
                Task { await store.deleteTask(t.id) }
            }
        }
    }

    @ViewBuilder
    private func addRow(colKey: String, sectionId: String?) -> some View {
        if addingColKey == colKey {
            HStack(spacing: LPTheme.Space.s) {
                Image(systemName: "plus")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(ambient.accent)
                TextField("输入任务标题…", text: $newCardTitle)
                    .textFieldStyle(.plain)
                    .font(LPTheme.Typography.callout)
                    .focused($addFieldFocused)
                    .onSubmit { addCard(sectionId: sectionId) }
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

    private var newSectionSheet: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                Text("新建看板分组")
                    .lpTitle2()
                LPTextField(placeholder: "分组名称", text: $newSecName, symbol: "rectangle.split.3x1", onSubmit: createSection)
            }
            .padding(LPTheme.Space.xl)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) {
                    newSecName = ""
                    showNewSection = false
                }
                LPActionButton(title: "添加分组", kind: .primary, size: .compact, action: createSection)
                    .disabled(newSecName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 370)
        .lpCanvasBackground()
    }

    private func cancelAdd() {
        newCardTitle = ""
        addingColKey = nil
    }

    private func addCard(sectionId: String?) {
        let txt = newCardTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !txt.isEmpty else { return }
        newCardTitle = ""
        addingColKey = nil
        Task { await store.quickAddTask(txt, listId: activeListId, sectionId: sectionId) }
    }

    private func createSection() {
        let clean = newSecName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        newSecName = ""
        showNewSection = false
        let listId = activeListId
        Task {
            var body: [String: Any] = ["name": clean]
            if let listId { body["list_id"] = listId }
            try? await store.api?.sendVoid("/api/v1/sections", method: "POST", body: body)
            await store.refresh()
        }
    }
}
