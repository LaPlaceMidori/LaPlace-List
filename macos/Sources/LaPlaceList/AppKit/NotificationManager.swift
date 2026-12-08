import AppKit
import Foundation
import LaPlaceUI
import SwiftUI
import UserNotifications

/// Planned reminder trigger for a concrete occurrence of a timed Calendar Event or Task.
struct PlannedScheduleReminder: Identifiable, Sendable, Equatable {
    let id: String
    let entityKind: String // "event" | "task"
    let entityId: String
    let eventTitle: String
    let title: String
    let subtitle: String
    let body: String
    let fireDate: Date
    let offsetMinutes: Int
    let playSound: Bool

    var signature: String {
        "v2|\(Int(fireDate.timeIntervalSince1970))|\(title)|\(subtitle)|\(body)|\(playSound ? 1 : 0)"
    }
}

/// Native macOS System Notification Engine (`UNUserNotificationCenter`) + Precision Fallback Watcher.
/// - Schedules up to 58 rolling `UNCalendarNotificationTrigger` requests in macOS `usernoted` via diff-based reconciliation.
/// - Displays native top-right macOS banners & plays system sound even when the app is frontmost (`willPresent`).
/// - Supports interactive banner actions:「5 分钟后再提醒」and「知道了」, plus click-to-jump to the event.
/// - Falls back to a sleek top-right AppKit floating HUD alert if macOS notification permission is currently denied.
@MainActor
final class ScheduleNotificationManager: NSObject, ObservableObject, UNUserNotificationCenterDelegate {
    static let shared = ScheduleNotificationManager()

    static let categoryIdentifier = "LAPLACE_SCHEDULE_REMINDER"
    static let actionSnooze5 = "LAPLACE_SNOOZE_5M"
    static let actionDismiss = "LAPLACE_DISMISS"
    static let bundledSoundFileName = "LaPlaceReminder.aiff"

    @Published private(set) var authStatus: UNAuthorizationStatus = .notDetermined
    @Published private(set) var soundSetting: UNNotificationSetting = .notSupported
    @Published private(set) var alertSetting: UNNotificationSetting = .notSupported
    @Published private(set) var scheduledCount: Int = 0
    @Published private(set) var upcomingPreview: [PlannedScheduleReminder] = []

    weak var store: AppStore?

    private var periodicTimerTask: Task<Void, Never>?
    private var activeObserverTokens: [NSObjectProtocol] = []
    private var latestSnapshot: BootstrapResponse?
    private var hasPromptedAuthorization: Bool = false
    private var deliveredFallbackIds: Set<String> = []
    private var fallbackPanel: NSPanel?
    private var activeChimeSound: NSSound?

    private override init() {
        super.init()
    }

    var isAppBundleAvailable: Bool {
        Bundle.main.bundleURL.pathExtension == "app" && Bundle.main.bundleIdentifier != nil
    }

    var isSoundBlockedBySystem: Bool {
        isAppBundleAvailable
            && (authStatus == .authorized || authStatus == .provisional)
            && (soundSetting == .disabled || authStatus == .provisional)
    }

    var authStatusText: String {
        if !isAppBundleAvailable {
            return "内置提醒横幅"
        }
        switch authStatus {
        case .authorized:
            if soundSetting == .disabled {
                return "已静音"
            }
            if alertSetting == .disabled {
                return "仅通知中心"
            }
            return "已授权系统通知"
        case .provisional:
            return "静默系统通知"
        case .denied:
            return "权限已关闭（桌面兜底）"
        case .notDetermined:
            return "尚未授权"
        @unknown default:
            return "未知状态"
        }
    }

    private static func bundledSoundURL() -> URL? {
        if let url = Bundle.main.url(forResource: "LaPlaceReminder", withExtension: "aiff") {
            return url
        }
        let libSound = Bundle.main.bundleURL.appendingPathComponent("Contents/Library/Sounds/\(bundledSoundFileName)")
        if FileManager.default.fileExists(atPath: libSound.path) {
            return libSound
        }
        return nil
    }

    private static func reminderNotificationSound() -> UNNotificationSound {
        if bundledSoundURL() != nil {
            return UNNotificationSound(named: UNNotificationSoundName(bundledSoundFileName))
        }
        return .default
    }

    private func playLocalChime() {
        activeChimeSound?.stop()
        let sound: NSSound? = {
            if let url = Self.bundledSoundURL(),
               let bundled = NSSound(contentsOf: url, byReference: false) {
                return bundled
            }
            if let glass = NSSound(named: NSSound.Name("Glass"))?.copy() as? NSSound {
                return glass
            }
            return nil
        }()
        if let sound {
            activeChimeSound = sound
            if !sound.play() {
                NSSound.beep()
            }
        } else {
            NSSound.beep()
        }
    }

    func bootstrap(store: AppStore) {
        self.store = store
        configureSystemNotificationCenter()
        installSystemLifecycleObservers()
        startPeriodicMaintenanceLoop()
        Task {
            await refreshAuthorizationStatus()
        }
    }

    private func configureSystemNotificationCenter() {
        guard isAppBundleAvailable else { return }
        let center = UNUserNotificationCenter.current()
        center.delegate = self

        let snoozeAction = UNNotificationAction(
            identifier: Self.actionSnooze5,
            title: "5 分钟后再提醒",
            options: []
        )
        let dismissAction = UNNotificationAction(
            identifier: Self.actionDismiss,
            title: "知道了",
            options: []
        )
        let category = UNNotificationCategory(
            identifier: Self.categoryIdentifier,
            actions: [snoozeAction, dismissAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        center.setNotificationCategories([category])
    }

    private func installSystemLifecycleObservers() {
        guard activeObserverTokens.isEmpty else { return }
        let nc = NotificationCenter.default
        let wake = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { _ in
            Task { @MainActor in
                await ScheduleNotificationManager.shared.refreshAuthorizationStatus()
                if let snap = ScheduleNotificationManager.shared.latestSnapshot {
                    await ScheduleNotificationManager.shared.reconcileSchedule(with: snap)
                }
            }
        }
        let active = nc.addObserver(
            forName: NSApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { _ in
            Task { @MainActor in
                let mgr = ScheduleNotificationManager.shared
                let prevAuth = mgr.authStatus
                let prevSound = mgr.soundSetting
                let prevAlert = mgr.alertSetting
                await mgr.refreshAuthorizationStatus()
                if (mgr.authStatus != prevAuth || mgr.soundSetting != prevSound || mgr.alertSetting != prevAlert),
                   let snap = mgr.latestSnapshot {
                    await mgr.reconcileSchedule(with: snap)
                }
            }
        }
        activeObserverTokens = [wake, active]
    }

    private func startPeriodicMaintenanceLoop() {
        periodicTimerTask?.cancel()
        periodicTimerTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(15))
                guard let self, !Task.isCancelled else { break }
                if let snap = self.latestSnapshot {
                    self.checkFallbackDueReminders(snapshot: snap, now: Date())
                    // Top up the rolling 58-item window periodically as time advances
                    let cal = Calendar.current
                    if cal.component(.second, from: Date()) < 16 {
                        await self.reconcileSchedule(with: snap)
                    }
                }
            }
        }
    }

    // MARK: - Permissions & Settings Actions

    func refreshAuthorizationStatus() async {
        guard isAppBundleAvailable else { return }
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        authStatus = settings.authorizationStatus
        soundSetting = settings.soundSetting
        alertSetting = settings.alertSetting
    }

    @discardableResult
    func requestPermissionIfNeeded(explicitUserAction: Bool = false) async -> Bool {
        guard isAppBundleAvailable else { return false }
        await refreshAuthorizationStatus()

        if authStatus == .authorized || authStatus == .provisional {
            return true
        }

        if authStatus == .notDetermined && (!hasPromptedAuthorization || explicitUserAction) {
            hasPromptedAuthorization = true
            let center = UNUserNotificationCenter.current()
            let granted = (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
            await refreshAuthorizationStatus()
            if granted, let snap = latestSnapshot {
                await reconcileSchedule(with: snap)
            }
            return granted
        }

        if explicitUserAction && authStatus == .denied {
            openSystemNotificationSettings()
        }
        return false
    }

    func openSystemNotificationSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension") {
            NSWorkspace.shared.open(url)
        }
    }

    func sendTestNotification() async {
        let playSound = latestSnapshot?.preferences.effectiveNotifySound ?? true
        let granted = await requestPermissionIfNeeded(explicitUserAction: true)

        if isAppBundleAvailable && (granted || authStatus == .authorized || authStatus == .provisional) {
            let content = UNMutableNotificationContent()
            content.title = "🔔 日程提醒测试成功"
            content.subtitle = "LaPlace List 系统级通知已就绪"
            let summary = latestSnapshot?.preferences.defaultSummaryLabel ?? "提前 10 分钟 + 准点"
            content.body = "当前默认规则：\(summary)。到点时将通过 macOS 系统通知中心准时提醒。"
            content.categoryIdentifier = Self.categoryIdentifier
            content.interruptionLevel = .timeSensitive
            content.userInfo = [
                "eventTitle": "日程提醒测试",
                "playSound": playSound,
            ]
            if playSound {
                content.sound = Self.reminderNotificationSound()
            }
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: 1, repeats: false)
            let req = UNNotificationRequest(
                identifier: "lp_test_\(Int(Date().timeIntervalSince1970))",
                content: content,
                trigger: trigger
            )
            do {
                try await UNUserNotificationCenter.current().add(req)
                if playSound && isSoundBlockedBySystem {
                    store?.showToast("通知声音已在系统设置中关闭", kind: .warning)
                } else {
                    store?.showToast("已发送 macOS 系统测试通知")
                }
                return
            } catch {
                // Fall through to floating HUD alert
            }
        }

        presentFallbackBanner(
            title: "🔔 日程提醒测试（桌面横幅）",
            subtitle: "若需使用 macOS 原生通知中心，请在系统设置中允许 LaPlace List 通知",
            body: "当前默认规则：\(latestSnapshot?.preferences.defaultSummaryLabel ?? "提前 10 分钟 + 准点")",
            eventId: nil,
            eventTitle: "日程提醒测试",
            playSound: playSound
        )
    }

    // MARK: - Rolling Schedule Computation & Diff-Based Reconciliation

    func reconcileSchedule(with snapshot: BootstrapResponse) async {
        latestSnapshot = snapshot
        let prefs = snapshot.preferences

        guard prefs.effectiveNotifyEnabled else {
            upcomingPreview = []
            scheduledCount = 0
            if isAppBundleAvailable {
                let center = UNUserNotificationCenter.current()
                let pending = await center.pendingNotificationRequests()
                let lpIds = pending.map(\.identifier).filter { $0.hasPrefix("lp.") }
                if !lpIds.isEmpty {
                    center.removePendingNotificationRequests(withIdentifiers: lpIds)
                }
            }
            return
        }

        // Automatically prompt once when timed schedules exist and status is notDetermined
        await refreshAuthorizationStatus()
        let planned = Self.computeUpcomingReminders(from: snapshot, now: Date(), horizonDays: 7)
        upcomingPreview = Array(planned.prefix(12))

        if !planned.isEmpty && authStatus == .notDetermined && !hasPromptedAuthorization {
            _ = await requestPermissionIfNeeded(explicitUserAction: false)
        }

        guard isAppBundleAvailable && (authStatus == .authorized || authStatus == .provisional) else {
            scheduledCount = min(58, planned.count)
            return
        }

        // macOS allows at most 64 pending local notifications per app; cap rolling window at 58
        let now = Date()
        let windowItems = Array(
            planned
                .filter { $0.fireDate.timeIntervalSince(now) > 1.0 }
                .prefix(58)
        )
        let desiredById = Dictionary(uniqueKeysWithValues: windowItems.map { ($0.id, $0) })

        let center = UNUserNotificationCenter.current()
        let existing = await center.pendingNotificationRequests()
        let existingLp = existing.filter { $0.identifier.hasPrefix("lp.") }

        var idsToRemove: [String] = []
        var unchangedIds: Set<String> = []

        for req in existingLp {
            if let target = desiredById[req.identifier] {
                let oldSig = req.content.userInfo["sig"] as? String
                if oldSig == target.signature {
                    unchangedIds.insert(req.identifier)
                } else {
                    idsToRemove.append(req.identifier)
                }
            } else {
                idsToRemove.append(req.identifier)
            }
        }

        if !idsToRemove.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: idsToRemove)
        }

        let cal = Calendar.current
        for item in windowItems where !unchangedIds.contains(item.id) {
            let content = UNMutableNotificationContent()
            content.title = item.title
            content.subtitle = item.subtitle
            content.body = item.body
            content.categoryIdentifier = Self.categoryIdentifier
            content.interruptionLevel = .timeSensitive
            content.threadIdentifier = "laplace.\(item.entityKind).\(item.entityId)"
            content.userInfo = [
                "sig": item.signature,
                "entityKind": item.entityKind,
                "eventId": item.entityId,
                "eventTitle": item.eventTitle,
                "offsetMinutes": item.offsetMinutes,
                "playSound": item.playSound,
            ]
            if item.playSound {
                content.sound = Self.reminderNotificationSound()
            }

            let comps = cal.dateComponents([.year, .month, .day, .hour, .minute, .second], from: item.fireDate)
            let trigger = UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
            let request = UNNotificationRequest(identifier: item.id, content: content, trigger: trigger)
            try? await center.add(request)
        }

        scheduledCount = windowItems.count
    }

    static func computeUpcomingReminders(
        from snapshot: BootstrapResponse,
        now: Date,
        horizonDays: Int = 7
    ) -> [PlannedScheduleReminder] {
        let prefs = snapshot.preferences
        guard prefs.effectiveNotifyEnabled else { return [] }

        let playSound = prefs.effectiveNotifySound
        let cal = Calendar.current
        let startOfToday = cal.startOfDay(for: now)

        let books = CalendarEventHelper.activeCalendars(snapshot.calendars)
        let visibleCalIds = Set(books.filter { $0.is_visible != 0 }.map(\.id))
        let allEvents = (snapshot.calendarEvents ?? []).filter {
            !$0.is_all_day && visibleCalIds.contains($0.calendar_id)
        }

        var results: [PlannedScheduleReminder] = []

        for dayOffset in 0...max(1, horizonDays) {
            guard let dayDate = cal.date(byAdding: .day, value: dayOffset, to: startOfToday) else { continue }
            let dayKey = DateHelper.offsetKey(0, from: dayDate)
            let dayCompact = dayKey.replacingOccurrences(of: "-", with: "")

            // 1. Timed Calendar Events (including daily / workday / weekly / monthly / yearly schedules)
            for ev in allEvents {
                guard CalendarEventHelper.occursOn(ev, dayKey: dayKey, date: dayDate) else { continue }
                let sTime = DateHelper.timePart(ev.start_at)
                guard let totalMins = TaskTimeHelper.parseHmToMinutes(sTime) else { continue }

                var comps = cal.dateComponents([.year, .month, .day], from: dayDate)
                comps.hour = totalMins / 60
                comps.minute = totalMins % 60
                comps.second = 0
                guard let occStart = cal.date(from: comps) else { continue }

                let offsets = ev.resolvedReminderOffsets(preferences: prefs)
                guard !offsets.isEmpty else { continue }

                let rangeStr = CalendarEventHelper.timeRangeText(ev)
                let locSuffix = ev.location.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? ""
                    : " · \(ev.location.trimmingCharacters(in: .whitespacesAndNewlines))"
                let hmCompact = sTime.replacingOccurrences(of: ":", with: "")

                for offset in offsets {
                    let fireDate = occStart.addingTimeInterval(TimeInterval(-offset * 60))
                    // Include recently due (-45s) for fallback watcher and all future items
                    guard fireDate.timeIntervalSince(now) >= -45 else { continue }

                    let reqId = "lp.evt.\(ev.id).\(dayCompact)T\(hmCompact).m\(offset)"
                    let title: String
                    let subtitle: String
                    let body: String

                    if offset == 0 {
                        title = "🔔 现在开始：\(ev.title)"
                        subtitle = "\(rangeStr) · 时间到了\(locSuffix)"
                        body = ev.notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ? "规定时间已到，请按计划开始执行日程"
                            : ev.notes.trimmingCharacters(in: .whitespacesAndNewlines)
                    } else {
                        title = "⏰ \(offset) 分钟后开始：\(ev.title)"
                        subtitle = "\(rangeStr)\(locSuffix)"
                        body = ev.notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ? "将于 \(sTime) 准时开始，请提前做好准备"
                            : ev.notes.trimmingCharacters(in: .whitespacesAndNewlines)
                    }

                    results.append(
                        PlannedScheduleReminder(
                            id: reqId,
                            entityKind: "event",
                            entityId: ev.id,
                            eventTitle: ev.title,
                            title: title,
                            subtitle: subtitle,
                            body: body,
                            fireDate: fireDate,
                            offsetMinutes: offset,
                            playSound: playSound
                        )
                    )
                }
            }

            // 2. Optional: Timed Todo Tasks (if enabled by user in Settings)
            if prefs.effectiveTaskNotifyEnabled {
                let defaultOffsets = prefs.effectiveNotifyMode.offsets(leadMinutes: prefs.effectiveLeadMinutes)
                if !defaultOffsets.isEmpty {
                    for task in snapshot.tasks where task.status == "todo" && !task.is_all_day {
                        let rawDt = task.start_date ?? task.due_date
                        guard DateHelper.datePart(rawDt) == dayKey else { continue }
                        let sTime = DateHelper.timePart(rawDt)
                        guard let totalMins = TaskTimeHelper.parseHmToMinutes(sTime) else { continue }

                        var comps = cal.dateComponents([.year, .month, .day], from: dayDate)
                        comps.hour = totalMins / 60
                        comps.minute = totalMins % 60
                        comps.second = 0
                        guard let occStart = cal.date(from: comps) else { continue }
                        let hmCompact = sTime.replacingOccurrences(of: ":", with: "")

                        for offset in defaultOffsets {
                            let fireDate = occStart.addingTimeInterval(TimeInterval(-offset * 60))
                            guard fireDate.timeIntervalSince(now) >= -45 else { continue }

                            let reqId = "lp.tsk.\(task.id).\(dayCompact)T\(hmCompact).m\(offset)"
                            let title = offset == 0
                                ? "🔔 待办到点：\(task.title)"
                                : "⏰ \(offset) 分钟后待办：\(task.title)"
                            let subtitle = "计划时间 \(sTime)"
                            let body = task.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                ? (offset == 0 ? "设定时间已到" : "将于 \(sTime) 到点")
                                : task.content.trimmingCharacters(in: .whitespacesAndNewlines)

                            results.append(
                                PlannedScheduleReminder(
                                    id: reqId,
                                    entityKind: "task",
                                    entityId: task.id,
                                    eventTitle: task.title,
                                    title: title,
                                    subtitle: subtitle,
                                    body: body,
                                    fireDate: fireDate,
                                    offsetMinutes: offset,
                                    playSound: playSound
                                )
                            )
                        }
                    }
                }
            }
        }

        results.sort { a, b in
            if a.fireDate != b.fireDate { return a.fireDate < b.fireDate }
            return a.id < b.id
        }
        return results
    }

    // MARK: - Fallback Watcher & Interactive Banner Handling

    private func checkFallbackDueReminders(snapshot: BootstrapResponse, now: Date) {
        // Only use fallback HUD when UNUserNotificationCenter is NOT authorized or unavailable
        let systemAuthorized = isAppBundleAvailable && (authStatus == .authorized || authStatus == .provisional)
        guard !systemAuthorized else { return }

        let candidates = Self.computeUpcomingReminders(from: snapshot, now: now, horizonDays: 1)
        for item in candidates {
            let delta = now.timeIntervalSince(item.fireDate)
            if delta >= 0 && delta <= 45 && !deliveredFallbackIds.contains(item.id) {
                deliveredFallbackIds.insert(item.id)
                presentFallbackBanner(
                    title: item.title,
                    subtitle: item.subtitle,
                    body: item.body,
                    eventId: item.entityKind == "event" ? item.entityId : nil,
                    eventTitle: item.eventTitle,
                    playSound: item.playSound
                )
            }
        }
    }

    func scheduleSnooze(eventTitle: String, subtitle: String, body: String, eventId: String?, playSound: Bool, minutes: Int = 5) {
        let secs = TimeInterval(max(1, minutes) * 60)
        if isAppBundleAvailable && (authStatus == .authorized || authStatus == .provisional) {
            let content = UNMutableNotificationContent()
            content.title = "⏰ 延后提醒：\(eventTitle)"
            content.subtitle = subtitle
            content.body = body
            content.categoryIdentifier = Self.categoryIdentifier
            content.interruptionLevel = .timeSensitive
            var info: [String: Any] = [
                "eventTitle": eventTitle,
                "playSound": playSound,
            ]
            if let eventId { info["eventId"] = eventId }
            content.userInfo = info
            if playSound { content.sound = Self.reminderNotificationSound() }

            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: secs, repeats: false)
            let req = UNNotificationRequest(
                identifier: "lp_snooze_\(Int(Date().timeIntervalSince1970))",
                content: content,
                trigger: trigger
            )
            Task {
                try? await UNUserNotificationCenter.current().add(req)
            }
            store?.showToast("已设置 \(minutes) 分钟后再提醒")
        } else {
            store?.showToast("已设置 \(minutes) 分钟后再提醒")
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(Int(secs)))
                self?.presentFallbackBanner(
                    title: "⏰ 延后提醒：\(eventTitle)",
                    subtitle: subtitle,
                    body: body,
                    eventId: eventId,
                    eventTitle: eventTitle,
                    playSound: playSound
                )
            }
        }
    }

    private func handleNotificationAction(
        actionId: String,
        entityKind: String?,
        eventId: String?,
        eventTitle: String,
        subtitle: String,
        body: String,
        playSound: Bool
    ) {
        if actionId == Self.actionSnooze5 {
            scheduleSnooze(
                eventTitle: eventTitle,
                subtitle: subtitle,
                body: body,
                eventId: eventId,
                playSound: playSound,
                minutes: 5
            )
            return
        }

        if actionId == Self.actionDismiss || actionId == UNNotificationDismissActionIdentifier {
            return
        }

        // Default click on banner: bring app to front and focus the event/task
        NSApplication.shared.activate(ignoringOtherApps: true)
        for win in NSApplication.shared.windows where win.canBecomeMain {
            win.makeKeyAndOrderFront(nil)
            break
        }
        if let eventId {
            if entityKind == "task" {
                store?.sidebarSelection = .scope(.today)
                store?.selectedTaskId = eventId
                store?.showInspector = true
            } else {
                store?.sidebarSelection = .tool(.calendar)
                store?.selectedEventId = eventId
            }
        }
    }

    // MARK: - Top-Right AppKit Floating HUD Fallback (Used only when System Notifications are Denied)

    private func presentFallbackBanner(
        title: String,
        subtitle: String,
        body: String,
        eventId: String?,
        eventTitle: String,
        playSound: Bool
    ) {
        if playSound {
            playLocalChime()
        }

        fallbackPanel?.close()
        let screenFrame = NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let width: CGFloat = 368
        let height: CGFloat = 128
        let origin = NSPoint(x: screenFrame.maxX - width - 18, y: screenFrame.maxY - height - 18)

        let panel = NSPanel(
            contentRect: NSRect(origin: origin, size: NSSize(width: width, height: height)),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.level = .statusBar
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.hidesOnDeactivate = false
        panel.isReleasedWhenClosed = false

        let view = FallbackReminderBannerView(
            title: title,
            subtitle: subtitle,
            bodyText: body,
            onOpen: { [weak self] in
                self?.fallbackPanel?.close()
                self?.handleNotificationAction(
                    actionId: UNNotificationDefaultActionIdentifier,
                    entityKind: "event",
                    eventId: eventId,
                    eventTitle: eventTitle,
                    subtitle: subtitle,
                    body: body,
                    playSound: playSound
                )
            },
            onSnooze: { [weak self] in
                self?.fallbackPanel?.close()
                self?.scheduleSnooze(
                    eventTitle: eventTitle,
                    subtitle: subtitle,
                    body: body,
                    eventId: eventId,
                    playSound: playSound,
                    minutes: 5
                )
            },
            onClose: { [weak self] in
                self?.fallbackPanel?.close()
            }
        )
        panel.contentView = NSHostingView(rootView: view)
        panel.orderFrontRegardless()
        fallbackPanel = panel

        Task { @MainActor [weak self, weak panel] in
            try? await Task.sleep(for: .seconds(18))
            if let panel, self?.fallbackPanel === panel {
                panel.close()
            }
        }
    }

    // MARK: - UNUserNotificationCenterDelegate (Swift 6 Nonisolated)

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        let playSound = (notification.request.content.userInfo["playSound"] as? Bool) ?? true
        if playSound {
            Task { @MainActor in
                ScheduleNotificationManager.shared.playLocalChime()
            }
        }
        // Omit `.sound` from completionHandler so macOS `usernoted` never double-rings alongside
        // `playLocalChime()`, while guaranteeing audible chime delivery on ad-hoc signed bundles.
        completionHandler([.banner, .list])
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let actionId = response.actionIdentifier
        let content = response.notification.request.content
        let info = content.userInfo
        let entityKind = info["entityKind"] as? String
        let eventId = info["eventId"] as? String
        let eventTitle = (info["eventTitle"] as? String) ?? content.title
        let subtitle = content.subtitle
        let body = content.body
        let playSound = (info["playSound"] as? Bool) ?? true

        Task { @MainActor in
            ScheduleNotificationManager.shared.handleNotificationAction(
                actionId: actionId,
                entityKind: entityKind,
                eventId: eventId,
                eventTitle: eventTitle,
                subtitle: subtitle,
                body: body,
                playSound: playSound
            )
        }
        completionHandler()
    }
}

private struct FallbackReminderBannerView: View {
    let title: String
    let subtitle: String
    let bodyText: String
    let onOpen: () -> Void
    let onSnooze: () -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "bell.badge.fill")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(Color(hex: 0x2E9E83))
                    .padding(.top, 2)

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13, weight: .semibold))
                        .lineLimit(1)
                    if !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.system(size: 11.5, weight: .medium))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Text(bodyText)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
                .contentShape(Rectangle())
                .onTapGesture(perform: onOpen)

                Spacer(minLength: 4)

                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 10, weight: .bold))
                        .foregroundStyle(.secondary)
                        .frame(width: 20, height: 20)
                }
                .buttonStyle(.plain)
            }

            HStack(spacing: 8) {
                Spacer()
                Button("5 分钟后再提醒", action: onSnooze)
                    .buttonStyle(.plain)
                    .font(.system(size: 11.5, weight: .medium))
                    .padding(.horizontal, 9)
                    .padding(.vertical, 4)
                    .background(Color.primary.opacity(0.07), in: RoundedRectangle(cornerRadius: 6, style: .continuous))

                Button("查看日程", action: onOpen)
                    .buttonStyle(.plain)
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Color(hex: 0x2E9E83), in: RoundedRectangle(cornerRadius: 6, style: .continuous))
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.thickMaterial, in: RoundedRectangle(cornerRadius: LPTheme.Radius.card, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: LPTheme.Radius.card, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.10), lineWidth: 0.5)
        )
    }
}
