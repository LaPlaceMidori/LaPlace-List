import LaPlaceUI
import SwiftUI

/// Paper colors available for sticky notes, in menu order.
private let stickyPapers: [(id: String, label: String)] = [
    ("yellow", "黄色"), ("green", "绿色"), ("blue", "蓝色"), ("purple", "紫色"), ("pink", "粉色"),
]

/// A single sticky note. Used both in the grid and inside the floating desktop panel.
struct StickyNoteCardView: View {
    @EnvironmentObject var store: AppStore
    let note: StickyNoteItem
    var isFloatingWindow: Bool = false

    @State private var editing: Bool = false
    @State private var editTitle: String = ""
    @State private var editContent: String = ""
    @State private var syncedTitle: String = ""
    @State private var syncedContent: String = ""
    @State private var newItem: String = ""
    @State private var saveTask: Task<Void, Never>?
    @FocusState private var titleFocused: Bool

    private var isEditing: Bool { isFloatingWindow || editing }

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
            if isEditing {
                editor
            } else {
                display
            }
        }
        .padding(isFloatingWindow ? LPTheme.Space.l : LPTheme.Space.l - 2)
        .frame(maxWidth: .infinity, maxHeight: isFloatingWindow ? .infinity : nil, alignment: .topLeading)
        .frame(minHeight: isFloatingWindow ? nil : 176, alignment: .topLeading)
        .background(paper)
        .environment(\.colorScheme, .light)
        .contentShape(Rectangle())
        .onTapGesture(count: 2) {
            guard !isFloatingWindow, !editing else { return }
            editing = true
            titleFocused = true
        }
        .contextMenu { menuItems }
        .onAppear { syncFromNote(note, force: true) }
        .onChange(of: note) { _, n in syncFromNote(n, force: false) }
        .onChange(of: editTitle) { _, _ in scheduleSave() }
        .onChange(of: editContent) { _, _ in scheduleSave() }
        .onDisappear { flushSave() }
    }

    @ViewBuilder
    private var paper: some View {
        if isFloatingWindow {
            LPListTheme.stickyPaperColor(note.paper_color)
                .ignoresSafeArea()
        } else {
            RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                .fill(LPListTheme.stickyPaperColor(note.paper_color))
                .overlay(
                    RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)
                        .strokeBorder(Color.black.opacity(0.06), lineWidth: 0.5)
                )
                .lpShadow(LPTheme.Shadow.card)
        }
    }

    // MARK: - Display

    private var display: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
            Text(note.title.isEmpty ? "无标题" : note.title)
                .font(LPTheme.Typography.headline)
                .foregroundStyle(note.title.isEmpty ? .tertiary : .primary)
                .lineLimit(2)
            if !note.content.isEmpty {
                Text(note.content)
                    .font(LPTheme.Typography.body)
                    .foregroundStyle(.primary.opacity(0.85))
                    .lineLimit(8)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if !note.checklist.isEmpty {
                checklistRows
            }
        }
    }

    // MARK: - Editor

    private var editor: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.s) {
            TextField("标题", text: $editTitle)
                .font(LPTheme.Typography.headline)
                .textFieldStyle(.plain)
                .focused($titleFocused)
                .onSubmit(flushSave)

            TextEditor(text: $editContent)
                .font(LPTheme.Typography.body)
                .scrollContentBackground(.hidden)
                .background(.clear)
                .frame(minHeight: 70, maxHeight: isFloatingWindow ? .infinity : 160)
                .padding(.leading, -5)

            if !note.checklist.isEmpty {
                checklistRows
            }

            HStack(spacing: LPTheme.Space.s) {
                Image(systemName: "plus")
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.tertiary)
                    .frame(width: 14)
                TextField("添加项目", text: $newItem)
                    .textFieldStyle(.plain)
                    .font(LPTheme.Typography.body)
                    .onSubmit(addChecklist)
                if !isFloatingWindow {
                    LPActionButton(title: "完成", kind: .secondary, size: .compact) {
                        flushSave()
                        editing = false
                    }
                }
            }
        }
    }

    // MARK: - Checklist

    private var checklistRows: some View {
        VStack(alignment: .leading, spacing: 5) {
            ForEach(note.checklist) { ck in
                HStack(spacing: LPTheme.Space.s) {
                    Button { toggle(ck) } label: {
                        Image(systemName: ck.done ? "checkmark.circle.fill" : "circle")
                            .font(LPTheme.Typography.body)
                            .foregroundStyle(ck.done ? .secondary : .tertiary)
                            .frame(width: 14)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(ck.done ? "标记为未完成" : "标记为完成")
                    Text(ck.title)
                        .font(LPTheme.Typography.body)
                        .foregroundStyle(ck.done ? .secondary : .primary)
                        .strikethrough(ck.done)
                        .lineLimit(2)
                    Spacer(minLength: 0)
                }
                .contextMenu {
                    Button(role: .destructive) { removeChecklist(ck) } label: { Text("删除项目") }
                }
            }
        }
    }

    // MARK: - Menu

    @ViewBuilder
    private var menuItems: some View {
        if !isFloatingWindow {
            Button("在桌面打开") { FloatingStickyManager.shared.open(note: note, store: store) }
            Button("编辑") { editing = true; titleFocused = true }
            Divider()
        }
        Picker("颜色", selection: Binding(get: { note.paper_color }, set: { setPaper($0) })) {
            ForEach(stickyPapers, id: \.id) { p in
                Text(p.label).tag(p.id)
            }
        }
        Divider()
        Button("删除", role: .destructive) { deleteNote() }
    }

    // MARK: - Sync

    private func syncFromNote(_ n: StickyNoteItem, force: Bool) {
        if force || editTitle == syncedTitle { editTitle = n.title }
        if force || editContent == syncedContent { editContent = n.content }
        syncedTitle = n.title
        syncedContent = n.content
    }

    private var isDirty: Bool { editTitle != note.title || editContent != note.content }

    private func scheduleSave() {
        guard isDirty else { return }
        saveTask?.cancel()
        saveTask = Task {
            try? await Task.sleep(for: .milliseconds(800))
            guard !Task.isCancelled else { return }
            saveText()
        }
    }

    private func flushSave() {
        saveTask?.cancel()
        saveTask = nil
        if isDirty { saveText() }
    }

    private func saveText() {
        let t = editTitle
        let c = editContent
        syncedTitle = t
        syncedContent = c
        Task {
            try? await store.api?.sendVoid("/api/v1/sticky-notes/\(note.id)", method: "PATCH", body: ["title": t, "content": c])
            await store.refresh()
        }
    }

    // MARK: - Mutations

    private func setPaper(_ color: String) {
        Task {
            try? await store.api?.sendVoid("/api/v1/sticky-notes/\(note.id)", method: "PATCH", body: ["paper_color": color])
            await store.refresh()
        }
    }

    private func deleteNote() {
        Task {
            try? await store.api?.sendVoid("/api/v1/sticky-notes/\(note.id)", method: "DELETE")
            await store.refresh()
        }
    }

    private func patchChecklist(_ items: [[String: Any]]) {
        Task {
            try? await store.api?.sendVoid("/api/v1/sticky-notes/\(note.id)", method: "PATCH", body: ["checklist": items])
            await store.refresh()
        }
    }

    private func toggle(_ ck: ChecklistItem) {
        let next = note.checklist.map { ["id": $0.id, "title": $0.title, "done": $0.id == ck.id ? !$0.done : $0.done] as [String: Any] }
        patchChecklist(next)
    }

    private func removeChecklist(_ ck: ChecklistItem) {
        let next = note.checklist.filter { $0.id != ck.id }.map { ["id": $0.id, "title": $0.title, "done": $0.done] as [String: Any] }
        patchChecklist(next)
    }

    private func addChecklist() {
        let txt = newItem.trimmingCharacters(in: .whitespaces)
        guard !txt.isEmpty else { return }
        newItem = ""
        var list = note.checklist.map { ["id": $0.id, "title": $0.title, "done": $0.done] as [String: Any] }
        list.append(["id": "sc_\(Int(Date().timeIntervalSince1970 * 1000))", "title": txt, "done": false])
        patchChecklist(list)
    }
}

struct StickyNotesView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    private var notes: [StickyNoteItem] { store.data?.stickyNotes ?? [] }

    var body: some View {
        VStack(spacing: 0) {
            LPWorkspaceHeader(title: "便签", subtitle: notes.isEmpty ? "" : "\(notes.count) 张") {
                Menu {
                    ForEach(stickyPapers, id: \.id) { p in
                        Button("新建\(p.label)便签") { createSticky(p.id) }
                    }
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "plus")
                            .font(.system(size: 11.5, weight: .semibold))
                        Text("新建便签")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .foregroundStyle(.white)
                    .padding(.horizontal, LPTheme.Space.m)
                    .frame(height: 28)
                    .background(
                        RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                            .fill(ambient.accent)
                    )
                }
                .menuIndicator(.hidden)
                .buttonStyle(.plain)
                .fixedSize()
            }

            if notes.isEmpty {
                LPEmptyState(
                    systemImage: "note",
                    title: "暂无便签",
                    message: "",
                    actionTitle: "新建便签"
                ) {
                    createSticky("yellow")
                }
            } else {
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 230, maximum: 320), spacing: LPTheme.Space.l)], alignment: .leading, spacing: LPTheme.Space.l) {
                        ForEach(notes) { note in
                            StickyNoteCardView(note: note)
                        }
                    }
                    .padding(LPListTheme.pagePadding)
                }
                .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
            }
        }
        .lpCanvasBackground()
    }

    private func createSticky(_ paper: String) {
        Task {
            try? await store.api?.sendVoid("/api/v1/sticky-notes", method: "POST", body: ["title": "新便签", "content": "", "paper_color": paper])
            await store.refresh()
        }
    }
}
