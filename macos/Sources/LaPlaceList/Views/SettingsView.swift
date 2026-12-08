import AppKit
import LaPlaceUI
import SwiftUI
import UserNotifications

enum ListSettingsPane: String, CaseIterable, Identifiable, Hashable, Sendable {
    case general
    case notifications
    case server
    case ai

    var id: String { rawValue }

    var descriptor: LPSettingsPaneDescriptor<ListSettingsPane> {
        switch self {
        case .general:
            return LPSettingsPaneDescriptor(
                id: .general,
                title: "通用",
                systemImage: "paintpalette"
            )
        case .notifications:
            return LPSettingsPaneDescriptor(
                id: .notifications,
                title: "通知提醒",
                systemImage: "bell.badge"
            )
        case .server:
            return LPSettingsPaneDescriptor(
                id: .server,
                title: "服务器",
                systemImage: "server.rack"
            )
        case .ai:
            return LPSettingsPaneDescriptor(
                id: .ai,
                title: "AI 模型",
                systemImage: "sparkles"
            )
        }
    }
}

/// Inline Master-Detail Settings powered by `LPSettingsShell` (matching LaPlace Reader 1:1).
struct SettingsView: View {
    @EnvironmentObject var store: AppStore
    @State private var selectedPane: ListSettingsPane = .general

    private var panes: [LPSettingsPaneDescriptor<ListSettingsPane>] {
        ListSettingsPane.allCases.map(\.descriptor)
    }

    var body: some View {
        LPSettingsShell(
            selection: $selectedPane,
            panes: panes,
            railTitle: "设置",
            railWidth: 188
        ) { pane in
            ScrollView {
                Group {
                    switch pane {
                    case .general:
                        GeneralSettingsPane(selectedPane: $selectedPane)
                    case .notifications:
                        NotificationSettingsPane()
                    case .server:
                        ServerSettingsPane()
                    case .ai:
                        AISettingsPane()
                    }
                }
                .padding(.horizontal, LPTheme.Space.xl)
                .padding(.vertical, LPTheme.Space.xl)
                .frame(maxWidth: LPTheme.Width.form, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
        }
    }
}

// MARK: - 通用设置

private struct GeneralSettingsPane: View {
    @EnvironmentObject var store: AppStore
    @Binding var selectedPane: ListSettingsPane
    @LPAmbient private var ambient

    private var currentTheme: String {
        store.data?.preferences.theme ?? "system"
    }

    private func themeCard(_ title: String, value: String, previewStyle: LPSettingsMiniWindowPreview.Style) -> some View {
        LPSettingsChoiceCard(
            title: title,
            isSelected: currentTheme == value
        ) {
            Task { await store.updatePreferences(["theme": value]) }
        } preview: {
            LPSettingsMiniWindowPreview(style: previewStyle, accent: ambient.accent)
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.xl) {
            LPSettingsCard("外观与主题") {
                HStack(spacing: LPTheme.Space.m) {
                    themeCard("跟随系统", value: "system", previewStyle: .system)
                    themeCard("浅色", value: "light", previewStyle: .light)
                    themeCard("深色", value: "dark", previewStyle: store.oledTrueDark ? .oled : .dark)
                }
                .padding(LPTheme.Space.l)

                LPSettingsRow("OLED 纯黑深色", systemImage: "moon.stars", tint: .accentColor) {
                    Toggle("", isOn: $store.oledTrueDark)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.small)
                }

                LPSettingsAccentPicker(
                    selectedHex: Binding(
                        get: { store.accentHex },
                        set: { newHex in
                            let clean = LaPlacePalette.resolveHex(newHex, defaultHex: LPTheme.listDefaultHex)
                            let stored = LaPlacePalette.accentPresets.first(where: { $0.cleanHex == clean })?.key ?? "#\(clean)"
                            Task { await store.updatePreferences(["accent": stored]) }
                        }
                    ),
                    defaultHex: LPTheme.listDefaultHex,
                    title: "强调色",
                    allowsCustomColor: true
                )
                .padding(.horizontal, LPTheme.Space.l)
                .padding(.vertical, LPTheme.Space.m)
            }

            LPSettingsCard("日历与日程") {
                LPSettingsRow("每周起始日", systemImage: "calendar", tint: LPTheme.info) {
                    LPSegmented(
                        selection: Binding(
                            get: { store.data?.preferences.weekStart ?? 1 },
                            set: { v in Task { await store.updatePreferences(["weekStart": v]) } }
                        ),
                        options: [
                            LPSegmentedOption(1, "周一"),
                            LPSegmentedOption(0, "周日"),
                        ],
                        fill: false
                    )
                }

                LPSettingsRow("显示中国农历", systemImage: "moon.circle", tint: LPTheme.warning) {
                    Toggle("", isOn: Binding(
                        get: { store.data?.preferences.showLunar ?? true },
                        set: { v in Task { await store.updatePreferences(["showLunar": v]) } }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                    .controlSize(.small)
                }

                LPSettingsRow(
                    "默认日程提醒",
                    subtitle: store.data?.preferences.defaultSummaryLabel ?? "提前 10 分钟 + 准点",
                    systemImage: "bell.badge",
                    tint: .accentColor
                ) {
                    LPActionButton(title: "修改规则", kind: .secondary, size: .compact) {
                        selectedPane = .notifications
                    }
                }
            }
        }
    }
}

// MARK: - 通知提醒设置

private struct NotificationSettingsPane: View {
    @EnvironmentObject var store: AppStore
    @ObservedObject private var notifier = ScheduleNotificationManager.shared
    @LPAmbient private var ambient

    private let leadPresets: [Int] = [5, 10, 15, 30, 60]

    private var prefs: AppPreferences {
        store.data?.preferences ?? AppPreferences()
    }

    private var authStatusKind: LPStatusKind {
        if notifier.isSoundBlockedBySystem {
            return .warning
        }
        switch notifier.authStatus {
        case .authorized: return .success
        case .provisional, .notDetermined: return .warning
        case .denied: return .error
        @unknown default: return .neutral
        }
    }

    private var authStatusBadgeText: String {
        notifier.isSoundBlockedBySystem ? "已静音" : notifier.authStatusText
    }

    private var authStatusSubtitle: String {
        if notifier.isSoundBlockedBySystem {
            return "系统通知声音已关闭"
        }
        if notifier.isAppBundleAvailable && notifier.authStatus == .authorized && notifier.alertSetting == .disabled {
            return "系统通知横幅已关闭"
        }
        return "近期已排队 \(notifier.scheduledCount) 条提醒"
    }

    private static let previewFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "MM-dd HH:mm"
        f.locale = Locale(identifier: "en_US_POSIX")
        return f
    }()

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.xl) {
            LPSettingsCard("系统通知状态") {
                LPSettingsRow(
                    "通知权限",
                    subtitle: authStatusSubtitle,
                    systemImage: notifier.isSoundBlockedBySystem ? "bell.slash.fill" : "bell.badge.fill",
                    tint: authStatusKind.color
                ) {
                    LPStatusBadge(authStatusBadgeText, status: authStatusKind)
                }

                HStack(spacing: LPTheme.Space.s) {
                    if notifier.authStatus == .notDetermined {
                        LPActionButton(title: "授予权限", symbol: "checkmark.shield", kind: .secondary, size: .compact) {
                            Task { _ = await notifier.requestPermissionIfNeeded(explicitUserAction: true) }
                        }
                    } else {
                        LPActionButton(title: "系统设置", symbol: "gear", kind: .secondary, size: .compact) {
                            notifier.openSystemNotificationSettings()
                        }
                    }

                    LPActionButton(title: "测试通知", symbol: "bell.and.waves.left.and.right", kind: .primary, size: .compact) {
                        Task { await notifier.sendTestNotification() }
                    }
                    Spacer()
                }
                .padding(.horizontal, LPTheme.Space.l)
                .padding(.vertical, LPTheme.Space.m)
            }

            LPSettingsCard("提醒规则") {
                LPSettingsRow("开启日程提醒", systemImage: "alarm", tint: .accentColor) {
                    Toggle("", isOn: Binding(
                        get: { prefs.effectiveNotifyEnabled },
                        set: { v in Task { await store.updatePreferences(["scheduleNotifyEnabled": v]) } }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                    .controlSize(.small)
                }

                if prefs.effectiveNotifyEnabled {
                    VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                        HStack {
                            Text("提醒方式")
                                .font(LPTheme.Typography.callout)
                            Spacer()
                            Text(prefs.defaultSummaryLabel)
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(ambient.accent)
                        }

                        LPSegmented(
                            selection: Binding(
                                get: { prefs.effectiveNotifyMode.rawValue },
                                set: { v in Task { await store.updatePreferences(["scheduleNotifyMode": v]) } }
                            ),
                            options: [
                                LPSegmentedOption("both", "提前 + 准点"),
                                LPSegmentedOption("lead_only", "仅提前"),
                                LPSegmentedOption("ontime_only", "仅准点"),
                                LPSegmentedOption("none", "不提醒"),
                            ]
                        )
                    }
                    .padding(.horizontal, LPTheme.Space.l)
                    .padding(.vertical, LPTheme.Space.m)

                    if prefs.effectiveNotifyMode == .both || prefs.effectiveNotifyMode == .leadOnly {
                        VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                            HStack(spacing: LPTheme.Space.s) {
                                Text("提前时长")
                                    .font(LPTheme.Typography.callout)
                                Spacer()
                                HStack(spacing: 6) {
                                    ForEach(leadPresets, id: \.self) { mins in
                                        LPSettingsChip(
                                            "\(mins)分",
                                            isSelected: prefs.effectiveLeadMinutes == mins
                                        ) {
                                            Task { await store.updatePreferences(["scheduleLeadMinutes": mins]) }
                                        }
                                    }
                                }
                            }

                            HStack(spacing: LPTheme.Space.s) {
                                Text("自定义")
                                    .font(LPTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                Spacer()
                                LPStepper(
                                    value: Binding(
                                        get: { prefs.effectiveLeadMinutes },
                                        set: { next in
                                            Task { await store.updatePreferences(["scheduleLeadMinutes": next]) }
                                        }
                                    ),
                                    in: 1...1440,
                                    step: 1,
                                    unit: "分"
                                )
                            }
                        }
                        .padding(.horizontal, LPTheme.Space.l)
                        .padding(.vertical, LPTheme.Space.m)
                    }

                    LPSettingsRow("提示音", systemImage: "speaker.wave.2", tint: LPTheme.info) {
                        Toggle("", isOn: Binding(
                            get: { prefs.effectiveNotifySound },
                            set: { v in Task { await store.updatePreferences(["scheduleNotifySound": v]) } }
                        ))
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.small)
                    }

                    LPSettingsRow("定时待办同步提醒", systemImage: "checklist", tint: LPTheme.warning) {
                        Toggle("", isOn: Binding(
                            get: { prefs.effectiveTaskNotifyEnabled },
                            set: { v in Task { await store.updatePreferences(["taskNotifyEnabled": v]) } }
                        ))
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.small)
                    }
                }
            }

            if prefs.effectiveNotifyEnabled && !notifier.upcomingPreview.isEmpty {
                LPSettingsCard("即将触发的提醒") {
                    ForEach(Array(notifier.upcomingPreview.prefix(6))) { item in
                        HStack(spacing: LPTheme.Space.m) {
                            LPIconTile(
                                item.offsetMinutes == 0 ? "bell.badge.fill" : "clock.badge",
                                tint: item.offsetMinutes == 0 ? ambient.accent : LPTheme.warning,
                                size: 28
                            )

                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.eventTitle)
                                    .font(LPTheme.Typography.calloutEmphasis)
                                    .lineLimit(1)
                                Text(item.offsetMinutes == 0 ? "准点提醒 · \(item.subtitle)" : "提前 \(item.offsetMinutes) 分钟 · \(item.subtitle)")
                                    .font(LPTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }

                            Spacer()

                            Text(Self.previewFormatter.string(from: item.fireDate))
                                .font(LPTheme.Typography.numeric(12, weight: .semibold))
                                .foregroundStyle(.primary)
                                .padding(.horizontal, LPTheme.Space.s)
                                .padding(.vertical, 4)
                                .background(
                                    RoundedRectangle(cornerRadius: LPTheme.Radius.xs, style: .continuous)
                                        .fill(ambient.surface(.inset))
                                )
                        }
                        .padding(.horizontal, LPTheme.Space.l)
                        .padding(.vertical, LPTheme.Space.s + 2)
                    }
                }
            }
        }
        .onAppear {
            Task { await notifier.refreshAuthorizationStatus() }
        }
    }
}

// MARK: - 服务器与数据同步

private struct ServerSettingsPane: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: LPTheme.Space.xl) {
            LPSettingsCard("当前服务器") {
                LPSettingsRow(
                    store.activeProfile?.label ?? "未命名节点",
                    subtitle: store.activeProfile?.serverUrl ?? "—",
                    systemImage: "server.rack",
                    tint: store.syncState == "online" ? LPTheme.success : LPTheme.warning
                ) {
                    LPStatusBadge(
                        store.syncState == "online" ? "已在线" : "重连中",
                        status: store.syncState == "online" ? .success : .warning
                    )
                }

                if let srv = store.data?.server {
                    LPSettingsRow("服务版本", systemImage: "cpu", tint: LPTheme.info) {
                        Text("v\(srv.version)")
                            .font(LPTheme.Typography.numeric(12, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }

                HStack(spacing: LPTheme.Space.s) {
                    LPActionButton(title: "立即同步", symbol: "arrow.clockwise", kind: .secondary, size: .compact) {
                        Task {
                            await store.refresh()
                            store.showToast("数据已同步", kind: .success)
                        }
                    }
                    Spacer()
                    LPActionButton(title: "断开连接", kind: .destructive, size: .compact) {
                        store.disconnect()
                    }
                }
                .padding(.horizontal, LPTheme.Space.l)
                .padding(.vertical, LPTheme.Space.m)
            }

            LPSettingsCard("数据备份与迁移") {
                let taskCnt = store.data?.tasks.count ?? 0
                let calEvCnt = store.data?.calendarEvents?.count ?? 0
                LPSettingsRow(
                    "工作区快照",
                    subtitle: "\(taskCnt) 项任务 · \(calEvCnt) 条日程",
                    systemImage: "externaldrive",
                    tint: .accentColor
                ) {
                    HStack(spacing: LPTheme.Space.s) {
                        LPActionButton(
                            title: store.isBackupBusy ? "处理中…" : "导出备份",
                            symbol: "square.and.arrow.up",
                            kind: .primary,
                            size: .compact
                        ) {
                            store.exportBackupToFile()
                        }
                        .disabled(store.isBackupBusy)

                        LPActionButton(
                            title: "导入恢复",
                            symbol: "square.and.arrow.down",
                            kind: .secondary,
                            size: .compact
                        ) {
                            store.selectBackupFileToImport()
                        }
                        .disabled(store.isBackupBusy)
                    }
                }
            }

            LPSettingsCard("日历协议接入") {
                LPSettingsRow(
                    "CalDAV 双向同步",
                    subtitle: store.api?.caldavUrl() ?? "—",
                    systemImage: "calendar.badge.clock",
                    tint: LPTheme.info
                ) {
                    LPActionButton(title: "复制地址", kind: .secondary, size: .compact) {
                        guard let url = store.api?.caldavUrl() else { return }
                        copyText(url, toast: "已复制 CalDAV 地址")
                    }
                }

                LPSettingsRow("单向订阅 (.ics)", systemImage: "link", tint: LPTheme.warning) {
                    LPActionButton(title: "复制链接", kind: .secondary, size: .compact) {
                        guard let url = store.api?.icsFeedUrl() else { return }
                        copyText(url, toast: "已复制 .ics 订阅链接")
                    }
                }
            }

            if store.profiles.count > 1 {
                LPSettingsCard("已保存节点") {
                    ForEach(store.profiles) { p in
                        LPSettingsRow(p.label, subtitle: p.serverUrl, systemImage: "server.rack") {
                            if p.id == store.activeProfile?.id {
                                LPStatusBadge("当前使用", status: .info)
                            } else {
                                LPActionButton(title: "切换", kind: .secondary, size: .compact) {
                                    Task { await store.autoConnect(profile: p) }
                                }
                            }
                        }
                        .contextMenu {
                            Button("移除", role: .destructive) { store.deleteProfile(p.id) }
                        }
                    }
                }
            }
        }
    }

    private func copyText(_ s: String, toast: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(s, forType: .string)
        store.showToast(toast, kind: .success)
    }
}

// MARK: - AI 本机配置

private struct AISettingsPane: View {
    var body: some View {
        AiModelConfigCard()
    }
}

// MARK: - 备份文件导入预览与模式选择弹窗

struct BackupImportConfirmSheet: View {
    @EnvironmentObject var store: AppStore
    @Environment(\.dismiss) private var dismiss
    @LPAmbient private var ambient
    let draft: BackupImportDraft

    @State private var importMode: String = "merge" // "merge" | "replace"

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: LPTheme.Space.m) {
                LPIconTile("square.and.arrow.down.fill", tint: ambient.accent, size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text("导入工作区备份")
                        .lpHeadline()
                    Text("目标：\(store.activeProfile?.label ?? "当前节点")（\(store.activeProfile?.serverUrl ?? "")）")
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Spacer()
                LPIconButton(symbol: "xmark", help: "关闭") {
                    store.pendingBackupImport = nil
                    dismiss()
                }
            }
            .padding(.horizontal, LPTheme.Space.xl)
            .padding(.vertical, LPTheme.Space.l)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            ScrollView {
                VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                    LPSoftCard(padding: LPTheme.Space.l) {
                        VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                            HStack {
                                Label(draft.fileName, systemImage: "doc.text.fill")
                                    .font(LPTheme.Typography.calloutEmphasis)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                                Spacer()
                                LPStatusBadge("v\(draft.version)", status: .neutral)
                            }

                            Text("导出时间：\(draft.exportedAt)")
                                .font(LPTheme.Typography.caption)
                                .foregroundStyle(.secondary)

                            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: LPTheme.Space.s) {
                                statCell(title: "待办任务", value: "\(draft.tasksCount)")
                                statCell(title: "清单", value: "\(draft.listsCount)")
                                statCell(title: "日历 / 日程", value: "\(draft.calendarsCount) / \(draft.calendarEventsCount)")
                                statCell(title: "节假日订阅", value: "\(draft.subscriptionsCount)")
                                statCell(title: "标签", value: "\(draft.tagsCount)")
                                statCell(title: "倒数日 / 便签", value: "\(draft.countdownsCount) / \(draft.stickyNotesCount)")
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: LPTheme.Space.s + 2) {
                        Text("导入方式")
                            .font(LPTheme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)

                        modeOptionCard(
                            value: "merge",
                            title: "智能合并（推荐）",
                            desc: "保留现有数据并合并条目"
                        )

                        modeOptionCard(
                            value: "replace",
                            title: "完全覆盖",
                            desc: "清空现有数据后完整恢复",
                            isDestructive: true
                        )
                    }
                }
                .padding(LPTheme.Space.xl)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

            HStack(spacing: LPTheme.Space.s) {
                if draft.hasPreferences {
                    Label("含外观与通知偏好", systemImage: "checkmark.circle")
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                LPActionButton(title: "取消", kind: .secondary, size: .compact) {
                    store.pendingBackupImport = nil
                    dismiss()
                }
                .keyboardShortcut(.cancelAction)

                LPActionButton(
                    title: store.isBackupBusy ? "导入中…" : (importMode == "replace" ? "确认覆盖" : "确认合并"),
                    symbol: importMode == "replace" ? "arrow.triangle.2.circlepath" : "tray.and.arrow.down.fill",
                    kind: importMode == "replace" ? .destructive : .primary,
                    size: .compact
                ) {
                    Task {
                        let ok = await store.executeBackupImport(draft, mode: importMode)
                        if ok { dismiss() }
                    }
                }
                .keyboardShortcut(.defaultAction)
                .disabled(store.isBackupBusy)
            }
            .padding(.horizontal, LPTheme.Space.xl)
            .padding(.vertical, LPTheme.Space.l)
        }
        .frame(width: 540, height: 520)
        .lpCanvasBackground()
    }

    private func statCell(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(LPTheme.Typography.micro)
                .foregroundStyle(.secondary)
            Text(value)
                .lpNumeric(14, weight: .semibold)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, LPTheme.Space.s + 2)
        .padding(.vertical, LPTheme.Space.s)
        .background(
            RoundedRectangle(cornerRadius: LPTheme.Radius.chip, style: .continuous)
                .fill(ambient.surface(.inset))
        )
    }

    private func modeOptionCard(value: String, title: String, desc: String, isDestructive: Bool = false) -> some View {
        let selected = importMode == value
        let tint: Color = isDestructive ? LPTheme.danger : ambient.accent
        let shape = RoundedRectangle(cornerRadius: LPTheme.Radius.control, style: .continuous)

        return Button {
            importMode = value
        } label: {
            HStack(alignment: .top, spacing: LPTheme.Space.m) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(selected ? tint : .secondary)
                    .padding(.top, 1)

                VStack(alignment: .leading, spacing: 3) {
                    Text(title)
                        .font(LPTheme.Typography.calloutEmphasis)
                        .foregroundStyle(selected && isDestructive ? tint : .primary)
                    Text(desc)
                        .font(LPTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .multilineTextAlignment(.leading)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(LPTheme.Space.m)
            .background(shape.fill(selected ? tint.opacity(0.09) : ambient.surface(.raised)))
            .overlay(
                shape.strokeBorder(
                    selected ? tint.opacity(0.50) : ambient.hairline,
                    lineWidth: selected ? 1.5 : ambient.hairlineWidth
                )
            )
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}
