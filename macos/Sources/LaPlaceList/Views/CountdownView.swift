import LaPlaceUI
import SwiftUI

struct CountdownView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var unitMap: [String: String] = [:]
    @State private var showAdd: Bool = false
    @State private var editingCountdown: CountdownItem?

    private var countdowns: [CountdownItem] { store.data?.countdowns ?? [] }

    var body: some View {
        VStack(spacing: 0) {
            LPWorkspaceHeader(title: "倒数日", subtitle: countdowns.isEmpty ? "" : "\(countdowns.count) 项") {
                LPActionButton(title: "新建倒数日", symbol: "plus", kind: .primary, size: .compact) {
                    showAdd = true
                }
            }

            if countdowns.isEmpty {
                LPEmptyState(
                    systemImage: "calendar.badge.clock",
                    title: "暂无倒数日",
                    message: "",
                    actionTitle: "新建倒数日"
                ) {
                    showAdd = true
                }
            } else {
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 224, maximum: 300), spacing: LPTheme.Space.l)], spacing: LPTheme.Space.l) {
                        ForEach(countdowns) { cd in
                            card(cd)
                        }
                    }
                    .padding(LPListTheme.pagePadding)
                }
                .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
            }
        }
        .lpCanvasBackground()
        .sheet(isPresented: $showAdd) {
            CountdownEditorSheet(editing: nil)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
        .sheet(item: $editingCountdown) { cd in
            CountdownEditorSheet(editing: cd)
                .environmentObject(store)
                .preferredColorScheme(store.preferredColorScheme)
                .lpAppearance(eInk: false, oled: store.oledTrueDark, accent: store.accentColor)
                .tint(store.accentColor)
        }
    }

    // MARK: - Card

    private func card(_ cd: CountdownItem) -> some View {
        let days = DateHelper.countdownDays(target: cd.target_date, mode: cd.mode, includeStart: cd.include_start_day == 1)
        let unit = unitMap[cd.id] ?? "day"
        let numText = unit == "day" ? "\(days)" : unit == "week" ? String(format: "%.1f", Double(days) / 7.0) : String(format: "%.1f", Double(days) / 30.0)
        let unitText = unit == "day" ? "天" : unit == "week" ? "周" : "个月"
        let isUp = cd.mode == "countup"
        let tint = LPListTheme.countdownColor(cd.cover_gradient)

        return LPSoftCard(radius: LPTheme.Radius.card, padding: LPTheme.Space.l, tint: tint) {
            VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                Text(cd.title)
                    .font(LPTheme.Typography.headline)
                    .lineLimit(1)

                HStack(alignment: .firstTextBaseline, spacing: LPTheme.Space.xs) {
                    if isUp {
                        Text("已经")
                            .font(LPTheme.Typography.callout)
                            .foregroundStyle(.secondary)
                    }
                    Text(numText)
                        .lpNumeric(42, weight: .bold)
                        .foregroundStyle(ambient.tint(tint))
                    Text(isUp ? unitText : "\(unitText)后")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                }

                Text(formatTarget(cd.target_date))
                    .font(LPTheme.Typography.caption)
                    .foregroundStyle(.secondary)

                if !cd.note.isEmpty {
                    Text(cd.note)
                        .font(LPTheme.Typography.micro)
                        .foregroundStyle(.tertiary)
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 118, alignment: .topLeading)
        }
        .contentShape(RoundedRectangle(cornerRadius: LPTheme.Radius.card, style: .continuous))
        .lpHoverLift(scale: 1.02)
        .onTapGesture {
            if let anim = ambient.animation(LPTheme.Motion.snappy) {
                withAnimation(anim) {
                    unitMap[cd.id] = unit == "day" ? "week" : unit == "week" ? "month" : "day"
                }
            } else {
                unitMap[cd.id] = unit == "day" ? "week" : unit == "week" ? "month" : "day"
            }
        }
        .help("点按切换天 / 周 / 月")
        .contextMenu {
            Button {
                editingCountdown = cd
            } label: {
                Label("编辑…", systemImage: "pencil")
            }
            Divider()
            Picker("显示单位", selection: Binding(
                get: { unitMap[cd.id] ?? "day" },
                set: { unitMap[cd.id] = $0 }
            )) {
                Text("天").tag("day")
                Text("周").tag("week")
                Text("月").tag("month")
            }
            Divider()
            Button(role: .destructive) {
                Task {
                    try? await store.api?.sendVoid("/api/v1/countdowns/\(cd.id)", method: "DELETE")
                    await store.refresh()
                }
            } label: {
                Label("删除", systemImage: "trash")
            }
        }
    }

    private func formatTarget(_ key: String) -> String {
        guard let d = DateHelper.parseYmd(key) else { return key }
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = Calendar.current.component(.year, from: d) == Calendar.current.component(.year, from: Date())
            ? "M月d日 EEEE" : "yyyy年M月d日 EEEE"
        return f.string(from: d)
    }
}

// MARK: - Countdown Editor Sheet

private struct CountdownEditorSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let editing: CountdownItem?

    @State private var title: String = ""
    @State private var targetDate: Date = Date()
    @State private var mode: String = "countdown"
    @State private var includeFirst: Bool = false
    @State private var gradient: String = "emerald"
    @State private var note: String = ""
    @State private var showDatePopover: Bool = false

    private let colors: [(id: String, label: String)] = [
        ("emerald", "翡翠"), ("amber", "暖橙"), ("blue", "深蓝"), ("pink", "樱粉"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                Text(editing == nil ? "新建倒数日" : "编辑倒数日")
                    .lpTitle2()

                LPTextField(placeholder: "事件标题", text: $title, symbol: "hourglass")

                HStack {
                    Text("目标日期")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        showDatePopover.toggle()
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "calendar")
                                .font(.system(size: 12))
                                .foregroundStyle(ambient.accent)
                            Text(DateHelper.offsetKey(0, from: targetDate))
                                .font(LPTheme.Typography.numeric(12.5, weight: .medium))
                        }
                        .padding(.horizontal, LPTheme.Space.m)
                        .frame(height: 30)
                        .background(
                            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                .fill(ambient.surface(.inset))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                        )
                    }
                    .buttonStyle(.plain)
                    .popover(isPresented: $showDatePopover, arrowEdge: .bottom) {
                        DatePicker("", selection: $targetDate, displayedComponents: .date)
                            .datePickerStyle(.graphical)
                            .labelsHidden()
                            .padding(10)
                            .frame(width: 250)
                    }
                }

                HStack {
                    Text("计时模式")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    LPSegmented(
                        selection: $mode,
                        options: [
                            LPSegmentedOption("countdown", "倒数"),
                            LPSegmentedOption("countup", "正数"),
                        ],
                        fill: false
                    )
                }

                HStack {
                    Text("主题配色")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 8) {
                        ForEach(colors, id: \.id) { c in
                            let selected = gradient == c.id
                            Button { gradient = c.id } label: {
                                ZStack {
                                    Circle()
                                        .fill(LPListTheme.countdownColor(c.id))
                                        .frame(width: 20, height: 20)
                                    if selected {
                                        Circle()
                                            .strokeBorder(LPListTheme.countdownColor(c.id), lineWidth: 1.75)
                                            .frame(width: 26, height: 26)
                                    }
                                }
                                .frame(width: 28, height: 28)
                            }
                            .buttonStyle(.plain)
                            .help(c.label)
                        }
                    }
                }

                HStack {
                    Text("包含起始日")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Toggle("", isOn: $includeFirst)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.small)
                }

                LPTextField(placeholder: "备注（可选）", text: $note, height: 32)
            }
            .padding(LPTheme.Space.xl)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                LPActionButton(title: editing == nil ? "创建倒数日" : "保存", kind: .primary, size: .compact, action: save)
                    .keyboardShortcut(.defaultAction)
                    .disabled(title.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            .padding(LPTheme.Space.l)
        }
        .frame(width: 410)
        .lpCanvasBackground()
        .onAppear {
            if let cd = editing {
                title = cd.title
                targetDate = DateHelper.parseYmd(String(cd.target_date.prefix(10))) ?? Date()
                mode = cd.mode
                includeFirst = cd.include_start_day == 1
                gradient = cd.cover_gradient
                note = cd.note
            }
        }
    }

    private func save() {
        let clean = title.trimmingCharacters(in: .whitespaces)
        guard !clean.isEmpty else { return }
        let ds = DateHelper.offsetKey(0, from: targetDate)
        let payload: [String: Any] = [
            "title": clean,
            "target_date": ds,
            "mode": mode,
            "include_start_day": includeFirst,
            "cover_gradient": gradient,
            "note": note,
        ]
        let editId = editing?.id
        dismiss()
        Task {
            if let editId {
                try? await store.api?.sendVoid("/api/v1/countdowns/\(editId)", method: "PATCH", body: payload)
                await store.refresh()
                store.showToast("已更新倒数日", kind: .success)
            } else {
                try? await store.api?.sendVoid("/api/v1/countdowns", method: "POST", body: payload)
                await store.refresh()
                store.showToast("已创建倒数日", kind: .success)
            }
        }
    }
}
