import Foundation
import SwiftUI

struct ServerProfile: Codable, Identifiable, Equatable, Sendable {
    var id: String
    var label: String
    var serverUrl: String
    var apiKey: String
}

struct ServerMeta: Codable, Sendable {
    let name: String
    let version: String
    let syncSeq: UInt64?
    let onlineClients: Int?
    let memoryMB: Int?
}

struct MutationAckResponse: Codable, Sendable {
    let id: String?
    let syncSeq: UInt64?
}

struct WsSyncFrame: Codable, Sendable {
    let type: String
    let entity: String?
    let action: String?
    let id: String?
    let seq: UInt64?
}

struct BackupImportCounts: Codable, Sendable {
    let mode: String?
    let folders: Int?
    let lists: Int?
    let sections: Int?
    let tags: Int?
    let tasks: Int?
    let matrixViews: Int?
    let countdowns: Int?
    let stickyNotes: Int?
    let calendars: Int?
    let calendarEvents: Int?
    let calendarSubscriptions: Int?
}

struct BackupImportResponse: Codable, Sendable {
    let ok: Bool?
    let syncSeq: UInt64?
    let imported: BackupImportCounts?
}

struct BackupImportDraft: Identifiable, Sendable {
    let id = UUID()
    let fileName: String
    let rawData: Data
    let exportedAt: String
    let version: String
    let hasPreferences: Bool
    let foldersCount: Int
    let listsCount: Int
    let sectionsCount: Int
    let tagsCount: Int
    let tasksCount: Int
    let calendarsCount: Int
    let calendarEventsCount: Int
    let subscriptionsCount: Int
    let countdownsCount: Int
    let stickyNotesCount: Int

    var totalItemCount: Int {
        listsCount + tasksCount + calendarsCount + calendarEventsCount + subscriptionsCount + tagsCount + countdownsCount + stickyNotesCount
    }

    static func parse(data: Data, fileName: String) -> BackupImportDraft? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        let format = obj["format"] as? String
        let arrayKeys = ["tasks", "lists", "folders", "calendarEvents", "calendars", "calendarSubscriptions", "tags", "countdowns", "stickyNotes"]
        let hasKnownShape = format == "laplace-list-backup" || arrayKeys.contains { obj[$0] is [Any] }
        guard hasKnownShape else { return nil }

        func arrCount(_ keys: String...) -> Int {
            for k in keys {
                if let a = obj[k] as? [Any] { return a.count }
            }
            return 0
        }

        return BackupImportDraft(
            fileName: fileName,
            rawData: data,
            exportedAt: (obj["exportedAt"] as? String) ?? "未知时间",
            version: (obj["version"] as? String) ?? "1.0",
            hasPreferences: obj["preferences"] is [String: Any],
            foldersCount: arrCount("folders"),
            listsCount: arrCount("lists"),
            sectionsCount: arrCount("sections"),
            tagsCount: arrCount("tags"),
            tasksCount: arrCount("tasks"),
            calendarsCount: arrCount("calendars"),
            calendarEventsCount: arrCount("calendarEvents", "calendar_events"),
            subscriptionsCount: arrCount("calendarSubscriptions", "calendar_subscriptions"),
            countdownsCount: arrCount("countdowns"),
            stickyNotesCount: arrCount("stickyNotes", "sticky_notes")
        )
    }
}

enum ScheduleReminderMode: String, Codable, CaseIterable, Identifiable, Sendable {
    case both = "both"
    case leadOnly = "lead_only"
    case onTimeOnly = "ontime_only"
    case none = "none"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .both: return "提前 + 准点双重提醒"
        case .leadOnly: return "仅提前提醒"
        case .onTimeOnly: return "仅准点提醒"
        case .none: return "不提醒"
        }
    }

    func offsets(leadMinutes: Int) -> [Int] {
        let clampedLead = max(1, min(1440, leadMinutes))
        switch self {
        case .both:
            return [clampedLead, 0]
        case .leadOnly:
            return [clampedLead]
        case .onTimeOnly:
            return [0]
        case .none:
            return []
        }
    }
}

struct AppPreferences: Codable, Equatable, Sendable {
    var theme: String?
    var accent: String?
    var weekStart: Int?
    var showLunar: Bool?
    var scheduleNotifyEnabled: Bool?
    var scheduleNotifyMode: String?
    var scheduleLeadMinutes: Int?
    var scheduleNotifySound: Bool?
    var taskNotifyEnabled: Bool?

    var effectiveNotifyEnabled: Bool { scheduleNotifyEnabled ?? true }
    var effectiveNotifySound: Bool { scheduleNotifySound ?? true }
    var effectiveTaskNotifyEnabled: Bool { taskNotifyEnabled ?? false }
    var effectiveLeadMinutes: Int { max(1, min(1440, scheduleLeadMinutes ?? 10)) }
    var effectiveNotifyMode: ScheduleReminderMode {
        ScheduleReminderMode(rawValue: scheduleNotifyMode ?? "both") ?? .both
    }

    var defaultSummaryLabel: String {
        guard effectiveNotifyEnabled else { return "全局通知已关闭" }
        let lead = effectiveLeadMinutes
        switch effectiveNotifyMode {
        case .both: return "提前 \(lead) 分钟 + 准点"
        case .leadOnly: return "提前 \(lead) 分钟"
        case .onTimeOnly: return "仅准点"
        case .none: return "不提醒"
        }
    }
}

enum ReasoningEffort: String, Codable, CaseIterable, Identifiable, Sendable {
    case none = "none"
    case low = "low"
    case medium = "medium"
    case high = "high"
    case extraHigh = "xhigh"
    case max = "max"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .none: return "none"
        case .low: return "low"
        case .medium: return "medium"
        case .high: return "high"
        case .extraHigh: return "extra high"
        case .max: return "max"
        }
    }
}

struct LocalAiConfig: Codable, Equatable, Sendable {
    var baseUrl: String = ""
    var apiKey: String = ""
    var model: String = ""
    var reasoningEffort: ReasoningEffort = .medium
    var cachedModels: [String] = []
    var aiAutoCategorizeTasks: Bool = true

    enum CodingKeys: String, CodingKey {
        case baseUrl, apiKey, model, reasoningEffort, cachedModels, aiAutoCategorizeTasks
    }

    init(
        baseUrl: String = "",
        apiKey: String = "",
        model: String = "",
        reasoningEffort: ReasoningEffort = .medium,
        cachedModels: [String] = [],
        aiAutoCategorizeTasks: Bool = true
    ) {
        self.baseUrl = baseUrl
        self.apiKey = apiKey
        self.model = model
        self.reasoningEffort = reasoningEffort
        self.cachedModels = cachedModels
        self.aiAutoCategorizeTasks = aiAutoCategorizeTasks
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        baseUrl = (try? c.decode(String.self, forKey: .baseUrl)) ?? ""
        apiKey = (try? c.decode(String.self, forKey: .apiKey)) ?? ""
        model = (try? c.decode(String.self, forKey: .model)) ?? ""
        reasoningEffort = (try? c.decode(ReasoningEffort.self, forKey: .reasoningEffort)) ?? .medium
        cachedModels = (try? c.decode([String].self, forKey: .cachedModels)) ?? []
        aiAutoCategorizeTasks = (try? c.decode(Bool.self, forKey: .aiAutoCategorizeTasks)) ?? true
    }

    var isReady: Bool {
        let u = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let m = model.trimmingCharacters(in: .whitespacesAndNewlines)
        let k = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let isLocal = u.lowercased().contains("localhost") || u.lowercased().contains("127.0.0.1")
        return !u.isEmpty && !m.isEmpty && (!k.isEmpty || isLocal)
    }
}

struct FolderItem: Codable, Identifiable, Sendable {
    let id: String
    var name: String
    var icon: String?
    var color: String?
}

struct TaskListItem: Codable, Identifiable, Sendable {
    let id: String
    var folder_id: String?
    var name: String
    var icon: String?
    var color: String?
    var kind: String
    var view_mode: String
}

struct SectionItem: Codable, Identifiable, Sendable {
    let id: String
    var list_id: String?
    var name: String
}

struct TagItem: Codable, Identifiable, Sendable {
    let id: String
    var name: String
    var color: String?
}

struct ChecklistItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var title: String
    var done: Bool
}

struct RepeatRule: Codable, Equatable, Sendable {
    var type: String
    var interval: Int?
    var basis: String?
    var ebbinghausStep: Int?
    var until: String?
}

enum TaskQuadrant: String, CaseIterable, Identifiable, Codable, Sendable {
    case q1, q2, q3, q4

    var id: String { rawValue }

    var label: String {
        switch self {
        case .q1: return "重要且紧急"
        case .q2: return "重要不紧急"
        case .q3: return "紧急不重要"
        case .q4: return "不重要不紧急"
        }
    }

    var priority: Int {
        switch self {
        case .q1: return 5
        case .q2: return 3
        case .q3: return 1
        case .q4: return 0
        }
    }

    var color: Color {
        switch self {
        case .q1: return Color(hex: 0xE5484D)
        case .q2: return Color(hex: 0xF59E0B)
        case .q3: return Color(hex: 0x3B82F6)
        case .q4: return Color(hex: 0x2E9E83)
        }
    }

    static func parse(_ raw: String?) -> TaskQuadrant? {
        guard let s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
        switch s.lowercased() {
        case "q1", "1", "重要且紧急", "紧急且重要", "第一象限": return .q1
        case "q2", "2", "重要不紧急", "重要但不紧急", "第二象限": return .q2
        case "q3", "3", "紧急不重要", "紧急但不重要", "第三象限": return .q3
        case "q4", "4", "不重要不紧急", "不紧急不重要", "第四象限": return .q4
        default: return nil
        }
    }
}

struct AiMissingAttributesPrompt: Codable, Equatable, Sendable {
    let missingGroup: Bool
    let missingQuadrant: Bool
    let message: String
    let pendingTaskSummary: String?
}

struct AiMissingCalendarAttributesPrompt: Codable, Equatable, Sendable {
    let target: String // "calendar" | "event"
    let missingCalendar: Bool
    let missingCalendarType: Bool
    let message: String
    let pendingSummary: String?
}

struct AiChatMessage: Codable, Identifiable, Equatable, Sendable {
    enum Role: String, Codable, Sendable { case user, assistant }

    let id: UUID
    let role: Role
    var text: String
    var reasoning: String?
    var executedActions: [String]
    var tasks: [ParsedTaskSuggestion]
    var addedTaskIds: Set<String>
    var missingAttributes: AiMissingAttributesPrompt?
    var submittedAttributesSummary: String?
    var missingCalendarAttributes: AiMissingCalendarAttributesPrompt?
    var submittedCalendarAttributesSummary: String?
    var isError: Bool

    enum CodingKeys: String, CodingKey {
        case id, role, text, reasoning, executedActions, tasks, addedTaskIds
        case missingAttributes, submittedAttributesSummary
        case missingCalendarAttributes, submittedCalendarAttributesSummary
        case isError
    }

    init(
        id: UUID = UUID(),
        role: Role,
        text: String,
        reasoning: String? = nil,
        executedActions: [String] = [],
        tasks: [ParsedTaskSuggestion] = [],
        addedTaskIds: Set<String> = [],
        missingAttributes: AiMissingAttributesPrompt? = nil,
        submittedAttributesSummary: String? = nil,
        missingCalendarAttributes: AiMissingCalendarAttributesPrompt? = nil,
        submittedCalendarAttributesSummary: String? = nil,
        isError: Bool = false
    ) {
        self.id = id
        self.role = role
        self.text = text
        self.reasoning = reasoning
        self.executedActions = executedActions
        self.tasks = tasks
        self.addedTaskIds = addedTaskIds
        self.missingAttributes = missingAttributes
        self.submittedAttributesSummary = submittedAttributesSummary
        self.missingCalendarAttributes = missingCalendarAttributes
        self.submittedCalendarAttributesSummary = submittedCalendarAttributesSummary
        self.isError = isError
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? c.decode(UUID.self, forKey: .id)) ?? UUID()
        role = (try? c.decode(Role.self, forKey: .role)) ?? .assistant
        text = (try? c.decode(String.self, forKey: .text)) ?? ""
        reasoning = try? c.decodeIfPresent(String.self, forKey: .reasoning)
        executedActions = (try? c.decode([String].self, forKey: .executedActions)) ?? []
        tasks = (try? c.decode([ParsedTaskSuggestion].self, forKey: .tasks)) ?? []
        addedTaskIds = (try? c.decode(Set<String>.self, forKey: .addedTaskIds)) ?? []
        missingAttributes = try? c.decodeIfPresent(AiMissingAttributesPrompt.self, forKey: .missingAttributes)
        submittedAttributesSummary = try? c.decodeIfPresent(String.self, forKey: .submittedAttributesSummary)
        missingCalendarAttributes = try? c.decodeIfPresent(AiMissingCalendarAttributesPrompt.self, forKey: .missingCalendarAttributes)
        submittedCalendarAttributesSummary = try? c.decodeIfPresent(String.self, forKey: .submittedCalendarAttributesSummary)
        isError = (try? c.decode(Bool.self, forKey: .isError)) ?? false
    }
}

struct LocalAiChatHistory: Codable, Equatable, Sendable {
    var messages: [AiChatMessage]
    var wireMessages: [Data]

    enum CodingKeys: String, CodingKey {
        case messages, wireMessages
    }

    init(messages: [AiChatMessage] = [], wireMessages: [Data] = []) {
        self.messages = messages
        self.wireMessages = wireMessages
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        messages = (try? c.decode([AiChatMessage].self, forKey: .messages)) ?? []
        wireMessages = (try? c.decode([Data].self, forKey: .wireMessages)) ?? []
    }
}

struct AiContextUsage: Equatable, Sendable {
    let promptTokens: Int
    let completionTokens: Int
    let totalTokens: Int
    let turnCount: Int
    let messageCount: Int
    let isEstimated: Bool

    static let empty = AiContextUsage(
        promptTokens: 0,
        completionTokens: 0,
        totalTokens: 0,
        turnCount: 0,
        messageCount: 0,
        isEstimated: false
    )
}

struct TaskItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var list_id: String?
    var section_id: String?
    var parent_id: String?
    var title: String
    var content: String
    var kind: String
    var status: String
    var priority: Int
    var quadrant: String?
    var is_pinned: Bool
    var start_date: String?
    var due_date: String?
    var is_all_day: Bool
    var repeatRule: RepeatRule?
    var checklist: [ChecklistItem]
    var tags: [String]
    var completed_at: String?
    var created_at: String?
    var updated_at: String?

    func effectiveQuadrant(todayKey: String = DateHelper.todayKey()) -> TaskQuadrant {
        if let explicit = TaskQuadrant.parse(quadrant) {
            return explicit
        }
        let d = DateHelper.datePart(due_date ?? start_date)
        if priority == 5 && (d.isEmpty || d <= todayKey) { return .q1 }
        if (priority == 5 && d > todayKey) || priority == 3 { return .q2 }
        if priority == 1 { return .q3 }
        return .q4
    }
}

struct MatrixQuadrants: Codable, Sendable {
    var q1: String?
    var q2: String?
    var q3: String?
    var q4: String?
    var listIds: [String]?
}

struct MatrixViewItem: Codable, Identifiable, Sendable {
    let id: String
    var name: String
    var is_default: Int
    var quadrants: MatrixQuadrants?
}

struct CountdownItem: Codable, Identifiable, Sendable {
    let id: String
    var title: String
    var target_date: String
    var mode: String
    var include_start_day: Int
    var cover_gradient: String
    var tape_color: String
    var note: String
    var show_in_calendar: Int
}

struct StickyNoteItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var title: String
    var content: String
    var paper_color: String
    var checklist: [ChecklistItem]
}

enum CalendarBookType: String, CaseIterable, Identifiable, Codable, Sendable {
    case normal = "normal"
    case holiday = "holiday"
    case special = "special"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .normal: return "普通日历"
        case .holiday: return "节假日"
        case .special: return "特殊日期"
        }
    }

    var shortLabel: String {
        switch self {
        case .normal: return "普通"
        case .holiday: return "节假日"
        case .special: return "特殊日期"
        }
    }

    var isPinnedSpecial: Bool {
        self == .holiday || self == .special
    }

    static func parse(_ raw: String?, isSubscribed: Bool = false) -> CalendarBookType {
        let s = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        switch s {
        case "normal", "普通", "普通日历":
            return .normal
        case "holiday", "节假日", "节日":
            return .holiday
        case "special", "特殊", "特殊日期", "生日", "纪念日":
            return .special
        default:
            return isSubscribed ? .holiday : .normal
        }
    }
}

struct CalendarBookItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var name: String
    var color: String
    var is_default: Int
    var is_visible: Int
    var is_subscribed: Int?
    var subscription_id: String?
    var calendar_type: String?

    var effectiveCalendarType: CalendarBookType {
        CalendarBookType.parse(calendar_type, isSubscribed: (is_subscribed ?? 0) != 0)
    }

    var isPinnedSpecial: Bool {
        effectiveCalendarType.isPinnedSpecial
    }

    init(
        id: String,
        name: String,
        color: String,
        is_default: Int,
        is_visible: Int,
        is_subscribed: Int? = nil,
        subscription_id: String? = nil,
        calendar_type: String? = nil
    ) {
        self.id = id
        self.name = name
        self.color = color
        self.is_default = is_default
        self.is_visible = is_visible
        self.is_subscribed = is_subscribed
        self.subscription_id = subscription_id
        self.calendar_type = calendar_type
    }
}

struct CalendarSubscriptionItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var calendar_id: String
    var name: String
    var url: String
    var preset_key: String
    var color: String
    var enabled: Bool
    var synced_years: String
    var event_count: Int
    var last_synced_at: String?
    var last_month_end_key: String?
    var last_error: String?
    var created_at: String?
}

struct CalendarPresetItem: Codable, Identifiable, Equatable, Sendable {
    var id: String { key }
    let key: String
    let flag: String
    let region: String
    let name: String
    let defaultColor: String
    let description: String
    let url: String

    static let fallbackPresets: [CalendarPresetItem] = [
        CalendarPresetItem(key: "cn_full", flag: "🇨🇳", region: "中国大陆", name: "中国节假日·传统节日·二十四节气", defaultColor: "#EF4444", description: "融合 Apple 官方中文节庆节气与国务院法定放假（休）/ 调休补班（班）安排", url: "preset://cn_full"),
        CalendarPresetItem(key: "jp_full", flag: "🇯🇵", region: "日本", name: "日本国民祝日·传统节日·振替休日", defaultColor: "#EC4899", description: "涵盖日本全部国民の祝日、振替休日（补休）、七夕/节分/雏祭/盂兰盆/七五三/大晦日及中文注释", url: "preset://jp_full"),
        CalendarPresetItem(key: "hk_zh", flag: "🇭🇰", region: "中国香港", name: "中国香港公众假期与传统节日", defaultColor: "#8B5CF6", description: "香港公众假期、农历传统节庆与特殊纪念日", url: "https://calendars.icloud.com/holidays/hk_zh.ics"),
        CalendarPresetItem(key: "tw_zh", flag: "🇹🇼", region: "中国台湾", name: "中国台湾国定假日与民俗节日", defaultColor: "#10B981", description: "台湾地区国定休假日、传统民俗节日与节气", url: "https://calendars.icloud.com/holidays/tw_zh.ics"),
        CalendarPresetItem(key: "kr_ko", flag: "🇰🇷", region: "韩国", name: "韩国法定公休日与传统节日", defaultColor: "#3B82F6", description: "韩国法定公休日、替代公休日与传统节庆", url: "https://calendars.icloud.com/holidays/kr_ko.ics"),
        CalendarPresetItem(key: "sg_zh", flag: "🇸🇬", region: "新加坡", name: "新加坡公共假期（中文）", defaultColor: "#14B8A6", description: "新加坡法定公共假日与多元传统节日", url: "https://calendars.icloud.com/holidays/sg_zh.ics"),
        CalendarPresetItem(key: "us_en", flag: "🇺🇸", region: "美国", name: "美国联邦法定假日与特殊纪念日", defaultColor: "#2563EB", description: "US Federal Holidays & Cultural Observances", url: "https://calendars.icloud.com/holidays/us_en.ics"),
        CalendarPresetItem(key: "gb_en", flag: "🇬🇧", region: "英国", name: "英国银行假日与传统节日", defaultColor: "#F59E0B", description: "UK Bank Holidays & Traditional Observances", url: "https://calendars.icloud.com/holidays/gb_en.ics"),
    ]
}

struct CalendarEventItem: Codable, Identifiable, Equatable, Sendable {
    let id: String
    var calendar_id: String
    var title: String
    var location: String
    var notes: String
    var start_at: String
    var end_at: String
    var is_all_day: Bool
    var repeatRule: RepeatRule?
    /// Reminder minute offsets before start:
    /// - `[]` or `nil`: inherit global default preferences
    /// - `[-1]`: explicitly disabled for this event
    /// - `[10, 0]`: 10 minutes before + on-time (0 minutes)
    /// - `[15]`: 15 minutes before only
    /// - `[0]`: on-time only
    var reminders: [Int]?
    var created_at: String?
    var updated_at: String?

    enum CodingKeys: String, CodingKey {
        case id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeatRule, reminders, created_at, updated_at
    }

    init(
        id: String,
        calendar_id: String,
        title: String,
        location: String,
        notes: String,
        start_at: String,
        end_at: String,
        is_all_day: Bool,
        repeatRule: RepeatRule? = nil,
        reminders: [Int]? = nil,
        created_at: String? = nil,
        updated_at: String? = nil
    ) {
        self.id = id
        self.calendar_id = calendar_id
        self.title = title
        self.location = location
        self.notes = notes
        self.start_at = start_at
        self.end_at = end_at
        self.is_all_day = is_all_day
        self.repeatRule = repeatRule
        self.reminders = reminders
        self.created_at = created_at
        self.updated_at = updated_at
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        calendar_id = (try? c.decode(String.self, forKey: .calendar_id)) ?? "cal_default"
        title = (try? c.decode(String.self, forKey: .title)) ?? ""
        location = (try? c.decode(String.self, forKey: .location)) ?? ""
        notes = (try? c.decode(String.self, forKey: .notes)) ?? ""
        start_at = (try? c.decode(String.self, forKey: .start_at)) ?? ""
        end_at = (try? c.decode(String.self, forKey: .end_at)) ?? ""
        is_all_day = (try? c.decode(Bool.self, forKey: .is_all_day)) ?? false
        repeatRule = try? c.decode(RepeatRule.self, forKey: .repeatRule)
        if let ints = try? c.decode([Int].self, forKey: .reminders) {
            reminders = ints
        } else {
            reminders = []
        }
        created_at = try? c.decode(String.self, forKey: .created_at)
        updated_at = try? c.decode(String.self, forKey: .updated_at)
    }

    /// Resolves effective minute offsets (`>= 0`) for this event given global preferences.
    func resolvedReminderOffsets(preferences: AppPreferences?) -> [Int] {
        guard !is_all_day else { return [] }
        let prefs = preferences ?? AppPreferences()
        guard prefs.effectiveNotifyEnabled else { return [] }
        let raw = reminders ?? []
        if raw.contains(-1) {
            return []
        }
        if raw.isEmpty {
            return prefs.effectiveNotifyMode.offsets(leadMinutes: prefs.effectiveLeadMinutes)
        }
        var unique: [Int] = []
        for m in raw where m >= 0 && m <= 10080 {
            if !unique.contains(m) {
                unique.append(m)
            }
        }
        return unique.sorted(by: >)
    }
}

struct BootstrapResponse: Codable, Sendable {
    let syncSeq: UInt64?
    let server: ServerMeta
    let preferences: AppPreferences
    let folders: [FolderItem]
    let lists: [TaskListItem]
    let sections: [SectionItem]
    let tags: [TagItem]
    let tasks: [TaskItem]
    let deletedTasks: [TaskItem]?
    let calendars: [CalendarBookItem]?
    let calendarEvents: [CalendarEventItem]?
    let calendarSubscriptions: [CalendarSubscriptionItem]?
    let calendarPresets: [CalendarPresetItem]?
    let matrixViews: [MatrixViewItem]
    let countdowns: [CountdownItem]
    let stickyNotes: [StickyNoteItem]
}

struct HealthResponse: Codable, Sendable {
    let ok: Bool
    let name: String
    let version: String
    let onlineClients: Int?
    let memoryMB: Int?
}

struct VerifyKeyInfo: Codable, Sendable {
    let id: String
    let user_id: String?
    let name: String
    let key_prefix: String
    let role: String?
    let is_master: Int
}

struct VerifyResponse: Codable, Sendable {
    let ok: Bool
    let serverName: String
    let serverVersion: String
    let key: VerifyKeyInfo
    let memoryMB: Int?
}

struct DailyTrendItem: Codable, Identifiable, Sendable {
    var id: String { date }
    let date: String
    let label: String
    let completedTasks: Int
}

struct ListDistItem: Codable, Identifiable, Sendable {
    var id: String { name }
    let name: String
    let color: String
    let count: Int
}

struct StatsOverview: Codable, Sendable {
    let totalTasks: Int
    let doneTasks: Int
    let todoTasks: Int?
    let overdueTasks: Int?
    let wontdoTasks: Int
    let calendarEvents: Int?
    let completionRate: Int
    let dailyTrend: [DailyTrendItem]
    let byList: [ListDistItem]
}

struct ActivityItem: Codable, Identifiable, Sendable {
    let id: String
    let entity_type: String
    let action: String
    let summary: String
    let created_at: String
}

struct ActivitiesResponse: Codable, Sendable {
    let activities: [ActivityItem]
}

struct ParsedTaskSuggestion: Codable, Identifiable, Equatable, Sendable {
    var id: String { "\(title)-\(dueDate ?? "")-\(priority)" }
    let title: String
    let startDate: String?
    let dueDate: String?
    let isAllDay: Bool?
    let priority: Int
    let listId: String?
    let tags: [String]?
}

struct AiChatResponse: Codable, Sendable {
    let reply: String
    let suggestedTasks: [ParsedTaskSuggestion]
    let usedExternalLlm: Bool
}

struct AiTestResponse: Codable, Sendable {
    let ok: Bool
    let latencyMs: Int
    let model: String
    let sample: String
}

struct AiModelsResponse: Codable, Sendable {
    let ok: Bool
    let baseUrl: String
    let models: [String]
}

enum MainModule: String, CaseIterable, Identifiable, Sendable {
    case list, kanban, matrix, calendar, countdown, stats, ai, sticky, settings

    var id: String { rawValue }

    /// Modules shown in the sidebar "工作区" section, in order.
    static let tools: [MainModule] = [.calendar, .kanban, .matrix, .countdown, .sticky, .stats, .ai]

    var label: String {
        switch self {
        case .list: return "列表"
        case .kanban: return "看板"
        case .matrix: return "四象限"
        case .calendar: return "日历"
        case .countdown: return "倒数日"
        case .stats: return "统计"
        case .ai: return "AI 助手"
        case .sticky: return "便签"
        case .settings: return "设置"
        }
    }

    var symbol: String {
        switch self {
        case .list: return "list.bullet"
        case .kanban: return "rectangle.split.3x1"
        case .matrix: return "square.grid.2x2"
        case .calendar: return "calendar"
        case .countdown: return "hourglass"
        case .stats: return "chart.bar.xaxis"
        case .ai: return "sparkles"
        case .sticky: return "note"
        case .settings: return "gearshape"
        }
    }

    var tint: Color {
        switch self {
        case .calendar: return .red
        case .matrix: return .indigo
        case .countdown: return .teal
        case .sticky: return .yellow
        case .stats: return .purple
        case .ai: return .blue
        default: return .gray
        }
    }

    /// Task-centric modules that show the task inspector on the trailing edge.
    var usesTaskInspector: Bool {
        switch self {
        case .list, .kanban, .matrix: return true
        default: return false
        }
    }

    var showsListSidebar: Bool {
        self == .list || self == .kanban
    }
}

enum TaskScope: Hashable, Sendable {
    case today
    case tomorrow
    case next7
    case all
    case done
    case wontdo
    case trash
    case list(String)
    case tag(String)
}

enum SidebarSelection: Hashable, Sendable {
    case scope(TaskScope)
    case tool(MainModule)
}
