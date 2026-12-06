package com.laplacelist.android.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.UUID

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    encodeDefaults = true
}

@Serializable
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val serverUrl: String,
    val apiKey: String
)

@Serializable
data class ServerProfilesPayload(
    val activeProfileId: String? = null,
    val profiles: List<ServerProfile> = emptyList()
)

@Serializable
data class ServerMeta(
    val name: String = "LaPlace List Server",
    val version: String = "2.0.0",
    val syncSeq: Long? = null,
    val onlineClients: Int? = null,
    val memoryMB: Int? = null
)

@Serializable
data class MutationAckResponse(
    val id: String? = null,
    val syncSeq: Long? = null
)

@Serializable
data class WsSyncFrame(
    val type: String = "",
    val entity: String? = null,
    val action: String? = null,
    val id: String? = null,
    val seq: Long? = null
)

enum class ScheduleReminderMode(val rawValue: String, val label: String) {
    BOTH("both", "提前 + 准点双重提醒"),
    LEAD_ONLY("lead_only", "仅提前提醒"),
    ON_TIME_ONLY("ontime_only", "仅准点提醒"),
    NONE("none", "不提醒");

    fun offsets(leadMinutes: Int): List<Int> {
        val clamped = leadMinutes.coerceIn(1, 1440)
        return when (this) {
            BOTH -> listOf(clamped, 0)
            LEAD_ONLY -> listOf(clamped)
            ON_TIME_ONLY -> listOf(0)
            NONE -> emptyList()
        }
    }

    companion object {
        fun fromRaw(raw: String?): ScheduleReminderMode =
            entries.firstOrNull { it.rawValue == raw } ?: BOTH
    }
}

@Serializable
data class AppPreferences(
    val theme: String? = null,
    val accent: String? = null,
    val weekStart: Int? = null,
    val showLunar: Boolean? = null,
    val scheduleNotifyEnabled: Boolean? = null,
    val scheduleNotifyMode: String? = null,
    val scheduleLeadMinutes: Int? = null,
    val scheduleNotifySound: Boolean? = null,
    val taskNotifyEnabled: Boolean? = null
) {
    val effectiveTheme: String get() = theme ?: "system"
    val effectiveAccent: String get() = accent ?: "emerald"
    val effectiveWeekStart: Int get() = weekStart ?: 1
    val effectiveShowLunar: Boolean get() = showLunar ?: true
    val effectiveNotifyEnabled: Boolean get() = scheduleNotifyEnabled ?: true
    val effectiveNotifySound: Boolean get() = scheduleNotifySound ?: true
    val effectiveTaskNotifyEnabled: Boolean get() = taskNotifyEnabled ?: false
    val effectiveLeadMinutes: Int get() = (scheduleLeadMinutes ?: 10).coerceIn(1, 1440)
    val effectiveNotifyMode: ScheduleReminderMode get() = ScheduleReminderMode.fromRaw(scheduleNotifyMode)

    val defaultSummaryLabel: String
        get() {
            if (!effectiveNotifyEnabled) return "全局通知已关闭"
            val lead = effectiveLeadMinutes
            return when (effectiveNotifyMode) {
                ScheduleReminderMode.BOTH -> "提前 $lead 分钟 + 准点"
                ScheduleReminderMode.LEAD_ONLY -> "提前 $lead 分钟"
                ScheduleReminderMode.ON_TIME_ONLY -> "仅准点"
                ScheduleReminderMode.NONE -> "不提醒"
            }
        }
}

enum class ReasoningEffort(val rawValue: String, val label: String) {
    NONE("none", "none"),
    LOW("low", "low"),
    MEDIUM("medium", "medium"),
    HIGH("high", "high"),
    EXTRA_HIGH("xhigh", "extra high"),
    MAX("max", "max");

    companion object {
        fun fromRaw(raw: String?): ReasoningEffort =
            entries.firstOrNull { it.rawValue == raw } ?: MEDIUM
    }
}

@Serializable
data class LocalAiConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val reasoningEffort: String = "medium",
    val cachedModels: List<String> = emptyList(),
    val aiAutoCategorizeTasks: Boolean = true
) {
    val effortEnum: ReasoningEffort get() = ReasoningEffort.fromRaw(reasoningEffort)

    val isReady: Boolean
        get() {
            val u = baseUrl.trim()
            val m = model.trim()
            val k = apiKey.trim()
            val isLocal = u.lowercase().contains("localhost") || u.lowercase().contains("127.0.0.1")
            return u.isNotEmpty() && m.isNotEmpty() && (k.isNotEmpty() || isLocal)
        }
}

@Serializable
data class FolderItem(
    val id: String,
    val name: String,
    val icon: String? = null,
    val color: String? = null
)

@Serializable
data class TaskListItem(
    val id: String,
    val folder_id: String? = null,
    val name: String,
    val icon: String? = null,
    val color: String? = null,
    val kind: String = "task",
    val view_mode: String = "list"
)

@Serializable
data class SectionItem(
    val id: String,
    val list_id: String? = null,
    val name: String
)

@Serializable
data class TagItem(
    val id: String,
    val name: String,
    val color: String? = null
)

@Serializable
data class ChecklistItem(
    val id: String = "ck_${System.currentTimeMillis()}",
    val title: String,
    val done: Boolean = false
)

@Serializable
data class RepeatRule(
    val type: String = "",
    val interval: Int = 1,
    val basis: String? = null,
    val until: String? = null,
    val ebbinghausStep: Int? = null
)

enum class TaskQuadrant(
    val rawValue: String,
    val label: String,
    val priority: Int,
    val colorHex: String
) {
    Q1("q1", "重要且紧急", 5, "#E5484D"),
    Q2("q2", "重要不紧急", 3, "#F59E0B"),
    Q3("q3", "紧急不重要", 1, "#3B82F6"),
    Q4("q4", "不重要不紧急", 0, "#2E9E83");

    companion object {
        fun parse(raw: String?): TaskQuadrant? {
            val s = raw?.trim()?.lowercase() ?: return null
            if (s.isEmpty()) return null
            return when (s) {
                "q1", "1", "重要且紧急", "紧急且重要", "第一象限" -> Q1
                "q2", "2", "重要不紧急", "重要但不紧急", "第二象限" -> Q2
                "q3", "3", "紧急不重要", "紧急但不重要", "第三象限" -> Q3
                "q4", "4", "不重要不紧急", "不紧急不重要", "第四象限" -> Q4
                else -> null
            }
        }
    }
}

data class AiMissingAttributesPrompt(
    val missingGroup: Boolean,
    val missingQuadrant: Boolean,
    val message: String,
    val pendingTaskSummary: String? = null
)

enum class CalendarBookType(
    val rawValue: String,
    val label: String
) {
    NORMAL("normal", "普通日历"),
    HOLIDAY("holiday", "节假日"),
    SPECIAL("special", "特殊日期");

    companion object {
        fun parse(raw: String?): CalendarBookType? {
            val s = raw?.trim()?.lowercase() ?: return null
            if (s.isEmpty()) return null
            return when (s) {
                "normal", "default", "普通", "普通日历", "日常", "日常日历" -> NORMAL
                "holiday", "holidays", "festival", "节假日", "节日", "假期", "法定节假日" -> HOLIDAY
                "special", "anniversary", "birthday", "特殊", "特殊日期", "纪念日", "生日", "生日与纪念日" -> SPECIAL
                else -> null
            }
        }
    }
}

data class AiMissingCalendarAttributesPrompt(
    val target: String, // "event" | "calendar"
    val missingCalendar: Boolean,
    val missingCalendarType: Boolean,
    val message: String,
    val pendingSummary: String? = null
)

data class AiContextUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    val turnCount: Int = 0,
    val messageCount: Int = 0,
    val isEstimated: Boolean = false
)

@Serializable
data class TaskItem(
    val id: String,
    val list_id: String? = null,
    val section_id: String? = null,
    val parent_id: String? = null,
    val title: String,
    val content: String = "",
    val kind: String = "task",
    val status: String = "todo",
    val priority: Int = 0,
    val quadrant: String? = null,
    val is_pinned: Boolean = false,
    val start_date: String? = null,
    val due_date: String? = null,
    val is_all_day: Boolean = true,
    val reminders: List<Int> = emptyList(),
    val repeatRule: RepeatRule? = null,
    val checklist: List<ChecklistItem> = emptyList(),
    val tags: List<String> = emptyList(),
    val sort_order: Int = 0,
    val completed_at: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null
) {
    fun effectiveQuadrant(todayKey: String = DateHelper.todayKey()): TaskQuadrant {
        TaskQuadrant.parse(quadrant)?.let { return it }
        val d = DateHelper.datePart(due_date ?: start_date)
        return when {
            priority == 5 && (d.isEmpty() || d <= todayKey) -> TaskQuadrant.Q1
            (priority == 5 && d > todayKey) || priority == 3 -> TaskQuadrant.Q2
            priority == 1 -> TaskQuadrant.Q3
            else -> TaskQuadrant.Q4
        }
    }
}

@Serializable
data class FilterCondition(
    val field: String = "priority",
    val op: String = "eq",
    val value: JsonElement? = null
) {
    val stringValue: String
        get() = when (value) {
            is JsonPrimitive -> value.contentOrNull ?: ""
            else -> value?.toString() ?: ""
        }

    val intValue: Int?
        get() = stringValue.toIntOrNull()
}

@Serializable
data class FilterRules(
    val logic: String = "AND",
    val conditions: List<FilterCondition> = emptyList()
)

@Serializable
data class FilterItem(
    val id: String,
    val name: String,
    val icon: String? = null,
    val color: String? = null,
    val rules: FilterRules = FilterRules()
)

@Serializable
data class MatrixQuadrants(
    val q1: String = "重要且紧急",
    val q2: String = "重要不紧急",
    val q3: String = "紧急不重要",
    val q4: String = "不重要不紧急",
    val listIds: List<String>? = null
)

@Serializable
data class MatrixViewItem(
    val id: String,
    val name: String,
    val is_default: Int = 0,
    val quadrants: MatrixQuadrants? = null
)

@Serializable
data class CountdownItem(
    val id: String,
    val title: String,
    val target_date: String,
    val mode: String = "countdown",
    val include_start_day: Int = 0,
    val cover_gradient: String = "emerald",
    val tape_color: String = "#FDE047",
    val note: String = "",
    val show_in_calendar: Int = 1
)

@Serializable
data class StickyNoteItem(
    val id: String,
    val title: String = "桌面便签",
    val content: String = "",
    val paper_color: String = "yellow",
    val checklist: List<ChecklistItem> = emptyList()
)

@Serializable
data class CalendarBookItem(
    val id: String,
    val name: String,
    val color: String = "#3B82F6",
    val calendar_type: String? = null,
    val is_default: Int = 0,
    val is_visible: Int = 1,
    val is_subscribed: Int = 0,
    val subscription_id: String? = null
) {
    val effectiveCalendarType: CalendarBookType
        get() = CalendarBookType.parse(calendar_type)
            ?: if (is_subscribed != 0) CalendarBookType.HOLIDAY else CalendarBookType.NORMAL

    val isPinnedSpecial: Boolean
        get() = effectiveCalendarType == CalendarBookType.HOLIDAY || effectiveCalendarType == CalendarBookType.SPECIAL
}

@Serializable
data class CalendarSubscriptionItem(
    val id: String,
    val calendar_id: String = "",
    val name: String = "",
    val url: String = "",
    val preset_key: String = "",
    val color: String = "#EF4444",
    val enabled: Boolean = true,
    val synced_years: String = "",
    val event_count: Int = 0,
    val last_synced_at: String? = null,
    val last_month_end_key: String? = null,
    val last_error: String? = null,
    val created_at: String? = null
)

@Serializable
data class CalendarPresetItem(
    val key: String,
    val flag: String,
    val region: String,
    val name: String,
    val defaultColor: String,
    val description: String,
    val url: String
) {
    companion object {
        val fallbackPresets: List<CalendarPresetItem> = listOf(
            CalendarPresetItem("cn_full", "🇨🇳", "中国大陆", "中国节假日·传统节日·二十四节气", "#EF4444", "融合 Apple 官方中文节庆节气与国务院法定放假（休）/ 调休补班（班）安排", "preset://cn_full"),
            CalendarPresetItem("jp_full", "🇯🇵", "日本", "日本国民祝日·传统节日·振替休日", "#EC4899", "涵盖日本全部国民の祝日、振替休日（补休）、七夕/节分/雏祭/盂兰盆/七五三/大晦日及中文注释", "preset://jp_full"),
            CalendarPresetItem("hk_zh", "🇭🇰", "中国香港", "中国香港公众假期与传统节日", "#8B5CF6", "香港公众假期、农历传统节庆与特殊纪念日", "https://calendars.icloud.com/holidays/hk_zh.ics"),
            CalendarPresetItem("tw_zh", "🇹🇼", "中国台湾", "中国台湾国定假日与民俗节日", "#10B981", "台湾地区国定休假日、传统民俗节日与节气", "https://calendars.icloud.com/holidays/tw_zh.ics"),
            CalendarPresetItem("kr_ko", "🇰🇷", "韩国", "韩国法定公休日与传统节日", "#3B82F6", "韩国法定公休日、替代公休日与传统节庆", "https://calendars.icloud.com/holidays/kr_ko.ics"),
            CalendarPresetItem("sg_zh", "🇸🇬", "新加坡", "新加坡公共假期（中文）", "#14B8A6", "新加坡法定公共假日与多元传统节日", "https://calendars.icloud.com/holidays/sg_zh.ics"),
            CalendarPresetItem("us_en", "🇺🇸", "美国", "美国联邦法定假日与特殊纪念日", "#2563EB", "US Federal Holidays & Cultural Observances", "https://calendars.icloud.com/holidays/us_en.ics"),
            CalendarPresetItem("gb_en", "🇬🇧", "英国", "英国银行假日与传统节日", "#F59E0B", "UK Bank Holidays & Traditional Observances", "https://calendars.icloud.com/holidays/gb_en.ics")
        )
    }
}

@Serializable
data class CalendarEventItem(
    val id: String,
    val calendar_id: String = "cal_default",
    val title: String = "",
    val location: String = "",
    val notes: String = "",
    val start_at: String = "",
    val end_at: String = "",
    val is_all_day: Boolean = false,
    val repeatRule: RepeatRule? = null,
    val reminders: List<Int> = emptyList(),
    val created_at: String? = null,
    val updated_at: String? = null
) {
    /**
     * Resolves effective minute offsets (`>= 0`) for this event given global preferences.
     * - `[-1]` -> explicitly disabled
     * - `[]` -> inherit global default preferences
     * - `[10, 0]` -> 10m before + on-time
     */
    fun resolvedReminderOffsets(preferences: AppPreferences?): List<Int> {
        if (is_all_day) return emptyList()
        val prefs = preferences ?: AppPreferences()
        if (!prefs.effectiveNotifyEnabled) return emptyList()
        if (reminders.contains(-1)) return emptyList()
        if (reminders.isEmpty()) {
            return prefs.effectiveNotifyMode.offsets(prefs.effectiveLeadMinutes)
        }
        return reminders.filter { it in 0..10080 }.distinct().sortedDescending()
    }
}

@Serializable
data class BootstrapResponse(
    val syncSeq: Long? = null,
    val server: ServerMeta = ServerMeta(),
    val preferences: AppPreferences = AppPreferences(),
    val folders: List<FolderItem> = emptyList(),
    val lists: List<TaskListItem> = emptyList(),
    val sections: List<SectionItem> = emptyList(),
    val tags: List<TagItem> = emptyList(),
    val tasks: List<TaskItem> = emptyList(),
    val deletedTasks: List<TaskItem> = emptyList(),
    val calendars: List<CalendarBookItem> = emptyList(),
    val calendarEvents: List<CalendarEventItem> = emptyList(),
    val calendarSubscriptions: List<CalendarSubscriptionItem> = emptyList(),
    val calendarPresets: List<CalendarPresetItem> = emptyList(),
    val filters: List<FilterItem> = emptyList(),
    val matrixViews: List<MatrixViewItem> = emptyList(),
    val countdowns: List<CountdownItem> = emptyList(),
    val stickyNotes: List<StickyNoteItem> = emptyList()
)

@Serializable
data class HealthResponse(
    val ok: Boolean = false,
    val name: String = "",
    val version: String = "",
    val onlineClients: Int? = null,
    val memoryMB: Int? = null
)

@Serializable
data class VerifyKeyInfo(
    val id: String = "",
    val user_id: String? = null,
    val name: String = "",
    val key_prefix: String = "",
    val role: String? = null,
    val is_master: Int = 0
)

@Serializable
data class VerifyResponse(
    val ok: Boolean = false,
    val serverName: String = "",
    val serverVersion: String = "",
    val key: VerifyKeyInfo = VerifyKeyInfo(),
    val memoryMB: Int? = null
)

@Serializable
data class DailyTrendItem(
    val date: String,
    val label: String,
    val completedTasks: Int = 0
)

@Serializable
data class ListDistItem(
    val name: String,
    val color: String = "#36A185",
    val count: Int = 0
)

@Serializable
data class MedalItem(
    val id: String,
    val icon: String = "",
    val name: String,
    val desc: String = "",
    val unlocked: Boolean = false
)

@Serializable
data class StatsOverview(
    val achievementScore: Int = 0,
    val level: Int = 1,
    val levelTitle: String = "启程新手",
    val totalTasks: Int = 0,
    val doneTasks: Int = 0,
    val todoTasks: Int? = null,
    val overdueTasks: Int? = null,
    val wontdoTasks: Int = 0,
    val calendarEvents: Int? = null,
    val completionRate: Int = 0,
    val dailyTrend: List<DailyTrendItem> = emptyList(),
    val byList: List<ListDistItem> = emptyList(),
    val medals: List<MedalItem> = emptyList()
)

@Serializable
data class ActivityItem(
    val id: String,
    val entity_type: String = "",
    val action: String = "",
    val summary: String = "",
    val created_at: String = ""
)

@Serializable
data class ActivitiesResponse(
    val activities: List<ActivityItem> = emptyList()
)

@Serializable
data class SummaryGenerateResponse(
    val markdown: String = ""
)

@Serializable
data class BackupImportCounts(
    val mode: String? = null,
    val folders: Int = 0,
    val lists: Int = 0,
    val sections: Int = 0,
    val tags: Int = 0,
    val tasks: Int = 0,
    val filters: Int = 0,
    val matrixViews: Int = 0,
    val countdowns: Int = 0,
    val stickyNotes: Int = 0,
    val calendars: Int = 0,
    val calendarEvents: Int = 0,
    val calendarSubscriptions: Int = 0
)

@Serializable
data class BackupImportResponse(
    val ok: Boolean = false,
    val syncSeq: Long? = null,
    val imported: BackupImportCounts? = null
)

data class BackupImportDraft(
    val fileName: String,
    val rawJson: String,
    val exportedAt: String,
    val version: String,
    val hasPreferences: Boolean,
    val foldersCount: Int,
    val listsCount: Int,
    val sectionsCount: Int,
    val tagsCount: Int,
    val tasksCount: Int,
    val filtersCount: Int,
    val calendarsCount: Int,
    val calendarEventsCount: Int,
    val subscriptionsCount: Int,
    val countdownsCount: Int,
    val stickyNotesCount: Int
) {
    companion object {
        fun parse(rawJson: String, fileName: String): BackupImportDraft? {
            val root = runCatching { AppJson.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
            val format = (root["format"] as? JsonPrimitive)?.contentOrNull
            val knownArrays = listOf(
                "tasks", "lists", "folders", "calendarEvents", "calendars",
                "calendarSubscriptions", "tags", "filters", "countdowns", "stickyNotes"
            )
            val valid = format == "laplace-list-backup" || knownArrays.any { root[it] is JsonArray }
            if (!valid) return null

            fun countArr(vararg keys: String): Int {
                for (k in keys) {
                    val el = root[k]
                    if (el is JsonArray) return el.size
                }
                return 0
            }

            return BackupImportDraft(
                fileName = fileName,
                rawJson = rawJson,
                exportedAt = (root["exportedAt"] as? JsonPrimitive)?.contentOrNull ?: "未知时间",
                version = (root["version"] as? JsonPrimitive)?.contentOrNull ?: "1.0",
                hasPreferences = root["preferences"] is JsonObject,
                foldersCount = countArr("folders"),
                listsCount = countArr("lists"),
                sectionsCount = countArr("sections"),
                tagsCount = countArr("tags"),
                tasksCount = countArr("tasks"),
                filtersCount = countArr("filters"),
                calendarsCount = countArr("calendars"),
                calendarEventsCount = countArr("calendarEvents", "calendar_events"),
                subscriptionsCount = countArr("calendarSubscriptions", "calendar_subscriptions"),
                countdownsCount = countArr("countdowns"),
                stickyNotesCount = countArr("stickyNotes", "sticky_notes")
            )
        }
    }
}

data class McpToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject
)

data class PlannedScheduleReminder(
    val id: String,
    val entityKind: String, // "event" | "task"
    val entityId: String,
    val eventTitle: String,
    val title: String,
    val subtitle: String,
    val body: String,
    val fireAtMillis: Long,
    val offsetMinutes: Int,
    val playSound: Boolean
) {
    val signature: String
        get() = "${fireAtMillis / 1000}|$title|$subtitle|$body|${if (playSound) 1 else 0}"
}

enum class MainModule(val rawValue: String, val label: String) {
    TASKS("list", "任务"),
    CALENDAR("calendar", "日历"),
    KANBAN("kanban", "看板"),
    MATRIX("matrix", "四象限"),
    COUNTDOWN("countdown", "倒数日"),
    STICKY("sticky", "便签"),
    STATS("stats", "统计"),
    AI("ai", "AI 助手"),
    SETTINGS("settings", "设置")
}

sealed interface TaskScope {
    data object Today : TaskScope
    data object Next7 : TaskScope
    data object All : TaskScope
    data object Done : TaskScope
    data object Trash : TaskScope
    data class CustomList(val listId: String) : TaskScope
    data class Tag(val name: String) : TaskScope
    data class Filter(val filterId: String) : TaskScope
}

object EventReminderCodec {
    data class Decoded(val choice: String, val leadMinutes: Int)

    fun decode(raw: List<Int>, fallbackLead: Int): Decoded {
        val cleanFallback = fallbackLead.coerceIn(1, 1440)
        if (raw.isEmpty()) return Decoded("default", cleanFallback)
        if (raw.contains(-1)) return Decoded("none", cleanFallback)
        val hasZero = raw.contains(0)
        val lead = raw.filter { it > 0 }.maxOrNull()
        return when {
            lead != null && hasZero -> Decoded("both", lead.coerceIn(1, 1440))
            lead != null -> Decoded("lead_only", lead.coerceIn(1, 1440))
            hasZero -> Decoded("ontime_only", cleanFallback)
            else -> Decoded("default", cleanFallback)
        }
    }

    fun encode(choice: String, leadMinutes: Int): List<Int> {
        val clamped = leadMinutes.coerceIn(1, 1440)
        return when (choice) {
            "both" -> listOf(clamped, 0)
            "lead_only" -> listOf(clamped)
            "ontime_only" -> listOf(0)
            "none" -> listOf(-1)
            else -> emptyList()
        }
    }

    fun choiceOptions(defaultSummary: String): List<Pair<String, String>> = listOf(
        "default" to "跟随默认（$defaultSummary）",
        "both" to "提前 + 准点双重提醒",
        "lead_only" to "仅提前提醒",
        "ontime_only" to "仅准点提醒",
        "none" to "不提醒"
    )
}
