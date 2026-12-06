import LaPlaceUI
import SwiftUI

struct MatrixView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var selectedViewId: String = "mtx_default"
    @State private var showNewMatrix = false
    @State private var newName: String = ""

    private var views: [MatrixViewItem] { store.data?.matrixViews ?? [] }
    private var current: MatrixViewItem? { views.first(where: { $0.id == selectedViewId }) ?? views.first }

    private var todoTasks: [TaskItem] {
        let raw = (store.data?.tasks ?? []).filter { $0.kind == "task" && $0.status == "todo" }
        if let listIds = current?.quadrants?.listIds, !listIds.isEmpty {
            return raw.filter { t in
                guard let lid = t.list_id else { return false }
                return listIds.contains(lid)
            }
        }
        return raw
    }

    var body: some View {
        let today = DateHelper.todayKey()
        let items = todoTasks
        let q1 = items.filter { $0.effectiveQuadrant(todayKey: today) == .q1 }
        let q2 = items.filter { $0.effectiveQuadrant(todayKey: today) == .q2 }
        let q3 = items.filter { $0.effectiveQuadrant(todayKey: today) == .q3 }
        let q4 = items.filter { $0.effectiveQuadrant(todayKey: today) == .q4 }
        let quads = current?.quadrants

        VStack(spacing: 0) {
            LPWorkspaceHeader(title: "四象限", subtitle: "\(items.count) 项待办") {
                if views.count > 1 {
                    LPSegmented(
                        selection: Binding(
                            get: { current?.id ?? selectedViewId },
                            set: { selectedViewId = $0 }
                        ),
                        options: views.prefix(4).map { LPSegmentedOption($0.id, $0.name) },
                        fill: false
                    )
                }
            } trailing: {
                if let cur = current, cur.is_default == 0 {
                    LPIconButton(symbol: "trash", help: "删除当前四象限视图") {
                        let id = cur.id
                        selectedViewId = "mtx_default"
                        Task {
                            try? await store.api?.sendVoid("/api/v1/matrix-views/\(id)", method: "DELETE")
                            await store.refresh()
                        }
                    }
                }
                LPActionButton(title: "新建视图", symbol: "plus", kind: .primary, size: .compact) {
                    showNewMatrix = true
                }
            }

            Grid(horizontalSpacing: LPTheme.Space.l, verticalSpacing: LPTheme.Space.l) {
                GridRow {
                    quadrant(title: quads?.q1 ?? "重要且紧急", quadrant: .q1, setToday: true, items: q1)
                    quadrant(title: quads?.q2 ?? "重要不紧急", quadrant: .q2, setToday: false, items: q2)
                }
                GridRow {
                    quadrant(title: quads?.q3 ?? "紧急不重要", quadrant: .q3, setToday: false, items: q3)
                    quadrant(title: quads?.q4 ?? "不重要不紧急", quadrant: .q4, setToday: false, items: q4)
                }
            }
            .padding(LPListTheme.pagePadding)
        }
        .lpCanvasBackground()
        .sheet(isPresented: $showNewMatrix) {
            newMatrixSheet
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
    }

    private func quadrant(title: String, quadrant quad: TaskQuadrant, setToday: Bool, items: [TaskItem]) -> some View {
        let color = quad.color
        return LPSoftCard(padding: 0) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: LPTheme.Space.s) {
                    Circle().fill(color).frame(width: 8, height: 8)
                    Text(title)
                        .font(LPTheme.Typography.calloutEmphasis)
                        .lineLimit(1)
                    Spacer()
                    Text("\(items.count)")
                        .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(Color.primary.opacity(0.06)))

                    LPIconButton(symbol: "plus", help: "在此象限新建任务") {
                        let due = setToday ? DateHelper.todayKey() : nil
                        Task {
                            await store.createAndSelectTask(
                                title: "新任务",
                                listId: nil,
                                dueDate: due,
                                priority: quad.priority,
                                quadrant: quad.rawValue
                            )
                        }
                    }
                }
                .padding(.horizontal, LPTheme.Space.l)
                .frame(height: 44)
                .overlay(alignment: .bottom) {
                    Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
                }

                if items.isEmpty {
                    Text("无任务")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.tertiary)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    ScrollView {
                        LazyVStack(spacing: 2) {
                            ForEach(items) { t in row(t) }
                        }
                        .padding(LPTheme.Space.s)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .dropDestination(for: String.self) { dropped, _ in
            guard let id = dropped.first else { return false }
            var patch: [String: Any] = ["quadrant": quad.rawValue, "priority": quad.priority]
            if setToday {
                let td = DateHelper.todayKey()
                patch["due_date"] = td
                patch["start_date"] = td
            }
            Task { await store.updateTask(id, patch: patch) }
            return true
        }
    }

    private func row(_ t: TaskItem) -> some View {
        let due = DateHelper.shortDueLabel(t)
        let selected = store.selectedTaskId == t.id
        return HStack(spacing: LPTheme.Space.s + 1) {
            PriorityCheckbox(priority: t.priority, status: t.status, size: 16) {
                Task { await store.updateTask(t.id, patch: ["status": "done"]) }
            }
            Text(t.title)
                .font(LPTheme.Typography.callout)
                .lineLimit(1)
            Spacer(minLength: LPTheme.Space.s)
            if !due.text.isEmpty {
                Text(due.text)
                    .font(LPTheme.Typography.numeric(11.5, weight: .regular))
                    .foregroundStyle(due.isOverdue ? LPTheme.danger : .secondary)
            }
        }
        .padding(.horizontal, LPTheme.Space.s)
        .frame(height: 34)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                .fill(selected ? ambient.accentSelectionFill : Color.clear)
        )
        .contentShape(Rectangle())
        .onTapGesture {
            store.selectedEventId = nil
            store.selectedTaskId = t.id
            store.showInspector = true
        }
        .draggable(t.id)
        .contextMenu { TaskContextMenu(task: t) }
    }

    private var newMatrixSheet: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                Text("新建四象限视图")
                    .lpTitle2()
                LPTextField(placeholder: "视图名称", text: $newName, symbol: "square.grid.2x2", onSubmit: createMatrix)
            }
            .padding(LPTheme.Space.xl)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) {
                    newName = ""
                    showNewMatrix = false
                }
                LPActionButton(title: "创建视图", kind: .primary, size: .compact, action: createMatrix)
                    .disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 370)
        .lpCanvasBackground()
    }

    private func createMatrix() {
        let clean = newName.trimmingCharacters(in: .whitespaces)
        guard !clean.isEmpty else { return }
        newName = ""
        showNewMatrix = false
        Task {
            try? await store.api?.sendVoid("/api/v1/matrix-views", method: "POST", body: ["name": clean])
            await store.refresh()
        }
    }
}
