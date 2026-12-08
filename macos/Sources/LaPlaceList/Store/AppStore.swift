import AppKit
import Foundation
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

// Local file storage in ~/Library/Application Support/LaPlaceList/profiles.json (0600 permissions, zero Keychain prompts)
private enum LocalProfileStore {
    struct Payload: Codable {
        var activeProfileId: String?
        var profiles: [ServerProfile]
    }

    private static var fileURL: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        let dir = base.appendingPathComponent("LaPlaceList", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("profiles.json")
    }

    static func load() -> Payload {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode(Payload.self, from: data) else {
            return Payload(activeProfileId: nil, profiles: [])
        }
        let valid = decoded.profiles.filter { !$0.serverUrl.isEmpty && !$0.apiKey.isEmpty }
        return Payload(activeProfileId: decoded.activeProfileId, profiles: valid)
    }

    static func save(profiles: [ServerProfile], activeProfileId: String?) {
        let payload = Payload(activeProfileId: activeProfileId, profiles: profiles)
        guard let encoded = try? JSONEncoder().encode(payload) else { return }
        let url = fileURL
        try? encoded.write(to: url, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
    }
}

// Client-only AI configuration stored strictly on this Mac (never sent to LaPlace Server)
private enum LocalAiConfigStore {
    private static var fileURL: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        let dir = base.appendingPathComponent("LaPlaceList", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("ai_config.json")
    }

    static func load() -> LocalAiConfig {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode(LocalAiConfig.self, from: data) else {
            return LocalAiConfig()
        }
        return decoded
    }

    static func save(_ config: LocalAiConfig) {
        guard let encoded = try? JSONEncoder().encode(config) else { return }
        let url = fileURL
        try? encoded.write(to: url, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
    }
}

// Client-only AI chat history stored strictly on this Mac (never sent to LaPlace Server or backups)
private enum LocalAiChatStore {
    private static var fileURL: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        let dir = base.appendingPathComponent("LaPlaceList", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("ai_chat_history.json")
    }

    static func load() -> LocalAiChatHistory {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode(LocalAiChatHistory.self, from: data) else {
            return LocalAiChatHistory()
        }
        return decoded
    }

    static func save(_ history: LocalAiChatHistory) {
        guard let encoded = try? JSONEncoder().encode(history) else { return }
        var url = fileURL
        try? encoded.write(to: url, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
    }

    static func clear() {
        let url = fileURL
        if FileManager.default.fileExists(atPath: url.path) {
            try? FileManager.default.removeItem(at: url)
        }
    }
}

@MainActor
final class AppStore: ObservableObject {
    @Published var profiles: [ServerProfile] = []
    @Published var activeProfile: ServerProfile?
    @Published var data: BootstrapResponse?
    @Published var aiConfig: LocalAiConfig = LocalAiConfig()
    @Published var aiMessages: [AiChatMessage] = []
    @Published var aiBusy: Bool = false
    @Published var aiDraftInput: String = ""
    @Published var mcpTools: [MCPToolSpec] = []
    @Published var mcpServerName: String? = nil
    @Published var syncState: String = "offline"
    @Published var isLoading: Bool = false

    @AppStorage("laplace.oledTrueDark") var oledTrueDark: Bool = false

    @Published var activeModule: MainModule = .calendar
    @Published var scope: TaskScope = .today
    @Published var selectedTaskId: String?
    @Published var selectedEventId: String?
    @Published var showSidebar: Bool = true
    @Published var showCmdPalette: Bool = false
    @Published var showDailyBriefing: Bool = false
    @Published var currentToast: LPToastMessage?
    @Published var lastSyncAt: Date? = nil

    @Published var searchText: String = ""
    @Published var showInspector: Bool = true
    @Published var sortMode: String = "default"
    @Published var showCompleted: Bool = true
    @Published var focusQuickAdd: Bool = false
    @Published var showNewListSheet: Bool = false
    @Published var showNewTagSheet: Bool = false
    @Published var pendingBackupImport: BackupImportDraft? = nil
    @Published var isBackupBusy: Bool = false

    private var wsTask: URLSessionWebSocketTask?
    private var wsLoopTask: Task<Void, Never>?
    private var wsDebounceTask: Task<Void, Never>?
    private var activeRefreshTask: Task<Void, Never>?
    private var toastDismissTask: Task<Void, Never>?
    private var aiTurnTask: Task<Void, Never>?
    private var aiSessionWireMessages: [Data] = []
    private var aiSessionEpoch: UInt64 = 0
    private var needsFollowUpRefresh: Bool = false
    private var lastAppliedSyncSeq: UInt64 = 0
    private var targetSyncSeq: UInt64 = 0

    var sidebarSelection: SidebarSelection? {
        get {
            switch activeModule {
            case .list:
                return .scope(scope)
            default:
                return .tool(activeModule)
            }
        }
        set {
            guard let newValue else { return }
            switch newValue {
            case .scope(let s):
                if s != scope || activeModule != .list {
                    selectedTaskId = nil
                    selectedEventId = nil
                }
                scope = s
                activeModule = .list
            case .tool(let m):
                if m != activeModule {
                    selectedTaskId = nil
                    selectedEventId = nil
                }
                activeModule = m
            }
        }
    }

    var api: LaPlaceAPIClient? {
        guard let p = activeProfile else { return nil }
        return LaPlaceAPIClient(serverUrl: p.serverUrl, apiKey: p.apiKey)
    }

    var accentHex: String {
        LaPlacePalette.resolveHex(data?.preferences.accent, defaultHex: LPTheme.listDefaultHex)
    }

    var accentColor: Color {
        LaPlacePalette.resolveColor(data?.preferences.accent, defaultHex: LPTheme.listDefaultHex)
    }

    var preferredColorScheme: ColorScheme? {
        switch data?.preferences.theme {
        case "dark": return .dark
        case "light": return .light
        default: return nil
        }
    }

    init() {
        aiConfig = LocalAiConfigStore.load()
        let savedChat = LocalAiChatStore.load()
        aiMessages = savedChat.messages
        aiSessionWireMessages = savedChat.wireMessages
        loadProfiles()
        ScheduleNotificationManager.shared.bootstrap(store: self)
        if let active = activeProfile {
            Task { await autoConnect(profile: active) }
        }
    }

    // MARK: - Local-Only AI Chat Session & Persistence (Never Synced to Server)

    private func persistAiChatHistory() {
        if aiMessages.isEmpty && aiSessionWireMessages.isEmpty {
            LocalAiChatStore.clear()
        } else {
            LocalAiChatStore.save(LocalAiChatHistory(messages: aiMessages, wireMessages: aiSessionWireMessages))
        }
    }

    func sendAiMessage(displayText: String, wireText: String) {
        let trimmedWire = wireText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedWire.isEmpty, !aiBusy else { return }

        aiMessages.append(AiChatMessage(role: .user, text: displayText))
        persistAiChatHistory()

        let currentWire = aiSessionWireMessages
        let epoch = aiSessionEpoch
        aiBusy = true

        aiTurnTask?.cancel()
        aiTurnTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.aiSessionEpoch == epoch {
                    self.aiBusy = false
                    self.aiTurnTask = nil
                }
            }
            do {
                let res = try await LocalAiService.runAgentTurn(
                    sessionWireMessages: currentWire,
                    userMessage: trimmedWire,
                    store: self
                )
                guard !Task.isCancelled, self.aiSessionEpoch == epoch else { return }
                self.aiSessionWireMessages = res.updatedWireMessages
                self.aiMessages.append(AiChatMessage(
                    role: .assistant,
                    text: res.reply,
                    reasoning: res.reasoning,
                    executedActions: res.executedActions,
                    tasks: res.suggestedTasks,
                    missingAttributes: res.missingAttributes,
                    missingCalendarAttributes: res.missingCalendarAttributes
                ))
                self.persistAiChatHistory()
            } catch {
                guard !Task.isCancelled, !(error is CancellationError), self.aiSessionEpoch == epoch else { return }
                if let urlErr = error as? URLError, urlErr.code == .cancelled { return }
                self.aiMessages.append(AiChatMessage(
                    role: .assistant,
                    text: error.localizedDescription,
                    isError: true
                ))
                self.persistAiChatHistory()
            }
        }
    }

    func submitAiMissingAttributes(for messageId: UUID, summary: String, followUpPrompt: String) {
        guard !aiBusy else { return }
        if let idx = aiMessages.firstIndex(where: { $0.id == messageId }) {
            aiMessages[idx].submittedAttributesSummary = summary
            persistAiChatHistory()
        }
        sendAiMessage(displayText: summary, wireText: followUpPrompt)
    }

    func submitAiMissingCalendarAttributes(for messageId: UUID, summary: String, followUpPrompt: String) {
        guard !aiBusy else { return }
        if let idx = aiMessages.firstIndex(where: { $0.id == messageId }) {
            aiMessages[idx].submittedCalendarAttributesSummary = summary
            persistAiChatHistory()
        }
        sendAiMessage(displayText: summary, wireText: followUpPrompt)
    }

    func addAiSuggestedTasks(_ items: [ParsedTaskSuggestion], in messageId: UUID, fallbackListId: String) {
        guard let api else { return }
        let unadded = items.filter { item in
            guard let idx = aiMessages.firstIndex(where: { $0.id == messageId }) else { return true }
            return !aiMessages[idx].addedTaskIds.contains(item.id)
        }
        guard !unadded.isEmpty else { return }

        let validListIds = Set((data?.lists ?? []).filter { $0.kind == "task" }.map(\.id))
        let fallbackList: String? = validListIds.contains(fallbackListId) ? fallbackListId : nil

        if let idx = aiMessages.firstIndex(where: { $0.id == messageId }) {
            for item in unadded { aiMessages[idx].addedTaskIds.insert(item.id) }
            persistAiChatHistory()
        }

        Task {
            for item in unadded {
                let lid = (item.listId.flatMap { validListIds.contains($0) ? $0 : nil }) ?? fallbackList
                var body: [String: Any] = [
                    "title": item.title,
                    "priority": item.priority,
                    "tags": item.tags ?? [],
                ]
                if let lid {
                    body["list_id"] = lid
                }
                if let d = item.dueDate {
                    body["due_date"] = d
                    body["start_date"] = item.startDate ?? d
                    body["is_all_day"] = item.isAllDay ?? !d.contains("T")
                }
                try? await api.sendVoid("/api/v1/tasks", method: "POST", body: body)
            }
            await refresh()
            showToast("已添加 \(unadded.count) 项任务", kind: .success)
        }
    }

    func clearAiChatHistory() {
        aiSessionEpoch &+= 1
        aiTurnTask?.cancel()
        aiTurnTask = nil
        aiBusy = false
        aiMessages.removeAll()
        aiSessionWireMessages.removeAll()
        LocalAiChatStore.clear()
    }

    func saveLocalAiConfig(_ next: LocalAiConfig) {
        aiConfig = next
        LocalAiConfigStore.save(next)
    }

    func updateReasoningEffort(_ effort: ReasoningEffort) {
        var next = aiConfig
        next.reasoningEffort = effort
        saveLocalAiConfig(next)
    }

    func updateAiModel(_ model: String) {
        var next = aiConfig
        next.model = model
        saveLocalAiConfig(next)
    }

    func updateAiAutoCategorize(_ enabled: Bool) {
        var next = aiConfig
        next.aiAutoCategorizeTasks = enabled
        saveLocalAiConfig(next)
    }

    private func loadProfiles() {
        let loaded = LocalProfileStore.load()
        profiles = loaded.profiles
        if let activeId = loaded.activeProfileId {
            activeProfile = profiles.first(where: { $0.id == activeId })
        }
    }

    private func persistProfiles() {
        LocalProfileStore.save(profiles: profiles, activeProfileId: activeProfile?.id)
    }

    func showToast(_ msg: String, kind: LPToastKind = .info) {
        toastDismissTask?.cancel()
        let resolvedKind: LPToastKind = {
            if kind != .info { return kind }
            if msg.contains("失败") || msg.contains("错误") || msg.contains("无效") || msg.contains("不是有效") {
                return .error
            }
            if msg.contains("已") || msg.contains("成功") || msg.contains("完成") {
                return .success
            }
            return .info
        }()
        let toast = LPToastMessage(text: msg, kind: resolvedKind)
        currentToast = toast
        toastDismissTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(2.8))
            guard !Task.isCancelled else { return }
            if self?.currentToast?.id == toast.id {
                self?.currentToast = nil
            }
        }
    }

    func dismissToast() {
        toastDismissTask?.cancel()
        currentToast = nil
    }

    func handleOpenURL(_ url: URL) {
        NSApplication.shared.activate(ignoringOtherApps: true)
        NSApplication.shared.windows.first(where: { $0.canBecomeMain })?.makeKeyAndOrderFront(nil)
        guard url.scheme?.lowercased() == "laplace-list" else { return }
        let target = (url.host ?? url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))).lowercased()
        guard activeProfile != nil else { return }
        switch target {
        case "today":
            sidebarSelection = .scope(.today)
        case "next7":
            sidebarSelection = .scope(.next7)
        case "all":
            sidebarSelection = .scope(.all)
        case "calendar":
            sidebarSelection = .tool(.calendar)
        case "kanban":
            sidebarSelection = .tool(.kanban)
        case "matrix":
            sidebarSelection = .tool(.matrix)
        case "ai":
            sidebarSelection = .tool(.ai)
        case "stats":
            sidebarSelection = .tool(.stats)
        case "settings":
            activeModule = .settings
        case "new":
            sidebarSelection = .scope(.today)
            focusQuickAdd = true
        default:
            break
        }
    }

    func connect(profile: ServerProfile, testFirst: Bool = true) async throws {
        isLoading = true
        defer { isLoading = false }
        if testFirst {
            _ = try await LaPlaceAPIClient.testConnection(serverUrl: profile.serverUrl, apiKey: profile.apiKey)
        }
        wsDebounceTask?.cancel()
        activeRefreshTask?.cancel()
        activeRefreshTask = nil
        needsFollowUpRefresh = false
        lastAppliedSyncSeq = 0
        targetSyncSeq = 0

        profiles.removeAll(where: { $0.id == profile.id })
        profiles.insert(profile, at: 0)
        activeProfile = profile
        persistProfiles()

        await refresh()
        await mountServerMCP()
        startWebSocket()
        if testFirst { showToast("已连接服务器") }
    }

    func mountServerMCP() async {
        guard let api else {
            mcpTools = []
            mcpServerName = nil
            return
        }
        do {
            let mounted = try await api.mcpHandshakeAndListTools()
            mcpServerName = mounted.serverName
            mcpTools = mounted.tools
        } catch {
            mcpTools = []
            mcpServerName = nil
        }
    }

    func autoConnect(profile: ServerProfile) async {
        do {
            try await connect(profile: profile, testFirst: false)
        } catch {
            syncState = "offline"
            activeProfile = nil
            showToast("连接失败：\(error.localizedDescription)")
        }
    }

    func disconnect() {
        wsDebounceTask?.cancel()
        wsDebounceTask = nil
        activeRefreshTask?.cancel()
        activeRefreshTask = nil
        needsFollowUpRefresh = false
        lastAppliedSyncSeq = 0
        targetSyncSeq = 0
        wsLoopTask?.cancel()
        wsTask?.cancel(with: .goingAway, reason: nil)
        wsTask = nil
        activeProfile = nil
        data = nil
        mcpTools = []
        mcpServerName = nil
        syncState = "offline"
        persistProfiles()
    }

    func deleteProfile(_ id: String) {
        profiles.removeAll(where: { $0.id == id })
        if activeProfile?.id == id { disconnect() }
        persistProfiles()
    }

    func refresh(minSeq: UInt64? = nil) async {
        guard api != nil else { return }
        if let minSeq {
            targetSyncSeq = max(targetSyncSeq, minSeq)
            if minSeq > 0, lastAppliedSyncSeq >= minSeq, activeRefreshTask == nil {
                return
            }
        }

        if let existing = activeRefreshTask {
            needsFollowUpRefresh = true
            await existing.value
            return
        }

        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            repeat {
                self.needsFollowUpRefresh = false
                guard let api = self.api else { break }
                do {
                    let snap = try await api.bootstrap()
                    let snapSeq = snap.syncSeq ?? snap.server.syncSeq ?? 0
                    // Monotonic syncSeq guard: never roll local state back to an older out-of-order HTTP snapshot
                    if snapSeq == 0 || snapSeq >= self.lastAppliedSyncSeq {
                        if snapSeq > 0 {
                            self.lastAppliedSyncSeq = snapSeq
                        }
                        self.data = snap
                        self.lastSyncAt = Date()
                        await ScheduleNotificationManager.shared.reconcileSchedule(with: snap)
                    }
                } catch {
                    if !Task.isCancelled {
                        self.showToast("同步失败：\(error.localizedDescription)")
                    }
                    break
                }
            } while !Task.isCancelled && (self.needsFollowUpRefresh || self.lastAppliedSyncSeq < self.targetSyncSeq)
            self.activeRefreshTask = nil
        }
        activeRefreshTask = task
        await task.value
    }

    private func scheduleDebouncedWsRefresh(remoteSeq: UInt64?) {
        if let remoteSeq, remoteSeq > 0 {
            if remoteSeq <= lastAppliedSyncSeq {
                return
            }
            targetSyncSeq = max(targetSyncSeq, remoteSeq)
        }
        wsDebounceTask?.cancel()
        wsDebounceTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(80))
            guard let self, !Task.isCancelled else { return }
            await self.refresh(minSeq: self.targetSyncSeq > 0 ? self.targetSyncSeq : nil)
        }
    }

    private func startWebSocket() {
        wsDebounceTask?.cancel()
        wsLoopTask?.cancel()
        wsTask?.cancel(with: .goingAway, reason: nil)
        guard let api else { return }

        wsLoopTask = Task {
            var backoffSec: UInt64 = 2
            while !Task.isCancelled {
                guard let task = api.makeWebSocketTask() else { break }
                self.wsTask = task
                task.resume()
                self.syncState = "online"
                backoffSec = 2

                while !Task.isCancelled {
                    do {
                        let msg = try await task.receive()
                        if case .string(let text) = msg,
                           let raw = text.data(using: .utf8),
                           let frame = try? JSONDecoder().decode(WsSyncFrame.self, from: raw) {
                            if frame.type == "sync" {
                                self.scheduleDebouncedWsRefresh(remoteSeq: frame.seq)
                            } else if frame.type == "connected",
                                      let seq = frame.seq,
                                      self.data != nil,
                                      seq > self.lastAppliedSyncSeq {
                                // Automatically catch up on changes missed while offline/reconnecting
                                self.scheduleDebouncedWsRefresh(remoteSeq: seq)
                            }
                        }
                    } catch {
                        break
                    }
                }

                if Task.isCancelled { break }
                self.syncState = "reconnecting"
                try? await Task.sleep(for: .seconds(backoffSec))
                backoffSec = min(15, backoffSec * 2)
            }
        }
    }

    // MARK: - Lists & Tags CRUD

    func createList(name: String, symbol: String, color: String, kind: String = "task") async {
        guard let api else { return }
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        do {
            let ack = try await api.sendAck("/api/v1/lists", method: "POST", body: [
                "name": clean, "icon": symbol, "color": color, "kind": kind, "view_mode": "list",
            ])
            await refresh(minSeq: ack.syncSeq)
            if activeModule == .kanban {
                showToast("已创建清单「\(clean)」")
            } else if let createdId = ack.id, data?.lists.contains(where: { $0.id == createdId }) == true {
                sidebarSelection = .scope(.list(createdId))
            }
        } catch {
            showToast("创建失败：\(error.localizedDescription)")
        }
    }

    func updateList(_ id: String, patch: [String: Any]) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/lists/\(id)", method: "PATCH", body: patch)
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("更新失败：\(error.localizedDescription)")
        }
    }

    func deleteList(_ id: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/lists/\(id)", method: "DELETE")
            if scope == .list(id) { scope = .all }
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("删除失败：\(error.localizedDescription)")
        }
    }

    func createTag(name: String, color: String = "#2E9E83") async {
        guard let api else { return }
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "#", with: "")
        guard !clean.isEmpty else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tags", method: "POST", body: ["name": clean, "color": color])
            await refresh(minSeq: ack.syncSeq)
            sidebarSelection = .scope(.tag(clean))
        } catch {
            showToast("创建标签失败：\(error.localizedDescription)")
        }
    }

    func updateTag(_ id: String, name: String, color: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tags/\(id)", method: "PATCH", body: ["name": name, "color": color])
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("更新标签失败：\(error.localizedDescription)")
        }
    }

    func deleteTag(_ tg: TagItem) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tags/\(tg.id)", method: "DELETE")
            if scope == .tag(tg.name) { scope = .all }
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("删除标签失败：\(error.localizedDescription)")
        }
    }

    // MARK: - Tasks & Trash CRUD

    func quickAddTask(_ text: String, listId: String? = nil, defaultDue: String? = nil) async {
        guard let api, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        var body: [String: Any] = ["text": text]
        if let listId { body["list_id"] = listId }
        if let defaultDue { body["defaultDueDate"] = defaultDue }
        do {
            let ack = try await api.sendAck("/api/v1/tasks/quick-add", method: "POST", body: body)
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("创建失败：\(error.localizedDescription)")
        }
    }

    func createAndSelectTask(
        title: String = "新任务",
        listId: String? = nil,
        dueDate: String? = nil,
        priority: Int = 0,
        quadrant: String? = nil
    ) async {
        guard let api else { return }
        var body: [String: Any] = ["title": title, "priority": priority, "kind": "task"]
        if let quadrant, !quadrant.isEmpty {
            body["quadrant"] = quadrant
        }
        if let listId, !listId.isEmpty {
            body["list_id"] = listId
        }
        if let dueDate {
            body["due_date"] = dueDate
            body["start_date"] = dueDate
        }
        if case .tag(let tg) = scope {
            body["tags"] = [tg]
        }
        do {
            let ack = try await api.sendAck("/api/v1/tasks", method: "POST", body: body)
            await refresh(minSeq: ack.syncSeq)
            if let createdId = ack.id, data?.tasks.contains(where: { $0.id == createdId }) == true {
                selectedTaskId = createdId
                showInspector = true
            }
        } catch {
            showToast("创建失败：\(error.localizedDescription)")
        }
    }

    func updateTask(_ id: String, patch: [String: Any], toast: String? = nil) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tasks/\(id)", method: "PATCH", body: patch)
            await refresh(minSeq: ack.syncSeq)
            if let toast { showToast(toast) }
        } catch {
            showToast("更新失败：\(error.localizedDescription)")
        }
    }

    func deleteTask(_ id: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tasks/\(id)", method: "DELETE")
            if selectedTaskId == id { selectedTaskId = nil }
            await refresh(minSeq: ack.syncSeq)
            showToast("已移入垃圾桶")
        } catch {
            showToast("删除失败：\(error.localizedDescription)")
        }
    }

    func restoreTask(_ id: String) async {
        await updateTask(id, patch: ["status": "todo"], toast: "已恢复任务")
    }

    func permanentlyDeleteTask(_ id: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tasks/\(id)?permanent=1", method: "DELETE")
            if selectedTaskId == id { selectedTaskId = nil }
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("彻底删除失败：\(error.localizedDescription)")
        }
    }

    func emptyTrash() async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/tasks/trash", method: "DELETE")
            selectedTaskId = nil
            await refresh(minSeq: ack.syncSeq)
            showToast("垃圾桶已清空")
        } catch {
            showToast("清空失败：\(error.localizedDescription)")
        }
    }

    // MARK: - Independent Calendars & Events CRUD

    @discardableResult
    func createCalendar(name: String, color: String = "#3B82F6", calendarType: CalendarBookType = .normal) async -> CalendarBookItem? {
        guard let api else { return nil }
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        let previousIds = Set((data?.calendars ?? []).map(\.id))
        do {
            let ack = try await api.sendAck("/api/v1/calendars", method: "POST", body: [
                "name": clean,
                "color": color,
                "calendar_type": calendarType.rawValue,
            ])
            await refresh(minSeq: ack.syncSeq)
            let refreshed = data?.calendars ?? []
            let created: CalendarBookItem? = {
                if let createdId = ack.id, !createdId.isEmpty {
                    return refreshed.first(where: { $0.id == createdId })
                        ?? CalendarBookItem(
                            id: createdId,
                            name: clean,
                            color: color,
                            is_default: 0,
                            is_visible: 1,
                            calendar_type: calendarType.rawValue
                        )
                }
                return refreshed.last(where: { !previousIds.contains($0.id) && $0.name == clean })
                    ?? refreshed.last(where: { !previousIds.contains($0.id) })
                    ?? refreshed.last(where: { $0.name == clean })
            }()
            showToast("已创建日历本「\(clean)」")
            return created
        } catch {
            showToast("创建日历本失败：\(error.localizedDescription)")
            return nil
        }
    }

    func updateCalendar(_ id: String, patch: [String: Any]) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendars/\(id)", method: "PATCH", body: patch)
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("更新日历本失败：\(error.localizedDescription)")
        }
    }

    func deleteCalendar(_ id: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendars/\(id)", method: "DELETE")
            await refresh(minSeq: ack.syncSeq)
            showToast("已删除日历本")
        } catch {
            showToast("删除日历本失败：\(error.localizedDescription)")
        }
    }

    func subscribeThirdPartyCalendar(
        presetKey: String? = nil,
        url: String? = nil,
        name: String? = nil,
        color: String? = nil,
        calendarType: CalendarBookType = .holiday
    ) async -> Bool {
        guard let api else { return false }
        var body: [String: Any] = ["calendar_type": calendarType.rawValue]
        if let presetKey, !presetKey.isEmpty { body["preset_key"] = presetKey }
        if let url, !url.isEmpty { body["url"] = url }
        if let name, !name.isEmpty { body["name"] = name }
        if let color, !color.isEmpty { body["color"] = color }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-subscriptions", method: "POST", body: body)
            await refresh(minSeq: ack.syncSeq)
            showToast("已同步导入服务端并开启月底自动更新")
            return true
        } catch {
            showToast("导入日历失败：\(error.localizedDescription)")
            return false
        }
    }

    func syncCalendarSubscription(_ subId: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-subscriptions/\(subId)/sync", method: "POST")
            await refresh(minSeq: ack.syncSeq)
            showToast("已从上游拉取更新当年最新节假日消息")
        } catch {
            showToast("同步失败：\(error.localizedDescription)")
        }
    }

    func unsubscribeCalendar(_ subId: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-subscriptions/\(subId)", method: "DELETE")
            await refresh(minSeq: ack.syncSeq)
            showToast("已取消订阅并移除关联日历")
        } catch {
            showToast("取消订阅失败：\(error.localizedDescription)")
        }
    }

    func createCalendarEvent(
        title: String,
        calendarId: String = "cal_default",
        startAt: String,
        endAt: String,
        isAllDay: Bool,
        location: String = "",
        notes: String = "",
        repeatType: String = "",
        repeatUntil: String = "",
        reminders: [Int] = []
    ) async {
        guard let api else { return }
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        var body: [String: Any] = [
            "title": clean,
            "calendar_id": calendarId,
            "start_at": startAt,
            "end_at": endAt,
            "is_all_day": isAllDay,
            "location": location,
            "notes": notes,
            "reminders": reminders,
        ]
        if !repeatType.isEmpty {
            var rule: [String: Any] = ["type": repeatType, "interval": 1]
            if repeatUntil.count >= 10 {
                rule["until"] = String(repeatUntil.prefix(10))
            }
            body["repeatRule"] = rule
        }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-events", method: "POST", body: body)
            await refresh(minSeq: ack.syncSeq)
            if let createdId = ack.id, data?.calendarEvents?.contains(where: { $0.id == createdId }) == true {
                selectedEventId = createdId
            }
            showToast("已创建日程「\(clean)」")
        } catch {
            showToast("创建日程失败：\(error.localizedDescription)")
        }
    }

    func updateCalendarEvent(_ id: String, patch: [String: Any], toast: String? = nil) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-events/\(id)", method: "PATCH", body: patch)
            await refresh(minSeq: ack.syncSeq)
            if let toast { showToast(toast) }
        } catch {
            showToast("更新日程失败：\(error.localizedDescription)")
        }
    }

    func deleteCalendarEvent(_ id: String) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/calendar-events/\(id)", method: "DELETE")
            if selectedEventId == id { selectedEventId = nil }
            await refresh(minSeq: ack.syncSeq)
            showToast("已删除日程")
        } catch {
            showToast("删除日程失败：\(error.localizedDescription)")
        }
    }

    func updatePreferences(_ patch: [String: Any]) async {
        guard let api else { return }
        do {
            let ack = try await api.sendAck("/api/v1/settings", method: "PUT", body: patch)
            await refresh(minSeq: ack.syncSeq)
        } catch {
            showToast("设置保存失败：\(error.localizedDescription)")
        }
    }

    // MARK: - Cross-Server Backup Export & Import

    func exportBackupToFile() {
        guard let api, !isBackupBusy else { return }
        let df = DateFormatter()
        df.dateFormat = "yyyy-MM-dd-HHmm"
        df.locale = Locale(identifier: "en_US_POSIX")
        let defaultName = "LaPlace-List-备份-\(df.string(from: Date())).json"

        let panel = NSSavePanel()
        panel.title = "导出完整工作区备份"
        panel.message = "导出当前服务端的所有任务、清单、日历日程、节假日订阅、倒数日、便签与偏好设置（不含密钥）"
        panel.nameFieldStringValue = defaultName
        panel.allowedContentTypes = [.json]
        panel.canCreateDirectories = true

        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let destURL = panel.url else { return }

        isBackupBusy = true
        Task {
            defer { isBackupBusy = false }
            do {
                let raw = try await api.exportBackupData()
                // Pretty-print JSON cleanly if small/medium, otherwise write exact valid JSON
                var outputData = raw
                if let obj = try? JSONSerialization.jsonObject(with: raw),
                   let pretty = try? JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted, .sortedKeys]) {
                    outputData = pretty
                }
                try outputData.write(to: destURL, options: .atomic)
                showToast("已成功导出备份文件「\(destURL.lastPathComponent)」")
            } catch {
                showToast("导出备份失败：\(error.localizedDescription)")
            }
        }
    }

    func selectBackupFileToImport() {
        guard api != nil, !isBackupBusy else { return }
        let panel = NSOpenPanel()
        panel.title = "选择要导入同步的 LaPlace List 备份文件"
        panel.message = "选择从另一个客户端导出的 .json 备份文件，随后可预览条目数量并选择合并或覆盖方式"
        panel.allowedContentTypes = [.json]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false

        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let fileURL = panel.url else { return }

        do {
            let rawData = try Data(contentsOf: fileURL)
            guard let draft = BackupImportDraft.parse(data: rawData, fileName: fileURL.lastPathComponent) else {
                showToast("所选文件不是有效的 LaPlace List 备份格式")
                return
            }
            pendingBackupImport = draft
        } catch {
            showToast("读取备份文件失败：\(error.localizedDescription)")
        }
    }

    func executeBackupImport(_ draft: BackupImportDraft, mode: String) async -> Bool {
        guard let api else { return false }
        isBackupBusy = true
        defer { isBackupBusy = false }
        do {
            let res = try await api.importBackupData(draft.rawData, mode: mode)
            pendingBackupImport = nil
            selectedTaskId = nil
            selectedEventId = nil
            await refresh(minSeq: res.syncSeq)
            let c = res.imported
            let summary = "导入完成：\(c?.tasks ?? 0) 条任务 · \(c?.lists ?? 0) 个清单 · \(c?.calendars ?? 0) 个日历 · \(c?.calendarEvents ?? 0) 条日程"
            showToast(summary)
            return true
        } catch {
            showToast("导入同步失败：\(error.localizedDescription)")
            return false
        }
    }
}
