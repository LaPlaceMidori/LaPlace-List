use chrono::{Datelike, Duration, Local, NaiveDate, Weekday};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};

use crate::backup::{export_workspace_snapshot, import_workspace_snapshot};
use crate::db::{
    gen_id, normalize_calendar_type, normalize_quadrant, now_iso, parse_calendar_type,
    priority_for_quadrant, quadrant_for_priority, ApiError, Db,
};
use crate::subscriptions::{
    delete_subscription, fetch_remote_url, load_subscriptions_json, presets_manifest_json,
    subscribe_third_party_calendar_with_fetcher, sync_single_subscription_with_fetcher,
};
use crate::ws::WsHub;

const EBBINGHAUS: [i64; 6] = [1, 2, 4, 7, 15, 30];

#[derive(Clone, Debug, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedTask {
    pub title: String,
    pub start_date: Option<String>,
    pub due_date: Option<String>,
    pub is_all_day: bool,
    pub priority: i64,
    pub tags: Vec<String>,
    pub list_hint: Option<String>,
    pub repeat_rule: Option<Value>,
}

pub fn parse_natural_task(raw: &str) -> ParsedTask {
    let mut tokens: Vec<String> = Vec::new();
    let mut tags: Vec<String> = Vec::new();
    let mut list_hint: Option<String> = None;
    let mut priority: i64 = 0;
    let mut repeat_rule: Option<Value> = None;
    let mut target_date: Option<NaiveDate> = None;
    let mut start_time: Option<String> = None;
    let mut end_time: Option<String> = None;

    let today = Local::now().date_naive();

    for word in raw.split_whitespace() {
        if let Some(tg) = word.strip_prefix('#') {
            if !tg.is_empty() && !tags.iter().any(|x| x == tg) {
                tags.push(tg.to_string());
            }
            continue;
        }
        if let Some(lh) = word.strip_prefix('~') {
            if !lh.is_empty() {
                list_hint = Some(lh.to_string());
            }
            continue;
        }
        let low = word.to_lowercase();
        if matches!(low.as_str(), "!高" | "!紧急" | "!high" | "!3") {
            priority = 5;
            continue;
        }
        if matches!(low.as_str(), "!中" | "!medium" | "!med" | "!2") {
            priority = 3;
            continue;
        }
        if matches!(low.as_str(), "!低" | "!low" | "!1") {
            priority = 1;
            continue;
        }
        if low.contains("艾宾浩斯") || low == "ebbinghaus" {
            repeat_rule = Some(json!({"type":"ebbinghaus","interval":1,"basis":"completion","ebbinghausStep":0}));
            continue;
        }
        if matches!(low.as_str(), "每天" | "每日" | "daily") {
            repeat_rule = Some(json!({"type":"daily","interval":1,"basis":"due"}));
            continue;
        }
        if matches!(low.as_str(), "工作日" | "每个工作日" | "weekday" | "weekdays") {
            repeat_rule = Some(json!({"type":"workday","interval":1,"basis":"due"}));
            continue;
        }
        if matches!(low.as_str(), "每周" | "weekly") {
            repeat_rule = Some(json!({"type":"weekly","interval":1,"basis":"due"}));
            continue;
        }
        if matches!(low.as_str(), "每月" | "monthly") {
            repeat_rule = Some(json!({"type":"monthly","interval":1,"basis":"due"}));
            continue;
        }
        if matches!(low.as_str(), "今天" | "今日" | "today") {
            target_date = Some(today);
            continue;
        }
        if matches!(low.as_str(), "明天" | "明日" | "tomorrow") {
            target_date = Some(today + Duration::days(1));
            continue;
        }
        if word == "后天" {
            target_date = Some(today + Duration::days(2));
            continue;
        }
        if let Ok(d) = NaiveDate::parse_from_str(word, "%Y-%m-%d") {
            target_date = Some(d);
            continue;
        }
        if let Some((a, b)) = word.split_once('-').or_else(|| word.split_once('~')) {
            if is_hhmm(a) && is_hhmm(b) {
                start_time = Some(normalize_hhmm(a));
                end_time = Some(normalize_hhmm(b));
                continue;
            }
        }
        if is_hhmm(word) {
            start_time = Some(normalize_hhmm(word));
            continue;
        }
        tokens.push(word.to_string());
    }

    let mut clean_title = tokens.join(" ");
    // Inline Chinese fallback without spaces (e.g. "明天下午3点开会")
    if target_date.is_none() {
        if clean_title.contains("今天") {
            target_date = Some(today);
            clean_title = clean_title.replace("今天", "");
        } else if clean_title.contains("明天") {
            target_date = Some(today + Duration::days(1));
            clean_title = clean_title.replace("明天", "");
        } else if clean_title.contains("后天") {
            target_date = Some(today + Duration::days(2));
            clean_title = clean_title.replace("后天", "");
        }
    }

    if start_time.is_some() && target_date.is_none() {
        target_date = Some(today);
    }

    let mut start_date = None;
    let mut due_date = None;
    let mut is_all_day = true;
    if let Some(d) = target_date {
        let ds = d.format("%Y-%m-%d").to_string();
        if let (Some(st), Some(et)) = (&start_time, &end_time) {
            start_date = Some(format!("{}T{}:00", ds, st));
            due_date = Some(format!("{}T{}:00", ds, et));
            is_all_day = false;
        } else if let Some(st) = &start_time {
            let stamp = format!("{}T{}:00", ds, st);
            start_date = Some(stamp.clone());
            due_date = Some(stamp);
            is_all_day = false;
        } else {
            start_date = Some(ds.clone());
            due_date = Some(ds);
        }
    }

    let final_title = clean_title.trim().to_string();
    ParsedTask {
        title: if final_title.is_empty() { raw.trim().to_string() } else { final_title },
        start_date,
        due_date,
        is_all_day,
        priority,
        tags,
        list_hint,
        repeat_rule,
    }
}

fn is_hhmm(s: &str) -> bool {
    let Some((h, m)) = s.split_once(':') else { return false };
    matches!((h.parse::<u32>(), m.parse::<u32>()), (Ok(hh), Ok(mm)) if hh <= 23 && mm <= 59 && m.len() == 2)
}

fn normalize_hhmm(s: &str) -> String {
    let (h, m) = s.split_once(':').unwrap();
    format!("{:02}:{}", h.parse::<u32>().unwrap_or(0), m)
}

pub fn compute_next_recurrence(
    rule: &Value,
    start_date: Option<&str>,
    due_date: Option<&str>,
) -> Option<(Option<String>, Option<String>, Option<Value>)> {
    let rtype = rule.get("type")?.as_str()?;
    let interval = rule.get("interval").and_then(|v| v.as_i64()).unwrap_or(1).max(1);
    let basis = rule.get("basis").and_then(|v| v.as_str()).unwrap_or("due");

    let base_ref = due_date.or(start_date);
    let base_day = if basis == "completion" {
        Local::now().date_naive()
    } else {
        base_ref
            .and_then(|s| NaiveDate::parse_from_str(s.get(..10)?, "%Y-%m-%d").ok())
            .unwrap_or_else(|| Local::now().date_naive())
    };

    let mut next_rule = rule.clone();
    let next_day = match rtype {
        "daily" => base_day + Duration::days(interval),
        "workday" => {
            let mut d = base_day + Duration::days(1);
            while matches!(d.weekday(), Weekday::Sat | Weekday::Sun) {
                d += Duration::days(1);
            }
            d
        }
        "weekly" => base_day + Duration::days(7 * interval),
        "monthly" => {
            let total_m = base_day.year() * 12 + (base_day.month() as i32 - 1) + interval as i32;
            let ny = total_m / 12;
            let nm = (total_m % 12 + 1) as u32;
            let last_day = last_day_of_month(ny, nm);
            NaiveDate::from_ymd_opt(ny, nm, base_day.day().min(last_day))?
        }
        "yearly" => NaiveDate::from_ymd_opt(base_day.year() + interval as i32, base_day.month(), base_day.day().min(28))?,
        "lunar_yearly" => base_day + Duration::days(354 * interval),
        "ebbinghaus" => {
            let step = rule.get("ebbinghausStep").and_then(|v| v.as_u64()).unwrap_or(0) as usize;
            if step >= EBBINGHAUS.len() {
                return None;
            }
            if let Some(obj) = next_rule.as_object_mut() {
                obj.insert("ebbinghausStep".to_string(), json!(step + 1));
            }
            base_day + Duration::days(EBBINGHAUS[step])
        }
        _ => base_day + Duration::days(1),
    };

    if let Some(until_str) = rule.get("until").and_then(|v| v.as_str()).filter(|s| s.len() >= 10) {
        if let Ok(until_day) = NaiveDate::parse_from_str(&until_str[..10], "%Y-%m-%d") {
            if next_day > until_day {
                return None;
            }
        }
    }

    let fmt = |orig: Option<&str>, d: NaiveDate| -> String {
        let ds = d.format("%Y-%m-%d").to_string();
        if let Some(o) = orig {
            if let Some((_, t)) = o.split_once('T') {
                return format!("{}T{}", ds, t);
            }
        }
        ds
    };

    let next_due = Some(fmt(due_date.or(start_date), next_day));
    let next_start = if start_date.is_some() {
        Some(fmt(start_date, next_day))
    } else {
        None
    };

    Some((next_start, next_due, Some(next_rule)))
}

fn last_day_of_month(year: i32, month: u32) -> u32 {
    let next_m = if month == 12 {
        NaiveDate::from_ymd_opt(year + 1, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(year, month + 1, 1)
    };
    (next_m.unwrap() - Duration::days(1)).day()
}

pub fn compute_overview_stats(conn: &Connection, user_id: &str) -> Value {
    let today_str = Local::now().format("%Y-%m-%d").to_string();
    let total_tasks: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status!='deleted'",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let done_tasks: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='done'",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let todo_tasks: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='todo'",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let wontdo_tasks: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='wontdo'",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let overdue_tasks: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='todo' AND substr(COALESCE(due_date, start_date, ''), 1, 10) != '' AND substr(COALESCE(due_date, start_date, ''), 1, 10) < ?2",
            params![user_id, today_str],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let calendar_events: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM calendar_events WHERE user_id=?1 AND is_deleted=0",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let total_lists: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM lists WHERE user_id=?1 AND kind='task' AND is_archived=0",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(1);

    let score = done_tasks * 50 + calendar_events * 20;
    let level = score / 500 + 1;
    let titles = ["启程新手", "条理清晰", "时间规划师", "执行先锋", "拉普拉斯智者", "效率大师"];
    let level_title = titles[((level - 1) as usize).min(titles.len() - 1)];

    let done_dates: Vec<String> = conn
        .prepare("SELECT completed_at FROM tasks WHERE user_id=?1 AND status='done' AND completed_at IS NOT NULL")
        .and_then(|mut stmt| Ok(stmt.query_map(params![user_id], |r| r.get(0))?.flatten().collect()))
        .unwrap_or_default();

    let today = Local::now().date_naive();
    let mut daily_trend = Vec::new();
    for i in (0..7).rev() {
        let d = today - Duration::days(i);
        let key = d.format("%Y-%m-%d").to_string();
        let wlabel = match d.weekday() {
            Weekday::Mon => "周一",
            Weekday::Tue => "周二",
            Weekday::Wed => "周三",
            Weekday::Thu => "周四",
            Weekday::Fri => "周五",
            Weekday::Sat => "周六",
            Weekday::Sun => "周日",
        };
        let dcnt = done_dates.iter().filter(|s| s.starts_with(&key)).count() as i64;
        daily_trend.push(json!({"date": key, "label": wlabel, "completedTasks": dcnt}));
    }

    let mut by_list: Vec<Value> = conn
        .prepare("SELECT l.name, COALESCE(l.color, '#36A185'), COUNT(t.id) FROM lists l LEFT JOIN tasks t ON t.list_id=l.id AND t.user_id=l.user_id AND t.kind='task' AND t.status!='deleted' WHERE l.user_id=?1 AND l.kind='task' AND l.is_archived=0 AND l.is_inbox=0 GROUP BY l.id ORDER BY COUNT(t.id) DESC")
        .and_then(|mut stmt| {
            let mapped = stmt.query_map(params![user_id], |r| {
                Ok(json!({
                    "name": r.get::<_, String>(0)?,
                    "color": r.get::<_, String>(1)?,
                    "count": r.get::<_, i64>(2)?
                }))
            })?;
            Ok(mapped.flatten().collect())
        })
        .unwrap_or_default();
    let unassigned_cnt: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status!='deleted' AND list_id IS NULL",
            params![user_id],
            |r| r.get(0),
        )
        .unwrap_or(0);
    if unassigned_cnt > 0 {
        by_list.push(json!({"name": "未归属清单", "color": "#64748B", "count": unassigned_cnt}));
    }

    let completion_rate = if total_tasks > 0 { ((done_tasks as f64 / total_tasks as f64) * 100.0).round() as i64 } else { 0 };

    json!({
        "achievementScore": score,
        "level": level,
        "levelTitle": level_title,
        "totalTasks": total_tasks,
        "doneTasks": done_tasks,
        "todoTasks": todo_tasks,
        "overdueTasks": overdue_tasks,
        "wontdoTasks": wontdo_tasks,
        "calendarEvents": calendar_events,
        "completionRate": completion_rate,
        "dailyTrend": daily_trend,
        "byList": by_list,
        "medals": [
            {"id":"m1","icon":"leaf.fill","name":"初见雏形","desc":"完成首个待办任务","unlocked": done_tasks >= 1},
            {"id":"m2","icon":"calendar.badge.checkmark","name":"井井有条","desc":"规划首个日历日程","unlocked": calendar_events >= 1},
            {"id":"m3","icon":"folder.fill","name":"分类达人","desc":"建立 3 个以上任务清单","unlocked": total_lists >= 3},
            {"id":"m4","icon":"checkmark.seal.fill","name":"稳步推进","desc":"累计完成 10 项任务","unlocked": done_tasks >= 10},
            {"id":"m5","icon":"diamond.fill","name":"百炼成钢","desc":"累计完成 50 项任务","unlocked": done_tasks >= 50},
            {"id":"m6","icon":"bolt.fill","name":"效率大师","desc":"累计完成 200 项任务","unlocked": done_tasks >= 200}
        ]
    })
}

pub fn mcp_tools_manifest() -> Vec<Value> {
    vec![
        json!({
            "name": "get_workspace_overview",
            "description": "获取 LaPlace List 当前完整工作区概览：今日日期、所有清单与看板分组、日历本、标签、自定义过滤器、待办/逾期/回收站/日程数量统计、倒数日与桌面便签。",
            "inputSchema": {
                "type": "object",
                "properties": {}
            }
        }),
        json!({
            "name": "query_tasks",
            "description": "按条件精确检索 LaPlace List 中的待办任务（返回 task_id、标题、备注、日期、优先级、清单、标签、子任务等）。在修改或删除任务前若不确定 task_id，请先调用此工具。",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "status": {"type": "string", "enum": ["todo", "done", "wontdo", "deleted", "all"], "description": "默认 todo"},
                    "list_id": {"type": "string", "description": "按清单 ID 过滤"},
                    "tag": {"type": "string", "description": "按标签名过滤（不含 #）"},
                    "search": {"type": "string", "description": "标题或正文关键词"},
                    "due_before": {"type": "string", "description": "截止日期早于或等于 YYYY-MM-DD（可用于查逾期或今日任务）"},
                    "due_after": {"type": "string", "description": "截止日期晚于或等于 YYYY-MM-DD"},
                    "priority_min": {"type": "integer", "description": "最低优先级（0/1/3/5）"},
                    "quadrant": {"type": "string", "enum": ["q1", "q2", "q3", "q4"], "description": "按四象限过滤：q1=重要且紧急、q2=重要不紧急、q3=紧急不重要、q4=不重要不紧急"},
                    "limit": {"type": "integer", "description": "最大返回条数，默认 50"}
                }
            }
        }),
        json!({
            "name": "create_tasks",
            "description": "在 LaPlace List 中批量新建待办事项（仅限需要勾选完成的行动任务）。重要边界：若用户要安排每日作息时间表、日历日程、会议、课程或固定时间段行程，严禁调用本工具，必须改用 manage_calendar 写入独立日历！",
            "inputSchema": {
                "type": "object",
                "required": ["tasks"],
                "properties": {
                    "tasks": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "required": ["title"],
                            "properties": {
                                "title": {"type": "string", "description": "任务标题"},
                                "content": {"type": "string", "description": "备注说明（支持 Markdown）"},
                                "list_id": {"type": "string", "description": "所属任务分组（清单）ID，添加任务时应指定具体分组 ID"},
                                "section_id": {"type": "string", "description": "所属看板分组 ID（可选）"},
                                "due_date": {"type": "string", "description": "截止日期 YYYY-MM-DD 或 YYYY-MM-DDTHH:mm:00"},
                                "start_date": {"type": "string", "description": "开始日期 YYYY-MM-DD 或 YYYY-MM-DDTHH:mm:00"},
                                "priority": {"type": "integer", "enum": [0, 1, 3, 5], "description": "优先级：0无、1低、3中、5高（若传 quadrant 可自动同步）"},
                                "quadrant": {"type": "string", "enum": ["q1", "q2", "q3", "q4"], "description": "四象限紧急重要程度：q1=重要且紧急、q2=重要不紧急、q3=紧急不重要、q4=不重要不紧急（添加任务时必须明确指定）"},
                                "is_pinned": {"type": "boolean"},
                                "tags": {"type": "array", "items": {"type": "string"}},
                                "subtasks": {"type": "array", "items": {"type": "string"}, "description": "子任务检查项标题数组"},
                                "repeat_type": {"type": "string", "enum": ["daily", "workday", "weekly", "monthly", "yearly", "lunar_yearly", "ebbinghaus"]}
                            }
                        }
                    }
                }
            }
        }),
        json!({
            "name": "update_tasks",
            "description": "批量修改已有任务的状态（todo/done/wontdo）、日期排期、优先级、所属清单/分组、置顶、标签、子任务或标题备注。",
            "inputSchema": {
                "type": "object",
                "required": ["updates"],
                "properties": {
                    "updates": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "required": ["task_id"],
                            "properties": {
                                "task_id": {"type": "string"},
                                "title": {"type": "string"},
                                "content": {"type": "string"},
                                "status": {"type": "string", "enum": ["todo", "done", "wontdo"]},
                                "priority": {"type": "integer", "enum": [0, 1, 3, 5]},
                                "quadrant": {"type": "string", "enum": ["q1", "q2", "q3", "q4"], "description": "四象限：q1=重要且紧急、q2=重要不紧急、q3=紧急不重要、q4=不重要不紧急"},
                                "list_id": {"type": "string"},
                                "section_id": {"type": "string", "description": "传空字符串可移出分组"},
                                "due_date": {"type": "string", "description": "传空字符串可清除排期日期"},
                                "start_date": {"type": "string"},
                                "is_pinned": {"type": "boolean"},
                                "tags": {"type": "array", "items": {"type": "string"}},
                                "subtasks": {"type": "array", "items": {"type": "string"}},
                                "repeat_type": {"type": "string", "description": "daily/workday/weekly/monthly/yearly/lunar_yearly/ebbinghaus，传 none 清除重复"}
                            }
                        }
                    }
                }
            }
        }),
        json!({
            "name": "manage_trash",
            "description": "操作垃圾桶与任务删除：移入垃圾桶（soft_delete）、从垃圾桶恢复（restore）、彻底永久删除（permanent_delete）或一键清空垃圾桶（empty_trash）。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["soft_delete", "restore", "permanent_delete", "empty_trash"]},
                    "task_ids": {"type": "array", "items": {"type": "string"}}
                }
            }
        }),
        json!({
            "name": "manage_lists_and_sections",
            "description": "管理清单与看板分组：创建清单（支持同时建立多个看板分组）、修改清单名称/视图模式（list/kanban）/颜色、删除清单、增删看板分组。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["create_list", "update_list", "delete_list", "create_section", "delete_section"]},
                    "list_id": {"type": "string"},
                    "section_id": {"type": "string"},
                    "name": {"type": "string"},
                    "kind": {"type": "string", "enum": ["task", "note"]},
                    "view_mode": {"type": "string", "enum": ["list", "kanban"]},
                    "color": {"type": "string", "description": "十六进制颜色，如 #2E9E83 / #3B82F6 / #F59E0B / #E5484D"},
                    "sections": {"type": "array", "items": {"type": "string"}, "description": "create_list 时可选附带创建的看板分组名称列表"}
                }
            }
        }),
        json!({
            "name": "manage_tags_and_filters",
            "description": "管理标签（tags）与自定义过滤器（filters）：创建、重命名/改色、删除标签或过滤规则。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["create_tag", "update_tag", "delete_tag", "create_filter", "delete_filter"]},
                    "id": {"type": "string", "description": "update/delete 时传入 tag_id 或 filter_id"},
                    "name": {"type": "string"},
                    "color": {"type": "string"},
                    "logic": {"type": "string", "enum": ["AND", "OR"]},
                    "conditions": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "field": {"type": "string", "enum": ["priority", "tag", "list_id", "status"]},
                                "op": {"type": "string", "enum": ["eq", "gte"]},
                                "value": {}
                            }
                        }
                    }
                }
            }
        }),
        json!({
            "name": "manage_calendar",
            "description": "管理独立的「日历与每日日程」及「第三方国家节假日/传统节日订阅导入」（与待办事项 tasks 完全分离）：支持单条或批量创建日程（create_event / create_events）、查询日程、修改日程（含单日程独立提醒）、删除日程、新建/修改/删除日历本（含日历属性 normal/holiday/special），以及一键导入中国/日本等国家传统节日与法定休班日历或第三方 .ics 链接（list_presets / subscribe_calendar / sync_subscription / unsubscribe_calendar，服务端自动月底更新当年、12月31日预拉次年、1月1日清理去年）。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["query_events", "create_event", "create_events", "update_event", "delete_event", "delete_events", "create_calendar", "update_calendar", "delete_calendar", "list_presets", "subscribe_calendar", "sync_subscription", "unsubscribe_calendar"]},
                    "calendar_type": {"type": "string", "enum": ["normal", "holiday", "special"], "description": "日历属性类型：normal=普通日历（日常日程，显示在普通列表）、holiday=节假日日历（置顶特殊日期横幅）、special=特殊日期日历（生日/纪念日等，置顶特殊日期横幅）"},
                    "is_visible": {"type": "boolean", "description": "update_calendar 时设置日历本是否可见"},
                    "preset_key": {"type": "string", "enum": ["cn_full", "jp_full", "hk_zh", "tw_zh", "kr_ko", "sg_zh", "us_en", "gb_en"], "description": "subscribe_calendar 时可选的内置国家/地区节假日预设键（cn_full=中国大陆传统节日+节气+法定休班，jp_full=日本国民祝日+传统年中行事+振替休日）"},
                    "url": {"type": "string", "description": "subscribe_calendar 时自定义第三方 .ics 或 webcal:// 订阅链接（未填 preset_key 时使用）"},
                    "subscription_id": {"type": "string", "description": "sync_subscription 或 unsubscribe_calendar 时的订阅 ID"},
                    "events": {
                        "type": "array",
                        "description": "批量创建日程时传入的数组（create_events）",
                        "items": {
                            "type": "object",
                            "required": ["title", "start_at"],
                            "properties": {
                                "title": {"type": "string"},
                                "calendar_id": {"type": "string"},
                                "start_at": {"type": "string", "description": "YYYY-MM-DD 或 YYYY-MM-DDTHH:MM:SS"},
                                "end_at": {"type": "string", "description": "YYYY-MM-DD 或 YYYY-MM-DDTHH:MM:SS"},
                                "is_all_day": {"type": "boolean"},
                                "location": {"type": "string"},
                                "notes": {"type": "string"},
                                "repeat_type": {"type": "string", "enum": ["none", "daily", "workday", "weekly", "monthly", "yearly"]},
                                "repeat_until": {"type": "string", "description": "重复截止日期 YYYY-MM-DD（可选，不填则一直重复）"},
                                "reminder_mode": {"type": "string", "enum": ["default", "both", "lead_only", "ontime_only", "none"], "description": "单日程通知提醒模式：default=跟随全局默认，both=提前+准点双重提醒，lead_only=仅提前提醒，ontime_only=仅准点提醒，none=此日程不提醒"},
                                "lead_minutes": {"type": "integer", "description": "提前提醒分钟数（1-1440，配合 both 或 lead_only 使用）"},
                                "reminders": {"type": "array", "items": {"type": "integer"}, "description": "可选底层分钟偏移数组，如 [10, 0] 表示提前10分钟+准点，[0] 仅准点，[-1] 不提醒，[] 跟随全局默认"}
                            }
                        }
                    },
                    "event_id": {"type": "string"},
                    "event_ids": {"type": "array", "items": {"type": "string"}, "description": "delete_events 批量删除日程 ID 列表"},
                    "calendar_id": {"type": "string", "description": "所属日历本 ID，默认 cal_default"},
                    "title": {"type": "string", "description": "日程标题（或 create_calendar / update_calendar 时的日历本名称）"},
                    "name": {"type": "string", "description": "create_calendar / update_calendar 时的日历本名称（与 title 等价）"},
                    "location": {"type": "string", "description": "日程地点"},
                    "notes": {"type": "string", "description": "日程备注"},
                    "start_at": {"type": "string", "description": "开始时间：全天 YYYY-MM-DD，定时 YYYY-MM-DDTHH:MM:SS"},
                    "end_at": {"type": "string", "description": "结束时间：全天 YYYY-MM-DD，定时 YYYY-MM-DDTHH:MM:SS"},
                    "is_all_day": {"type": "boolean"},
                    "repeat_type": {"type": "string", "enum": ["none", "daily", "workday", "weekly", "monthly", "yearly"]},
                    "repeat_until": {"type": "string", "description": "重复截止日期 YYYY-MM-DD（可选，传空字符串清除截止日期）"},
                    "reminder_mode": {"type": "string", "enum": ["default", "both", "lead_only", "ontime_only", "none"], "description": "单日程通知提醒模式：default=跟随全局默认，both=提前+准点双重提醒，lead_only=仅提前提醒，ontime_only=仅准点提醒，none=此日程不提醒"},
                    "lead_minutes": {"type": "integer", "description": "提前提醒分钟数（1-1440）"},
                    "reminders": {"type": "array", "items": {"type": "integer"}, "description": "可选底层分钟偏移数组，如 [15, 0]"},
                    "color": {"type": "string", "description": "create_calendar / update_calendar 日历本颜色，如 #3B82F6"},
                    "date_from": {"type": "string", "description": "query_events 起始日期 YYYY-MM-DD"},
                    "date_to": {"type": "string", "description": "query_events 结束日期 YYYY-MM-DD"},
                    "search": {"type": "string"}
                }
            }
        }),
        json!({
            "name": "manage_preferences",
            "description": "读取或修改全局偏好与系统通知提醒规则：包括全局日程按时提醒开关（scheduleNotifyEnabled）、全局默认提醒方式（scheduleNotifyMode：both=提前+准点双重、lead_only=仅提前、ontime_only=仅准点、none=默认不提醒）、全局默认提前分钟数（scheduleLeadMinutes，1-1440）、提示音开关（scheduleNotifySound）、待办任务定时提醒开关（taskNotifyEnabled），以及外观主题、强调色、每周起始日与农历显示。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["get", "update"]},
                    "scheduleNotifyEnabled": {"type": "boolean", "description": "全局开启或关闭日程系统通知"},
                    "scheduleNotifyMode": {"type": "string", "enum": ["both", "lead_only", "ontime_only", "none"], "description": "both=提前X分钟+准点双重提醒，lead_only=仅提前X分钟提醒，ontime_only=仅准点提醒，none=默认不提醒"},
                    "scheduleLeadMinutes": {"type": "integer", "description": "全局默认提前提醒分钟数（1-1440，如 5、10、15、30）"},
                    "scheduleNotifySound": {"type": "boolean", "description": "是否播放系统提醒提示音"},
                    "taskNotifyEnabled": {"type": "boolean", "description": "是否同时对设定了具体时间的待办任务发送提醒"},
                    "theme": {"type": "string", "enum": ["system", "light", "dark"]},
                    "accent": {"type": "string", "enum": ["emerald", "blue", "amber", "violet", "graphite"]},
                    "weekStart": {"type": "integer", "enum": [0, 1], "description": "1=周一，0=周日"},
                    "showLunar": {"type": "boolean"}
                }
            }
        }),
        json!({
            "name": "manage_countdowns",
            "description": "管理倒数日与正数纪念日：创建、修改或删除倒数日。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["create", "update", "delete"]},
                    "countdown_id": {"type": "string"},
                    "title": {"type": "string"},
                    "target_date": {"type": "string", "description": "YYYY-MM-DD"},
                    "mode": {"type": "string", "enum": ["countdown", "countup"]},
                    "include_start_day": {"type": "boolean"},
                    "cover_gradient": {"type": "string", "enum": ["emerald", "amber", "blue", "pink"]},
                    "note": {"type": "string"}
                }
            }
        }),
        json!({
            "name": "manage_sticky_and_stats",
            "description": "管理桌面便签（创建/更新/删除便签）以及获取任务与日程效率统计概览。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["create_sticky", "update_sticky", "delete_sticky", "get_stats"]},
                    "sticky_id": {"type": "string"},
                    "title": {"type": "string"},
                    "content": {"type": "string"},
                    "paper_color": {"type": "string", "enum": ["yellow", "green", "blue", "purple", "pink"]},
                    "checklist": {"type": "array", "items": {"type": "string"}}
                }
            }
        }),
        json!({
            "name": "manage_backup",
            "description": "跨服务端数据迁移与全量备份导出/导入：export_snapshot 可导出当前服务端完整工作区快照 JSON（包含清单、分组、待办、标签、过滤器、四象限、日历本、日程、第三方节假日订阅、倒数日、桌面便签与偏好设置，不含密钥）；import_snapshot 可将备份快照原子导入目标服务端，支持 merge（智能合并，保留现有并去重）和 replace（完全覆盖，仅保留访问密钥）。",
            "inputSchema": {
                "type": "object",
                "required": ["action"],
                "properties": {
                    "action": {"type": "string", "enum": ["export_snapshot", "import_snapshot"]},
                    "mode": {"type": "string", "enum": ["merge", "replace"], "description": "import_snapshot 模式：merge=智能合并（默认），replace=清空目标服务端后完全恢复"},
                    "backup": {"type": "object", "description": "import_snapshot 时传入由 export_snapshot 或客户端导出的完整 JSON 对象"}
                }
            }
        }),
    ]
}

pub fn handle_mcp_rpc(db: &Db, ws: &WsHub, user_id: &str, rpc: &Value) -> Value {
    let id = rpc.get("id").cloned().unwrap_or(Value::Null);
    let method = rpc.get("method").and_then(|v| v.as_str()).unwrap_or("");

    if method == "initialize" {
        return json!({
            "jsonrpc": "2.0",
            "id": id,
            "result": {
                "protocolVersion": "2024-11-05",
                "capabilities": {"tools": {"listChanged": false}},
                "serverInfo": {"name": "laplace-list-mcp", "version": "2.0.0"},
                "instructions": "LaPlace List 官方服务端 MCP 接口，提供对当前账户待办事项、清单、看板分组、标签、过滤器、回收站、独立日历日程、倒数日与桌面便签的完整隔离读写控制。"
            }
        });
    }

    if method == "notifications/initialized" || method == "ping" {
        return json!({"jsonrpc": "2.0", "id": id, "result": {}});
    }

    if method == "tools/list" {
        return json!({
            "jsonrpc": "2.0",
            "id": id,
            "result": {"tools": mcp_tools_manifest()}
        });
    }

    if method == "tools/call" {
        let name = rpc.pointer("/params/name").and_then(|v| v.as_str()).unwrap_or("");
        let args = rpc.pointer("/params/arguments").cloned().unwrap_or(json!({}));

        match execute_mcp_tool(db, ws, user_id, name, &args) {
            Ok(out) => {
                return json!({
                    "jsonrpc": "2.0",
                    "id": id,
                    "result": {
                        "content": [{"type": "text", "text": out.to_string()}],
                        "isError": false
                    }
                });
            }
            Err(err_msg) => {
                return json!({
                    "jsonrpc": "2.0",
                    "id": id,
                    "result": {
                        "content": [{"type": "text", "text": json!({"ok": false, "error": err_msg}).to_string()}],
                        "isError": true
                    }
                });
            }
        }
    }

    json!({"jsonrpc": "2.0", "id": id, "error": {"code": -32601, "message": format!("Method not found: {}", method)}})
}

fn resolve_mcp_event_reminders(item: &Value, fallback_lead: i64) -> Option<String> {
    if let Some(arr) = item.get("reminders").and_then(|v| v.as_array()) {
        let mut clean: Vec<i64> = Vec::new();
        for x in arr.iter().filter_map(|v| v.as_i64()) {
            if x == -1 {
                return Some("[-1]".to_string());
            }
            if (0..=10080).contains(&x) && !clean.contains(&x) {
                clean.push(x);
            }
        }
        clean.sort_by(|a, b| b.cmp(a));
        return Some(json!(clean).to_string());
    }
    let lead = item
        .get("lead_minutes")
        .and_then(|v| v.as_i64())
        .unwrap_or(fallback_lead)
        .clamp(1, 1440);
    if let Some(mode) = item.get("reminder_mode").and_then(|v| v.as_str()) {
        return match mode {
            "default" | "" => Some("[]".to_string()),
            "both" => Some(json!([lead, 0]).to_string()),
            "lead_only" => Some(json!([lead]).to_string()),
            "ontime_only" => Some("[0]".to_string()),
            "none" => Some("[-1]".to_string()),
            _ => None,
        };
    }
    if item.get("lead_minutes").and_then(|v| v.as_i64()).is_some() {
        return Some(json!([lead, 0]).to_string());
    }
    None
}

fn execute_mcp_tool(db: &Db, ws: &WsHub, user_id: &str, name: &str, args: &Value) -> Result<Value, String> {
    let ts = now_iso();
    let today = Local::now().format("%Y-%m-%d").to_string();

    match name {
        "get_workspace_overview" => {
            let (out, seq) = db
                .read(|tx| {
                    let sections: Vec<(String, Option<String>, String)> = tx
                        .prepare("SELECT id, list_id, name FROM sections WHERE user_id=?1 ORDER BY sort_order ASC")?
                        .query_map(params![user_id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
                        .flatten()
                        .collect();

                    let lists: Vec<Value> = tx
                        .prepare("SELECT id, name, kind, view_mode, COALESCE(color,'#2E9E83') FROM lists WHERE user_id=?1 AND is_archived=0 AND is_inbox=0 ORDER BY sort_order ASC")?
                        .query_map(params![user_id], |r| {
                            let lid: String = r.get(0)?;
                            let secs: Vec<Value> = sections
                                .iter()
                                .filter(|s| s.1.as_deref() == Some(lid.as_str()))
                                .map(|s| json!({"id": s.0, "name": s.2}))
                                .collect();
                            Ok(json!({
                                "id": lid,
                                "name": r.get::<_, String>(1)?,
                                "kind": r.get::<_, String>(2)?,
                                "view_mode": r.get::<_, String>(3)?,
                                "color": r.get::<_, String>(4)?,
                                "sections": secs
                            }))
                        })?
                        .flatten()
                        .collect();

                    let tags: Vec<Value> = tx
                        .prepare("SELECT id, name, COALESCE(color,'#2E9E83') FROM tags WHERE user_id=?1 ORDER BY name ASC")?
                        .query_map(params![user_id], |r| {
                            Ok(json!({
                                "id": r.get::<_, String>(0)?,
                                "name": r.get::<_, String>(1)?,
                                "color": r.get::<_, String>(2)?
                            }))
                        })?
                        .flatten()
                        .collect();

                    let filters: Vec<Value> = tx
                        .prepare("SELECT id, name, rules_json FROM filters WHERE user_id=?1 ORDER BY sort_order ASC")?
                        .query_map(params![user_id], |r| {
                            let rules: Value = serde_json::from_str(&r.get::<_, String>(2)?).unwrap_or(json!({}));
                            Ok(json!({"id": r.get::<_, String>(0)?, "name": r.get::<_, String>(1)?, "rules": rules}))
                        })?
                        .flatten()
                        .collect();

                    let todo_count: i64 = tx
                        .query_row(
                            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='todo'",
                            params![user_id],
                            |r| r.get(0),
                        )
                        .unwrap_or(0);
                    let overdue_count: i64 = tx
                        .query_row(
                            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='todo' AND substr(COALESCE(due_date, start_date, ''), 1, 10) != '' AND substr(COALESCE(due_date, start_date, ''), 1, 10) < ?2",
                            params![user_id, today],
                            |r| r.get(0),
                        )
                        .unwrap_or(0);
                    let done_count: i64 = tx
                        .query_row(
                            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='done'",
                            params![user_id],
                            |r| r.get(0),
                        )
                        .unwrap_or(0);
                    let trash_count: i64 = tx
                        .query_row(
                            "SELECT COUNT(*) FROM tasks WHERE user_id=?1 AND kind='task' AND status='deleted'",
                            params![user_id],
                            |r| r.get(0),
                        )
                        .unwrap_or(0);

                    let countdowns: Vec<Value> = tx
                        .prepare("SELECT id, title, target_date, mode FROM countdowns WHERE user_id=?1 ORDER BY target_date ASC")?
                        .query_map(params![user_id], |r| {
                            Ok(json!({
                                "id": r.get::<_, String>(0)?,
                                "title": r.get::<_, String>(1)?,
                                "target_date": r.get::<_, String>(2)?,
                                "mode": r.get::<_, String>(3)?
                            }))
                        })?
                        .flatten()
                        .collect();

                    let sticky_notes: Vec<Value> = tx
                        .prepare("SELECT id, title, paper_color FROM sticky_notes WHERE user_id=?1 ORDER BY created_at DESC")?
                        .query_map(params![user_id], |r| {
                            Ok(json!({
                                "id": r.get::<_, String>(0)?,
                                "title": r.get::<_, String>(1)?,
                                "paper_color": r.get::<_, String>(2)?
                            }))
                        })?
                        .flatten()
                        .collect();

                    let calendars: Vec<Value> = tx
                        .prepare("SELECT id, name, color, is_default, is_visible, COALESCE(is_subscribed, 0), COALESCE(NULLIF(calendar_type, ''), CASE WHEN COALESCE(is_subscribed, 0) = 1 THEN 'holiday' ELSE 'normal' END) FROM calendars WHERE user_id=?1 ORDER BY is_default DESC, sort_order ASC")?
                        .query_map(params![user_id], |r| {
                            let is_sub = r.get::<_, i64>(5)?;
                            let raw_type = r.get::<_, Option<String>>(6)?;
                            let cal_type = normalize_calendar_type(raw_type.as_deref(), is_sub != 0);
                            Ok(json!({
                                "id": r.get::<_, String>(0)?,
                                "name": r.get::<_, String>(1)?,
                                "color": r.get::<_, String>(2)?,
                                "calendar_type": cal_type,
                                "is_default": r.get::<_, i64>(3)? == 1,
                                "is_visible": r.get::<_, i64>(4)? != 0,
                                "is_subscribed": is_sub != 0
                            }))
                        })?
                        .flatten()
                        .collect();
                    let event_count: i64 = tx
                        .query_row(
                            "SELECT COUNT(*) FROM calendar_events WHERE user_id=?1 AND is_deleted=0",
                            params![user_id],
                            |r| r.get(0),
                        )
                        .unwrap_or(0);
                    let prefs = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));
                    let cal_subs = load_subscriptions_json(tx, user_id)?;

                    Ok((
                        todo_count,
                        overdue_count,
                        done_count,
                        trash_count,
                        event_count,
                        lists,
                        calendars,
                        cal_subs,
                        tags,
                        filters,
                        countdowns,
                        sticky_notes,
                        prefs,
                    ))
                })
                .map_err(|e| e.message())?;

            let (
                todo_count,
                overdue_count,
                done_count,
                trash_count,
                event_count,
                lists,
                calendars,
                cal_subs,
                tags,
                filters,
                countdowns,
                sticky_notes,
                prefs,
            ) = out;

            Ok(json!({
                "ok": true,
                "syncSeq": seq,
                "summary": "读取了工作区概览",
                "today": today,
                "preferences": prefs,
                "counts": {"todo": todo_count, "overdue": overdue_count, "done": done_count, "trash": trash_count, "calendarEvents": event_count},
                "lists": lists,
                "calendars": calendars,
                "calendarSubscriptions": cal_subs,
                "tags": tags,
                "filters": filters,
                "countdowns": countdowns,
                "stickyNotes": sticky_notes
            }))
        }

        "query_tasks" => {
            let kind = "task";
            let status = args.get("status").and_then(|v| v.as_str()).unwrap_or("todo");
            let list_id = args.get("list_id").and_then(|v| v.as_str()).unwrap_or("");
            let tag = args.get("tag").and_then(|v| v.as_str()).unwrap_or("").trim_start_matches('#');
            let search = args.get("search").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();
            let due_before = args.get("due_before").and_then(|v| v.as_str()).unwrap_or("");
            let due_after = args.get("due_after").and_then(|v| v.as_str()).unwrap_or("");
            let prio_min = args.get("priority_min").and_then(|v| v.as_i64()).unwrap_or(0);
            let filter_quad = normalize_quadrant(args.get("quadrant").and_then(|v| v.as_str()));
            let limit = args.get("limit").and_then(|v| v.as_u64()).map(|n| n as usize).unwrap_or(50).min(200);

            let (matched, seq) = db
                .read(|tx| {
                    let mut stmt = tx.prepare(
                        "SELECT id, list_id, section_id, title, content, kind, status, priority, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, quadrant FROM tasks WHERE user_id=?1 ORDER BY is_pinned DESC, priority DESC, created_at DESC",
                    )?;
                    let rows = stmt.query_map(params![user_id], |r| {
                        let ck: Value = serde_json::from_str(&r.get::<_, String>(13)?).unwrap_or(json!([]));
                        let tgs: Vec<String> = serde_json::from_str(&r.get::<_, String>(14)?).unwrap_or_default();
                        let rep: Value = r
                            .get::<_, Option<String>>(12)?
                            .and_then(|s| serde_json::from_str(&s).ok())
                            .unwrap_or(Value::Null);
                        Ok(json!({
                            "id": r.get::<_, String>(0)?,
                            "list_id": r.get::<_, Option<String>>(1)?,
                            "section_id": r.get::<_, Option<String>>(2)?,
                            "title": r.get::<_, String>(3)?,
                            "content": r.get::<_, String>(4)?,
                            "kind": r.get::<_, String>(5)?,
                            "status": r.get::<_, String>(6)?,
                            "priority": r.get::<_, i64>(7)?,
                            "quadrant": r.get::<_, Option<String>>(15)?,
                            "is_pinned": r.get::<_, i64>(8)? == 1,
                            "start_date": r.get::<_, Option<String>>(9)?,
                            "due_date": r.get::<_, Option<String>>(10)?,
                            "is_all_day": r.get::<_, i64>(11)? == 1,
                            "repeatRule": rep,
                            "checklist": ck,
                            "tags": tgs
                        }))
                    })?;

                    let mut matched = Vec::new();
                    for item in rows.flatten() {
                        let ikind = item["kind"].as_str().unwrap_or("task");
                        let istatus = item["status"].as_str().unwrap_or("todo");
                        if kind != "all" && ikind != kind {
                            continue;
                        }
                        if status == "all" {
                            if istatus == "deleted" {
                                continue;
                            }
                        } else if istatus != status {
                            continue;
                        }
                        if !list_id.is_empty() && item["list_id"].as_str() != Some(list_id) {
                            continue;
                        }
                        if item["priority"].as_i64().unwrap_or(0) < prio_min {
                            continue;
                        }
                        if let Some(fq) = filter_quad {
                            let eff_q = item["quadrant"]
                                .as_str()
                                .and_then(|s| normalize_quadrant(Some(s)))
                                .unwrap_or_else(|| quadrant_for_priority(item["priority"].as_i64().unwrap_or(0)));
                            if eff_q != fq {
                                continue;
                            }
                        }
                        if !tag.is_empty() {
                            let has_tg = item["tags"]
                                .as_array()
                                .map(|a| a.iter().any(|x| x.as_str() == Some(tag)))
                                .unwrap_or(false);
                            if !has_tg {
                                continue;
                            }
                        }
                        if !search.is_empty() {
                            let t = item["title"].as_str().unwrap_or("").to_lowercase();
                            let c = item["content"].as_str().unwrap_or("").to_lowercase();
                            if !t.contains(&search) && !c.contains(&search) {
                                continue;
                            }
                        }
                        let dpart: String = item["due_date"]
                            .as_str()
                            .or_else(|| item["start_date"].as_str())
                            .unwrap_or("")
                            .chars()
                            .take(10)
                            .collect();
                        if !due_before.is_empty() && (dpart.is_empty() || dpart.as_str() > due_before) {
                            continue;
                        }
                        if !due_after.is_empty() && (dpart.is_empty() || dpart.as_str() < due_after) {
                            continue;
                        }

                        matched.push(item);
                        if matched.len() >= limit {
                            break;
                        }
                    }
                    Ok(matched)
                })
                .map_err(|e| e.message())?;

            Ok(json!({
                "ok": true,
                "syncSeq": seq,
                "summary": format!("检索到 {} 条记录", matched.len()),
                "count": matched.len(),
                "items": matched
            }))
        }

        "create_tasks" => {
            let Some(arr) = args.get("tasks").and_then(|v| v.as_array()) else {
                return Err("缺少 tasks 数组参数".into());
            };
            let (created, seq) = db
                .mutate(|tx| {
                    let mut created = Vec::new();
                    for item in arr {
                        let Some(title) = item
                            .get("title")
                            .and_then(|v| v.as_str())
                            .map(|s| s.trim())
                            .filter(|s| !s.is_empty())
                        else {
                            continue;
                        };
                        let tid = gen_id("tsk");
                        let raw_lid = item.get("list_id").and_then(|v| v.as_str());
                        let raw_sec = item.get("section_id").and_then(|v| v.as_str());
                        let (lid, sec) = Db::resolve_valid_list_and_section(tx, user_id, raw_lid, raw_sec)?;

                        let content = item.get("content").and_then(|v| v.as_str()).unwrap_or("");
                        let explicit_quad = normalize_quadrant(item.get("quadrant").and_then(|v| v.as_str()));
                        let prio = item
                            .get("priority")
                            .and_then(|v| v.as_i64())
                            .or_else(|| explicit_quad.map(priority_for_quadrant))
                            .unwrap_or(0);
                        let quadrant = explicit_quad.unwrap_or_else(|| quadrant_for_priority(prio));
                        let pinned = if item.get("is_pinned").and_then(|v| v.as_bool()).unwrap_or(false) {
                            1
                        } else {
                            0
                        };
                        let due = item.get("due_date").and_then(|v| v.as_str()).filter(|s| !s.is_empty());
                        let start = item
                            .get("start_date")
                            .and_then(|v| v.as_str())
                            .filter(|s| !s.is_empty())
                            .or(due);
                        let all_day = if start.map(|s| s.contains('T')).unwrap_or(false) {
                            0
                        } else {
                            1
                        };

                        let mut tags_vec: Vec<String> = Vec::new();
                        if let Some(tarr) = item.get("tags").and_then(|v| v.as_array()) {
                            for tv in tarr.iter().filter_map(|x| x.as_str()) {
                                let clean_tg = tv.trim().trim_start_matches('#');
                                if !clean_tg.is_empty() && !tags_vec.iter().any(|e| e == clean_tg) {
                                    tags_vec.push(clean_tg.to_string());
                                    tx.execute(
                                        "INSERT OR IGNORE INTO tags (id, user_id, name, color, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, '#2E9E83', 99, ?4, ?5)",
                                        params![gen_id("tag"), user_id, clean_tg, ts, ts],
                                    )?;
                                }
                            }
                        }

                        let checklist_val: Vec<Value> = item
                            .get("subtasks")
                            .and_then(|v| v.as_array())
                            .map(|subs| {
                                subs.iter()
                                    .enumerate()
                                    .filter_map(|(i, s)| {
                                        s.as_str()
                                            .map(|txt| json!({"id": format!("ck_{}_{}", tid, i), "title": txt.trim(), "done": false}))
                                    })
                                    .collect()
                            })
                            .unwrap_or_default();

                        let repeat_json = item
                            .get("repeat_type")
                            .and_then(|v| v.as_str())
                            .filter(|s| !s.is_empty() && *s != "none")
                            .map(|rt| {
                                json!({
                                    "type": rt,
                                    "interval": 1,
                                    "basis": if rt == "ebbinghaus" { "completion" } else { "due" },
                                    "ebbinghausStep": 0
                                })
                                .to_string()
                            });

                        tx.execute(
                            "INSERT INTO tasks (id, user_id, list_id, section_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, created_at, updated_at)
                             VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'task', 'todo', ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17)",
                            params![
                                tid,
                                user_id,
                                lid,
                                sec,
                                title,
                                content,
                                prio,
                                quadrant,
                                pinned,
                                start,
                                due,
                                all_day,
                                repeat_json,
                                json!(checklist_val).to_string(),
                                json!(tags_vec).to_string(),
                                ts,
                                ts
                            ],
                        )?;
                        Db::log_activity(tx, user_id, "task", &tid, "create", &format!("[MCP] 创建任务：{}", title))?;
                        created.push(json!({"id": tid, "title": title, "list_id": lid, "quadrant": quadrant, "priority": prio}));
                    }
                    Ok(created)
                })
                .map_err(|e| e.message())?;

            if !created.is_empty() {
                ws.broadcast(user_id, "task", "create", None, seq);
            }
            Ok(json!({
                "ok": true,
                "syncSeq": seq,
                "summary": format!("已创建 {} 项任务", created.len()),
                "created": created
            }))
        }

        "update_tasks" => {
            let Some(arr) = args.get("updates").and_then(|v| v.as_array()) else {
                return Err("缺少 updates 数组参数".into());
            };
            let (updated_count, seq) = db
                .mutate(|tx| {
                    let mut updated_count = 0usize;
                    for u in arr {
                        let Some(tid) = u.get("task_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) else {
                            continue;
                        };
                        let Some(cur_row) = tx
                            .query_row(
                                "SELECT list_id, section_id, title, content, status, priority, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, completed_at, quadrant FROM tasks WHERE id=?1 AND user_id=?2",
                                params![tid, user_id],
                                |r| {
                                    Ok((
                                        r.get::<_, Option<String>>(0)?,
                                        r.get::<_, Option<String>>(1)?,
                                        r.get::<_, String>(2)?,
                                        r.get::<_, String>(3)?,
                                        r.get::<_, String>(4)?,
                                        r.get::<_, i64>(5)?,
                                        r.get::<_, i64>(6)?,
                                        r.get::<_, Option<String>>(7)?,
                                        r.get::<_, Option<String>>(8)?,
                                        r.get::<_, i64>(9)?,
                                        r.get::<_, Option<String>>(10)?,
                                        r.get::<_, String>(11)?,
                                        r.get::<_, String>(12)?,
                                        r.get::<_, Option<String>>(13)?,
                                        r.get::<_, Option<String>>(14)?,
                                    ))
                                },
                            )
                            .optional()?
                        else {
                            continue;
                        };

                        let raw_lid: Option<String> = match u.get("list_id").and_then(|v| v.as_str()) {
                            Some("") | Some("inbox") => None,
                            Some(s) => Some(s.to_string()),
                            None => cur_row.0.clone(),
                        };
                        let raw_sec = match u.get("section_id").and_then(|v| v.as_str()) {
                            Some("") => None,
                            Some(s) => Some(s.to_string()),
                            None => cur_row.1.clone(),
                        };
                        let (lid, sec) =
                            Db::resolve_valid_list_and_section(tx, user_id, raw_lid.as_deref(), raw_sec.as_deref())?;

                        let title = u.get("title").and_then(|v| v.as_str()).unwrap_or(&cur_row.2);
                        let content = u.get("content").and_then(|v| v.as_str()).unwrap_or(&cur_row.3);
                        let next_status = u.get("status").and_then(|v| v.as_str()).unwrap_or(&cur_row.4);
                        let became_done = cur_row.4 != "done" && next_status == "done";
                        let explicit_quad = u.get("quadrant").and_then(|v| v.as_str()).and_then(|s| normalize_quadrant(Some(s)));
                        let explicit_prio = u.get("priority").and_then(|v| v.as_i64());
                        let (prio, quadrant) = match (explicit_prio, explicit_quad) {
                            (Some(p), Some(q)) => (p, Some(q.to_string())),
                            (None, Some(q)) => (priority_for_quadrant(q), Some(q.to_string())),
                            (Some(p), None) => (p, Some(quadrant_for_priority(p).to_string())),
                            (None, None) => (cur_row.5, cur_row.14.clone()),
                        };
                        let pinned = u
                            .get("is_pinned")
                            .and_then(|v| v.as_bool())
                            .map(|b| if b { 1 } else { 0 })
                            .unwrap_or(cur_row.6);

                        let (start_date, due_date, all_day) = if let Some(d_str) = u.get("due_date").and_then(|v| v.as_str()) {
                            if d_str.is_empty() {
                                (None, None, 1)
                            } else {
                                let s_str = u
                                    .get("start_date")
                                    .and_then(|v| v.as_str())
                                    .filter(|s| !s.is_empty())
                                    .unwrap_or(d_str);
                                let ad = if s_str.contains('T') || d_str.contains('T') { 0 } else { 1 };
                                (Some(s_str.to_string()), Some(d_str.to_string()), ad)
                            }
                        } else {
                            (cur_row.7.clone(), cur_row.8.clone(), cur_row.9)
                        };

                        let repeat_str = match u.get("repeat_type").and_then(|v| v.as_str()) {
                            Some("none") | Some("") => None,
                            Some(rt) => Some(
                                json!({
                                    "type": rt,
                                    "interval": 1,
                                    "basis": if rt == "ebbinghaus" { "completion" } else { "due" },
                                    "ebbinghausStep": 0
                                })
                                .to_string(),
                            ),
                            None => cur_row.10.clone(),
                        };

                        let checklist_str = if let Some(subs) = u.get("subtasks").and_then(|v| v.as_array()) {
                            let ck: Vec<Value> = subs
                                .iter()
                                .enumerate()
                                .filter_map(|(i, s)| {
                                    s.as_str()
                                        .map(|txt| json!({"id": format!("ck_{}_{}", tid, i), "title": txt.trim(), "done": false}))
                                })
                                .collect();
                            json!(ck).to_string()
                        } else {
                            cur_row.11.clone()
                        };

                        let tags_str = if let Some(tarr) = u.get("tags").and_then(|v| v.as_array()) {
                            let mut tvec: Vec<String> = Vec::new();
                            for tv in tarr.iter().filter_map(|x| x.as_str()) {
                                let clean_tg = tv.trim().trim_start_matches('#');
                                if !clean_tg.is_empty() && !tvec.iter().any(|e| e == clean_tg) {
                                    tvec.push(clean_tg.to_string());
                                    tx.execute(
                                        "INSERT OR IGNORE INTO tags (id, user_id, name, color, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, '#2E9E83', 99, ?4, ?5)",
                                        params![gen_id("tag"), user_id, clean_tg, ts, ts],
                                    )?;
                                }
                            }
                            json!(tvec).to_string()
                        } else {
                            cur_row.12.clone()
                        };

                        let comp_at = if next_status == "done" {
                            cur_row.13.clone().or_else(|| Some(ts.clone()))
                        } else if next_status == "todo" {
                            None
                        } else {
                            cur_row.13.clone()
                        };

                        tx.execute(
                            "UPDATE tasks SET list_id=?1, section_id=?2, title=?3, content=?4, status=?5, priority=?6, quadrant=?7, is_pinned=?8, start_date=?9, due_date=?10, is_all_day=?11, repeat_rule_json=?12, checklist_json=?13, tags_json=?14, completed_at=?15, updated_at=?16 WHERE id=?17 AND user_id=?18",
                            params![
                                lid,
                                sec,
                                title,
                                content,
                                next_status,
                                prio,
                                quadrant,
                                pinned,
                                start_date,
                                due_date,
                                all_day,
                                repeat_str,
                                checklist_str,
                                tags_str,
                                comp_at,
                                ts,
                                tid,
                                user_id
                            ],
                        )?;

                        if became_done {
                            if let Some(ref rjson) = cur_row.10 {
                                if let Ok(rval) = serde_json::from_str::<Value>(rjson) {
                                    if let Some((ns, nd, nr)) =
                                        compute_next_recurrence(&rval, cur_row.7.as_deref(), cur_row.8.as_deref())
                                    {
                                        let nid = gen_id("tsk");
                                        tx.execute(
                                            "INSERT INTO tasks (id, user_id, list_id, section_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, created_at, updated_at)
                                             VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'task', 'todo', ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17)",
                                            params![
                                                nid,
                                                user_id,
                                                lid,
                                                sec,
                                                title,
                                                content,
                                                prio,
                                                quadrant,
                                                pinned,
                                                ns,
                                                nd,
                                                all_day,
                                                nr.map(|v| v.to_string()),
                                                checklist_str,
                                                tags_str,
                                                ts,
                                                ts
                                            ],
                                        )?;
                                    }
                                }
                            }
                        }
                        updated_count += 1;
                    }
                    Ok(updated_count)
                })
                .map_err(|e| e.message())?;

            if updated_count > 0 {
                ws.broadcast(user_id, "task", "update", None, seq);
            }
            Ok(json!({
                "ok": true,
                "syncSeq": seq,
                "summary": format!("已更新 {} 项任务", updated_count),
                "updated_count": updated_count
            }))
        }

        "manage_trash" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            let ids: Vec<String> = args
                .get("task_ids")
                .and_then(|v| v.as_array())
                .map(|a| a.iter().filter_map(|x| x.as_str().map(|s| s.to_string())).collect())
                .unwrap_or_default();

            let (summary, seq) = db
                .mutate(|tx| match action {
                    "soft_delete" => {
                        for tid in &ids {
                            tx.execute(
                                "UPDATE tasks SET status='deleted', updated_at=?1 WHERE id=?2 AND user_id=?3",
                                params![ts, tid, user_id],
                            )?;
                        }
                        Ok(format!("已移入垃圾桶 {} 项", ids.len()))
                    }
                    "restore" => {
                        for tid in &ids {
                            tx.execute(
                                "UPDATE tasks SET status='todo', updated_at=?1 WHERE id=?2 AND user_id=?3",
                                params![ts, tid, user_id],
                            )?;
                        }
                        Ok(format!("已从垃圾桶恢复 {} 项", ids.len()))
                    }
                    "permanent_delete" => {
                        for tid in &ids {
                            tx.execute("DELETE FROM tasks WHERE id=?1 AND user_id=?2", params![tid, user_id])?;
                        }
                        Ok(format!("已彻底删除 {} 项", ids.len()))
                    }
                    "empty_trash" => {
                        let n = tx.execute(
                            "DELETE FROM tasks WHERE status='deleted' AND user_id=?1",
                            params![user_id],
                        )?;
                        Ok(format!("已清空垃圾桶（清除 {} 项）", n))
                    }
                    _ => Err(ApiError::BadRequest(
                        "UNKNOWN_TRASH_ACTION",
                        format!("未知的垃圾桶操作: {}", action),
                    )),
                })
                .map_err(|e| e.message())?;

            ws.broadcast(user_id, "task", "trash", None, seq);
            Ok(json!({"ok": true, "syncSeq": seq, "summary": summary}))
        }

        "manage_lists_and_sections" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            match action {
                "create_list" => {
                    let lname = args
                        .get("name")
                        .and_then(|v| v.as_str())
                        .map(|s| s.trim())
                        .filter(|s| !s.is_empty())
                        .ok_or("缺少清单名称")?;
                    let kind = if args.get("kind").and_then(|v| v.as_str()) == Some("note") {
                        "note"
                    } else {
                        "task"
                    };
                    let secs: Vec<String> = args
                        .get("sections")
                        .and_then(|v| v.as_array())
                        .map(|a| {
                            a.iter()
                                .filter_map(|x| x.as_str().map(|s| s.trim().to_string()))
                                .filter(|s| !s.is_empty())
                                .collect()
                        })
                        .unwrap_or_default();
                    let vm = args
                        .get("view_mode")
                        .and_then(|v| v.as_str())
                        .unwrap_or(if secs.is_empty() { "list" } else { "kanban" });
                    let color = args.get("color").and_then(|v| v.as_str()).unwrap_or("#2E9E83");
                    let lid = gen_id("lst");

                    let (created_secs, seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT INTO lists (id, user_id, name, icon, color, kind, view_mode, sort_order, is_archived, is_inbox, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 99, 0, 0, ?8, ?9)",
                                params![
                                    lid,
                                    user_id,
                                    lname,
                                    if kind == "note" { "doc.text" } else { "list.bullet" },
                                    color,
                                    kind,
                                    vm,
                                    ts,
                                    ts
                                ],
                            )?;
                            let mut created_secs = Vec::new();
                            for sname in &secs {
                                let sid = gen_id("sec");
                                tx.execute(
                                    "INSERT INTO sections (id, user_id, list_id, name, sort_order, is_collapsed, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, 0, ?5, ?6)",
                                    params![sid, user_id, lid, sname, ts, ts],
                                )?;
                                created_secs.push(json!({"id": sid, "name": sname}));
                            }
                            Ok(created_secs)
                        })
                        .map_err(|e| e.message())?;

                    ws.broadcast(user_id, "list", "create", Some(&lid), seq);
                    let summary = if secs.is_empty() {
                        format!("已创建清单「{}」", lname)
                    } else {
                        format!("已创建清单「{}」（含 {} 个分组）", lname, secs.len())
                    };
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": summary, "list_id": lid, "sections": created_secs}))
                }
                "update_list" => {
                    let lid = args.get("list_id").and_then(|v| v.as_str()).ok_or("缺少 list_id")?;
                    let (final_name, seq) = db
                        .mutate(|tx| {
                            let (cur_name, cur_vm, cur_col): (String, String, String) = tx
                                .query_row(
                                    "SELECT name, view_mode, COALESCE(color,'#2E9E83') FROM lists WHERE id=?1 AND user_id=?2",
                                    params![lid, user_id],
                                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                                )
                                .optional()?
                                .ok_or_else(|| ApiError::NotFound("未找到指定清单"))?;
                            let n = args.get("name").and_then(|v| v.as_str()).unwrap_or(&cur_name).to_string();
                            let vm = args.get("view_mode").and_then(|v| v.as_str()).unwrap_or(&cur_vm);
                            let col = args.get("color").and_then(|v| v.as_str()).unwrap_or(&cur_col);
                            tx.execute(
                                "UPDATE lists SET name=?1, view_mode=?2, color=?3, updated_at=?4 WHERE id=?5 AND user_id=?6",
                                params![n, vm, col, ts, lid, user_id],
                            )?;
                            Ok(n)
                        })
                        .map_err(|e| e.message())?;

                    ws.broadcast(user_id, "list", "update", Some(lid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已更新清单「{}」", final_name)}))
                }
                "delete_list" => {
                    let lid = args.get("list_id").and_then(|v| v.as_str()).ok_or("缺少 list_id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "UPDATE tasks SET list_id=NULL, section_id=NULL WHERE list_id=?1 AND user_id=?2",
                                params![lid, user_id],
                            )?;
                            tx.execute(
                                "DELETE FROM sections WHERE list_id=?1 AND user_id=?2",
                                params![lid, user_id],
                            )?;
                            tx.execute("DELETE FROM lists WHERE id=?1 AND user_id=?2", params![lid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "list", "delete", Some(lid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除清单（原任务仍保留在全部任务中）"}))
                }
                "create_section" => {
                    let raw_lid = args
                        .get("list_id")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty() && *s != "inbox");
                    let sname = args.get("name").and_then(|v| v.as_str()).ok_or("缺少分组名称")?;
                    let sid = gen_id("sec");
                    let ((), seq) = db
                        .mutate(|tx| {
                            let (lid, _) = Db::resolve_valid_list_and_section(tx, user_id, raw_lid, None)?;
                            if raw_lid.is_some() && lid.is_none() {
                                return Err(ApiError::NotFound("指定的清单不存在或已被删除"));
                            }
                            tx.execute(
                                "INSERT INTO sections (id, user_id, list_id, name, sort_order, is_collapsed, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, 0, ?5, ?6)",
                                params![sid, user_id, lid, sname, ts, ts],
                            )?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "section", "create", Some(&sid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已新建看板分组「{}」", sname), "section_id": sid}))
                }
                "delete_section" => {
                    let sid = args.get("section_id").and_then(|v| v.as_str()).ok_or("缺少 section_id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "UPDATE tasks SET section_id=NULL WHERE section_id=?1 AND user_id=?2",
                                params![sid, user_id],
                            )?;
                            tx.execute("DELETE FROM sections WHERE id=?1 AND user_id=?2", params![sid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "section", "delete", Some(sid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除看板分组"}))
                }
                _ => Err(format!("未知的清单操作: {}", action)),
            }
        }

        "manage_tags_and_filters" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            match action {
                "create_tag" => {
                    let tname = args
                        .get("name")
                        .and_then(|v| v.as_str())
                        .map(|s| s.trim().trim_start_matches('#'))
                        .filter(|s| !s.is_empty())
                        .ok_or("缺少标签名")?;
                    let color = args.get("color").and_then(|v| v.as_str()).unwrap_or("#2E9E83");
                    let cand_id = gen_id("tag");
                    let (actual_id, seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT OR IGNORE INTO tags (id, user_id, name, color, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, ?5, ?6)",
                                params![cand_id, user_id, tname, color, ts, ts],
                            )?;
                            let aid: String = tx.query_row(
                                "SELECT id FROM tags WHERE user_id = ?1 AND name = ?2",
                                params![user_id, tname],
                                |r| r.get(0),
                            )?;
                            Ok(aid)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "tag", "create", Some(&actual_id), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已创建标签 #{}", tname), "tag_id": actual_id}))
                }
                "update_tag" => {
                    let id = args.get("id").and_then(|v| v.as_str()).ok_or("缺少标签 id")?;
                    let (final_name, seq) = db
                        .mutate(|tx| {
                            let (old_name, old_col): (String, String) = tx
                                .query_row(
                                    "SELECT name, COALESCE(color,'#2E9E83') FROM tags WHERE id=?1 AND user_id=?2",
                                    params![id, user_id],
                                    |r| Ok((r.get(0)?, r.get(1)?)),
                                )
                                .optional()?
                                .ok_or_else(|| ApiError::NotFound("未找到标签"))?;
                            let new_name = args
                                .get("name")
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim().trim_start_matches('#'))
                                .filter(|s| !s.is_empty())
                                .unwrap_or(&old_name)
                                .to_string();
                            let new_col = args.get("color").and_then(|v| v.as_str()).unwrap_or(&old_col);

                            if new_name != old_name {
                                let conflict_id: Option<String> = tx
                                    .query_row(
                                        "SELECT id FROM tags WHERE user_id = ?1 AND name = ?2 AND id != ?3",
                                        params![user_id, new_name, id],
                                        |r| r.get(0),
                                    )
                                    .optional()?;
                                if let Some(target_id) = conflict_id {
                                    tx.execute(
                                        "UPDATE tags SET color=?1, updated_at=?2 WHERE id=?3 AND user_id=?4",
                                        params![new_col, ts, target_id, user_id],
                                    )?;
                                    tx.execute("DELETE FROM tags WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                                } else {
                                    tx.execute(
                                        "UPDATE tags SET name=?1, color=?2, updated_at=?3 WHERE id=?4 AND user_id=?5",
                                        params![new_name, new_col, ts, id, user_id],
                                    )?;
                                }
                                let rows: Vec<(String, String)> = {
                                    let mut stmt = tx.prepare("SELECT id, tags_json FROM tasks WHERE user_id=?1")?;
                                    let mapped = stmt.query_map(params![user_id], |r| Ok((r.get(0)?, r.get(1)?)))?;
                                    mapped.flatten().collect()
                                };
                                for (tid, tjson) in rows {
                                    if let Ok(arr) = serde_json::from_str::<Vec<String>>(&tjson) {
                                        if arr.iter().any(|x| x == &old_name) {
                                            let mut dedup = Vec::with_capacity(arr.len());
                                            for x in arr {
                                                let mapped_name = if x == old_name { new_name.clone() } else { x };
                                                if !dedup.contains(&mapped_name) {
                                                    dedup.push(mapped_name);
                                                }
                                            }
                                            tx.execute(
                                                "UPDATE tasks SET tags_json=?1, updated_at=?2 WHERE id=?3 AND user_id=?4",
                                                params![json!(dedup).to_string(), ts, tid, user_id],
                                            )?;
                                        }
                                    }
                                }
                            } else {
                                tx.execute(
                                    "UPDATE tags SET color=?1, updated_at=?2 WHERE id=?3 AND user_id=?4",
                                    params![new_col, ts, id, user_id],
                                )?;
                            }
                            Ok(new_name)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "tag", "update", Some(id), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已更新标签 #{}", final_name)}))
                }
                "delete_tag" => {
                    let id = args.get("id").and_then(|v| v.as_str()).ok_or("缺少标签 id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            if let Some(old_name) = tx
                                .query_row(
                                    "SELECT name FROM tags WHERE id=?1 AND user_id=?2",
                                    params![id, user_id],
                                    |r| r.get::<_, String>(0),
                                )
                                .optional()?
                            {
                                tx.execute("DELETE FROM tags WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                                let rows: Vec<(String, String)> = {
                                    let mut stmt = tx.prepare("SELECT id, tags_json FROM tasks WHERE user_id=?1")?;
                                    let mapped = stmt.query_map(params![user_id], |r| Ok((r.get(0)?, r.get(1)?)))?;
                                    mapped.flatten().collect()
                                };
                                for (tid, tjson) in rows {
                                    if let Ok(mut arr) = serde_json::from_str::<Vec<String>>(&tjson) {
                                        let before = arr.len();
                                        arr.retain(|x| x != &old_name);
                                        if arr.len() != before {
                                            tx.execute(
                                                "UPDATE tasks SET tags_json=?1, updated_at=?2 WHERE id=?3 AND user_id=?4",
                                                params![json!(arr).to_string(), ts, tid, user_id],
                                            )?;
                                        }
                                    }
                                }
                            }
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "tag", "delete", Some(id), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除标签"}))
                }
                "create_filter" => {
                    let fname = args.get("name").and_then(|v| v.as_str()).ok_or("缺少过滤器名称")?;
                    let color = args.get("color").and_then(|v| v.as_str()).unwrap_or("#3B82F6");
                    let logic = args.get("logic").and_then(|v| v.as_str()).unwrap_or("AND");
                    let conds = args.get("conditions").cloned().unwrap_or(json!([]));
                    let rules = json!({"logic": logic, "conditions": conds});
                    let fid = gen_id("flt");
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT INTO filters (id, user_id, name, icon, color, rules_json, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, 'line.3.horizontal.decrease', ?4, ?5, 99, ?6, ?7)",
                                params![fid, user_id, fname, color, rules.to_string(), ts, ts],
                            )?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "filter", "create", Some(&fid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已创建自定义过滤器「{}」", fname), "filter_id": fid}))
                }
                "delete_filter" => {
                    let fid = args.get("id").and_then(|v| v.as_str()).ok_or("缺少过滤器 id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute("DELETE FROM filters WHERE id=?1 AND user_id=?2", params![fid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "filter", "delete", Some(fid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除过滤器"}))
                }
                _ => Err(format!("未知的标签/过滤器操作: {}", action)),
            }
        }

        "manage_calendar" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            match action {
                "query_events" => {
                    let cal_id = args.get("calendar_id").and_then(|v| v.as_str()).unwrap_or("");
                    let d_from = args.get("date_from").and_then(|v| v.as_str()).unwrap_or("");
                    let d_to = args.get("date_to").and_then(|v| v.as_str()).unwrap_or("");
                    let search = args.get("search").and_then(|v| v.as_str()).unwrap_or("").to_lowercase();

                    let (matched, seq) = db
                        .read(|tx| {
                            let mut stmt = tx.prepare(
                                "SELECT e.id, e.calendar_id, e.title, e.location, e.notes, e.start_at, e.end_at, e.is_all_day, e.repeat_rule_json, e.reminders_json,
                                        COALESCE(c.name, ''), COALESCE(c.is_subscribed, 0),
                                        COALESCE(NULLIF(c.calendar_type, ''), CASE WHEN COALESCE(c.is_subscribed, 0) = 1 THEN 'holiday' ELSE 'normal' END)
                                 FROM calendar_events e
                                 LEFT JOIN calendars c ON c.id = e.calendar_id AND c.user_id = e.user_id
                                 WHERE e.user_id=?1 AND e.is_deleted=0
                                 ORDER BY e.start_at ASC",
                            )?;
                            let rows = stmt.query_map(params![user_id], |r| {
                                let rep: Value = r
                                    .get::<_, Option<String>>(8)?
                                    .and_then(|s| serde_json::from_str(&s).ok())
                                    .unwrap_or(Value::Null);
                                let rems: Value = serde_json::from_str(&r.get::<_, String>(9)?).unwrap_or(json!([]));
                                let cal_name = r.get::<_, String>(10)?;
                                let is_sub = r.get::<_, i64>(11)?;
                                let raw_type = r.get::<_, Option<String>>(12)?;
                                let cal_type = normalize_calendar_type(raw_type.as_deref(), is_sub != 0);
                                Ok(json!({
                                    "id": r.get::<_, String>(0)?,
                                    "calendar_id": r.get::<_, String>(1)?,
                                    "calendar_name": cal_name,
                                    "calendar_type": cal_type,
                                    "title": r.get::<_, String>(2)?,
                                    "location": r.get::<_, String>(3)?,
                                    "notes": r.get::<_, String>(4)?,
                                    "start_at": r.get::<_, String>(5)?,
                                    "end_at": r.get::<_, String>(6)?,
                                    "is_all_day": r.get::<_, i64>(7)? == 1,
                                    "repeatRule": rep,
                                    "reminders": rems
                                }))
                            })?;

                            let mut matched = Vec::new();
                            for ev in rows.flatten() {
                                if !cal_id.is_empty() && ev["calendar_id"].as_str() != Some(cal_id) {
                                    continue;
                                }
                                let s_day: String = ev["start_at"].as_str().unwrap_or("").chars().take(10).collect();
                                let raw_e_day: String =
                                    ev["end_at"].as_str().unwrap_or(&s_day).chars().take(10).collect();
                                let effective_e_day: String = if ev["repeatRule"].is_object() {
                                    ev["repeatRule"]["until"]
                                        .as_str()
                                        .filter(|s| s.len() >= 10)
                                        .map(|s| s.chars().take(10).collect())
                                        .unwrap_or_else(|| "9999-12-31".to_string())
                                } else {
                                    raw_e_day
                                };
                                if !d_from.is_empty() && effective_e_day.as_str() < d_from {
                                    continue;
                                }
                                if !d_to.is_empty() && s_day.as_str() > d_to {
                                    continue;
                                }
                                if !search.is_empty() {
                                    let t = ev["title"].as_str().unwrap_or("").to_lowercase();
                                    let l = ev["location"].as_str().unwrap_or("").to_lowercase();
                                    let n = ev["notes"].as_str().unwrap_or("").to_lowercase();
                                    if !t.contains(&search) && !l.contains(&search) && !n.contains(&search) {
                                        continue;
                                    }
                                }
                                matched.push(ev);
                            }
                            Ok(matched)
                        })
                        .map_err(|e| e.message())?;

                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("查询到 {} 条日历日程", matched.len()),
                        "events": matched
                    }))
                }
                "create_event" | "create_events" => {
                    let items_vec: Vec<Value> = if let Some(arr) = args.get("events").and_then(|v| v.as_array()) {
                        arr.clone()
                    } else {
                        vec![args.clone()]
                    };
                    let (created, seq) = db
                        .mutate(|tx| {
                            let prefs = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));
                            let fallback_lead = prefs
                                .get("scheduleLeadMinutes")
                                .and_then(|v| v.as_i64())
                                .unwrap_or(10);
                            let mut created = Vec::new();
                            for item in &items_vec {
                                let Some(etitle) = item
                                    .get("title")
                                    .and_then(|v| v.as_str())
                                    .map(|s| s.trim())
                                    .filter(|s| !s.is_empty())
                                else {
                                    continue;
                                };
                                let raw_cal = item.get("calendar_id").and_then(|v| v.as_str());
                                let target_cal = Db::resolve_valid_calendar(tx, user_id, raw_cal)?;
                                let s_raw = item
                                    .get("start_at")
                                    .and_then(|v| v.as_str())
                                    .filter(|s| !s.is_empty())
                                    .unwrap_or(&today);
                                let inferred_all_day = !s_raw.contains('T');
                                let is_all_day =
                                    item.get("is_all_day").and_then(|v| v.as_bool()).unwrap_or(inferred_all_day);
                                let default_end = if is_all_day {
                                    s_raw.chars().take(10).collect::<String>()
                                } else {
                                    let dt = chrono::NaiveDateTime::parse_from_str(
                                        s_raw.get(..19).unwrap_or(s_raw),
                                        "%Y-%m-%dT%H:%M:%S",
                                    )
                                    .or_else(|_| {
                                        chrono::NaiveDateTime::parse_from_str(
                                            s_raw.get(..16).unwrap_or(s_raw),
                                            "%Y-%m-%dT%H:%M",
                                        )
                                    })
                                    .unwrap_or_else(|_| Local::now().naive_local());
                                    (dt + Duration::hours(1)).format("%Y-%m-%dT%H:%M:%S").to_string()
                                };
                                let e_raw = item
                                    .get("end_at")
                                    .and_then(|v| v.as_str())
                                    .filter(|s| !s.is_empty())
                                    .unwrap_or(&default_end);
                                let loc = item.get("location").and_then(|v| v.as_str()).unwrap_or("");
                                let notes = item.get("notes").and_then(|v| v.as_str()).unwrap_or("");
                                let rep_until =
                                    item.get("repeat_until").and_then(|v| v.as_str()).filter(|s| s.len() >= 10);
                                let rep_json = item
                                    .get("repeat_type")
                                    .and_then(|v| v.as_str())
                                    .filter(|s| !s.is_empty() && *s != "none")
                                    .map(|rt| {
                                        let mut obj = json!({"type": rt, "interval": 1});
                                        if let Some(u) = rep_until {
                                            obj["until"] = json!(&u[..10]);
                                        }
                                        obj.to_string()
                                    });
                                let rem_str = if is_all_day {
                                    "[]".to_string()
                                } else {
                                    resolve_mcp_event_reminders(item, fallback_lead)
                                        .or_else(|| resolve_mcp_event_reminders(args, fallback_lead))
                                        .unwrap_or_else(|| "[]".to_string())
                                };
                                let eid = gen_id("evt");
                                tx.execute(
                                    "INSERT INTO calendar_events (id, user_id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, is_deleted, created_at, updated_at)
                                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12, ?13)",
                                    params![
                                        eid,
                                        user_id,
                                        target_cal,
                                        etitle,
                                        loc,
                                        notes,
                                        s_raw,
                                        e_raw,
                                        if is_all_day { 1 } else { 0 },
                                        rep_json,
                                        rem_str,
                                        ts,
                                        ts
                                    ],
                                )?;
                                Db::log_activity(
                                    tx,
                                    user_id,
                                    "calendar_event",
                                    &eid,
                                    "create",
                                    &format!("[MCP] 创建日程：{}", etitle),
                                )?;
                                created.push(json!({"id": eid, "title": etitle, "reminders": serde_json::from_str::<Value>(&rem_str).unwrap_or(json!([]))}));
                            }
                            if created.is_empty() {
                                return Err(ApiError::BadRequest("EMPTY_EVENTS", "未提供有效的日程标题".into()));
                            }
                            Ok(created)
                        })
                        .map_err(|e| e.message())?;

                    ws.broadcast(user_id, "calendar_event", "create", None, seq);
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("已创建 {} 条日历日程", created.len()),
                        "created": created
                    }))
                }
                "update_event" => {
                    let eid = args.get("event_id").and_then(|v| v.as_str()).ok_or("缺少 event_id")?;
                    let (final_title, seq) = db
                        .mutate(|tx| {
                            let prefs = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));
                            let fallback_lead = prefs
                                .get("scheduleLeadMinutes")
                                .and_then(|v| v.as_i64())
                                .unwrap_or(10);
                            let (ccal, ct, cl, cn, cs, ce, cad, cr, crems): (
                                String,
                                String,
                                String,
                                String,
                                String,
                                String,
                                i64,
                                Option<String>,
                                String,
                            ) = tx
                                .query_row(
                                    "SELECT calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json FROM calendar_events WHERE id=?1 AND user_id=?2 AND is_deleted=0",
                                    params![eid, user_id],
                                    |r| {
                                        Ok((
                                            r.get(0)?,
                                            r.get(1)?,
                                            r.get(2)?,
                                            r.get(3)?,
                                            r.get(4)?,
                                            r.get(5)?,
                                            r.get(6)?,
                                            r.get(7)?,
                                            r.get(8)?,
                                        ))
                                    },
                                )
                                .optional()?
                                .ok_or_else(|| ApiError::NotFound("未找到指定日程"))?;
                            let raw_cal = args.get("calendar_id").and_then(|v| v.as_str()).unwrap_or(&ccal);
                            let ncal = Db::resolve_valid_calendar(tx, user_id, Some(raw_cal))?;
                            let nt = args.get("title").and_then(|v| v.as_str()).unwrap_or(&ct).to_string();
                            let nl = args.get("location").and_then(|v| v.as_str()).unwrap_or(&cl);
                            let nn = args.get("notes").and_then(|v| v.as_str()).unwrap_or(&cn);
                            let ns = args.get("start_at").and_then(|v| v.as_str()).unwrap_or(&cs);
                            let ne = args.get("end_at").and_then(|v| v.as_str()).unwrap_or(&ce);
                            let nad = args
                                .get("is_all_day")
                                .and_then(|v| v.as_bool())
                                .map(|b| if b { 1 } else { 0 })
                                .unwrap_or(cad);
                            let rep_until_arg = args.get("repeat_until").and_then(|v| v.as_str());
                            let nr = match args.get("repeat_type").and_then(|v| v.as_str()) {
                                Some("none") | Some("") => None,
                                Some(rt) => {
                                    let mut obj = cr
                                        .as_deref()
                                        .and_then(|s| serde_json::from_str::<Value>(s).ok())
                                        .unwrap_or_else(|| json!({"type": rt, "interval": 1}));
                                    obj["type"] = json!(rt);
                                    if obj.get("interval").is_none() {
                                        obj["interval"] = json!(1);
                                    }
                                    if let Some(u) = rep_until_arg {
                                        if u.len() >= 10 {
                                            obj["until"] = json!(&u[..10]);
                                        } else if let Some(map) = obj.as_object_mut() {
                                            map.remove("until");
                                        }
                                    }
                                    Some(obj.to_string())
                                }
                                None => {
                                    if let Some(u) = rep_until_arg {
                                        cr.and_then(|s| serde_json::from_str::<Value>(&s).ok()).map(|mut obj| {
                                            if u.len() >= 10 {
                                                obj["until"] = json!(&u[..10]);
                                            } else if let Some(map) = obj.as_object_mut() {
                                                map.remove("until");
                                            }
                                            obj.to_string()
                                        })
                                    } else {
                                        cr
                                    }
                                }
                            };
                            let nrems = if nad == 1 {
                                "[]".to_string()
                            } else {
                                resolve_mcp_event_reminders(args, fallback_lead).unwrap_or(crems)
                            };
                            tx.execute(
                                "UPDATE calendar_events SET calendar_id=?1, title=?2, location=?3, notes=?4, start_at=?5, end_at=?6, is_all_day=?7, repeat_rule_json=?8, reminders_json=?9, updated_at=?10 WHERE id=?11 AND user_id=?12",
                                params![ncal, nt, nl, nn, ns, ne, nad, nr, nrems, ts, eid, user_id],
                            )?;
                            Ok(nt)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "calendar_event", "update", Some(eid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已更新日历日程「{}」", final_title)}))
                }
                "delete_event" | "delete_events" => {
                    let mut ids: Vec<String> = args
                        .get("event_ids")
                        .and_then(|v| v.as_array())
                        .map(|a| a.iter().filter_map(|x| x.as_str().map(|s| s.to_string())).collect())
                        .unwrap_or_default();
                    if let Some(single) = args.get("event_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                        ids.push(single.to_string());
                    }
                    if ids.is_empty() {
                        return Err("缺少 event_id 或 event_ids".into());
                    }
                    let ((), seq) = db
                        .mutate(|tx| {
                            for eid in &ids {
                                tx.execute(
                                    "UPDATE calendar_events SET is_deleted=1, updated_at=?1 WHERE id=?2 AND user_id=?3",
                                    params![ts, eid, user_id],
                                )?;
                            }
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "calendar_event", "delete", None, seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已删除 {} 条日历日程", ids.len())}))
                }
                "create_calendar" => {
                    let cname = args
                        .get("title")
                        .or_else(|| args.get("name"))
                        .and_then(|v| v.as_str())
                        .map(|s| s.trim())
                        .filter(|s| !s.is_empty())
                        .ok_or("缺少日历本名称")?;
                    let color = args.get("color").and_then(|v| v.as_str()).unwrap_or("#3B82F6");
                    let calendar_type =
                        normalize_calendar_type(args.get("calendar_type").and_then(|v| v.as_str()), false);
                    let cid = gen_id("cal");
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, 0, 1, 99, ?6, ?7)",
                                params![cid, user_id, cname, color, calendar_type, ts, ts],
                            )?;
                            Db::log_activity(
                                tx,
                                user_id,
                                "calendar",
                                &cid,
                                "create",
                                &format!("[MCP] 新建日历本：{}", cname),
                            )?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "calendar", "create", Some(&cid), seq);
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("已创建日历本「{}」（属性：{}）", cname, calendar_type),
                        "calendar_id": cid,
                        "calendar_type": calendar_type
                    }))
                }
                "update_calendar" => {
                    let cid = args.get("calendar_id").and_then(|v| v.as_str()).ok_or("缺少 calendar_id")?;
                    let ((next_name, next_color, next_vis, next_type), seq) = db
                        .mutate(|tx| {
                            let Some((cur_name, cur_color, cur_vis, cur_sub, cur_type_raw)) = tx
                                .query_row(
                                    "SELECT name, color, is_visible, COALESCE(is_subscribed, 0), calendar_type FROM calendars WHERE id=?1 AND user_id=?2",
                                    params![cid, user_id],
                                    |r| {
                                        Ok((
                                            r.get::<_, String>(0)?,
                                            r.get::<_, String>(1)?,
                                            r.get::<_, i64>(2)?,
                                            r.get::<_, i64>(3)?,
                                            r.get::<_, Option<String>>(4)?,
                                        ))
                                    },
                                )
                                .optional()?
                            else {
                                return Err(ApiError::NotFound("未找到指定日历本"));
                            };
                            let cur_type = normalize_calendar_type(cur_type_raw.as_deref(), cur_sub != 0);
                            let next_name = args
                                .get("title")
                                .or_else(|| args.get("name"))
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim())
                                .filter(|s| !s.is_empty())
                                .unwrap_or(&cur_name)
                                .to_string();
                            let next_color = args
                                .get("color")
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim())
                                .filter(|s| !s.is_empty())
                                .unwrap_or(&cur_color)
                                .to_string();
                            let next_vis = args
                                .get("is_visible")
                                .and_then(|v| v.as_bool().or_else(|| v.as_i64().map(|n| n != 0)))
                                .map(|b| if b { 1 } else { 0 })
                                .unwrap_or(cur_vis);
                            let next_type = parse_calendar_type(args.get("calendar_type").and_then(|v| v.as_str()))
                                .unwrap_or(cur_type);
                            tx.execute(
                                "UPDATE calendars SET name=?1, color=?2, is_visible=?3, calendar_type=?4, updated_at=?5 WHERE id=?6 AND user_id=?7",
                                params![next_name, next_color, next_vis, next_type, ts, cid, user_id],
                            )?;
                            tx.execute(
                                "UPDATE calendar_subscriptions SET name=?1, color=?2 WHERE calendar_id=?3 AND user_id=?4",
                                params![next_name, next_color, cid, user_id],
                            )?;
                            Ok((next_name, next_color, next_vis, next_type))
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "calendar", "update", Some(cid), seq);
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("已更新日历本「{}」（属性：{}）", next_name, next_type),
                        "calendar_id": cid,
                        "name": next_name,
                        "color": next_color,
                        "calendar_type": next_type,
                        "is_visible": next_vis != 0
                    }))
                }
                "delete_calendar" => {
                    let cid = args.get("calendar_id").and_then(|v| v.as_str()).ok_or("缺少 calendar_id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            let is_def: Option<i64> = tx
                                .query_row(
                                    "SELECT is_default FROM calendars WHERE id=?1 AND user_id=?2",
                                    params![cid, user_id],
                                    |r| r.get(0),
                                )
                                .optional()?;
                            match is_def {
                                None => return Err(ApiError::NotFound("未找到指定日历本")),
                                Some(1) => return Err(ApiError::Forbidden("不能删除系统默认日历")),
                                _ => {}
                            }
                            tx.execute(
                                "DELETE FROM calendar_subscriptions WHERE calendar_id=?1 AND user_id=?2",
                                params![cid, user_id],
                            )?;
                            tx.execute(
                                "DELETE FROM calendar_events WHERE calendar_id=?1 AND user_id=?2",
                                params![cid, user_id],
                            )?;
                            tx.execute("DELETE FROM calendars WHERE id=?1 AND user_id=?2", params![cid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "calendar", "delete", Some(cid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除日历本及其日程"}))
                }
                "list_presets" => {
                    let (subs, seq) = db
                        .read(|tx| Ok(load_subscriptions_json(tx, user_id)?))
                        .map_err(|e| e.message())?;
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": "已列出内置第三方国家节假日订阅源预设与当前已订阅列表",
                        "presets": presets_manifest_json(),
                        "subscriptions": subs
                    }))
                }
                "subscribe_calendar" => {
                    let preset_key = args.get("preset_key").and_then(|v| v.as_str());
                    let url = args.get("url").and_then(|v| v.as_str());
                    let title = args.get("title").or_else(|| args.get("name")).and_then(|v| v.as_str());
                    let color = args.get("color").and_then(|v| v.as_str());
                    let calendar_type = args.get("calendar_type").and_then(|v| v.as_str());
                    let today_d = Local::now().date_naive();
                    let (sub, seq) = subscribe_third_party_calendar_with_fetcher(
                        db,
                        ws,
                        user_id,
                        preset_key,
                        url,
                        title,
                        color,
                        calendar_type,
                        today_d,
                        &fetch_remote_url,
                    )
                    .map_err(|e| e.message())?;
                    let sname = sub["name"].as_str().unwrap_or("订阅日历");
                    let cnt = sub["event_count"].as_i64().unwrap_or(0);
                    let yrs = sub["synced_years"].as_str().unwrap_or("");
                    let ctype = sub["calendar_type"].as_str().unwrap_or("holiday");
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("已订阅并导入「{}」（{} 年共 {} 项，已启用月底自动更新与跨年清理）", sname, yrs, cnt),
                        "calendar_type": ctype,
                        "subscription": sub
                    }))
                }
                "sync_subscription" => {
                    let today_d = Local::now().date_naive();
                    let years = if today_d.month() == 12 && today_d.day() == 31 {
                        vec![today_d.year(), today_d.year() + 1]
                    } else {
                        vec![today_d.year()]
                    };
                    if let Some(sub_id) = args.get("subscription_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                        let (sub, seq) = sync_single_subscription_with_fetcher(
                            db,
                            ws,
                            user_id,
                            sub_id,
                            &years,
                            today_d,
                            false,
                            &fetch_remote_url,
                        )
                        .map_err(|e| e.message())?;
                        Ok(json!({
                            "ok": true,
                            "syncSeq": seq,
                            "summary": format!("已立即同步更新「{}」（共 {} 项）", sub["name"].as_str().unwrap_or("订阅"), sub["event_count"].as_i64().unwrap_or(0)),
                            "subscription": sub
                        }))
                    } else {
                        let subs = db
                            .read(|tx| Ok(load_subscriptions_json(tx, user_id)?))
                            .map_err(|e| e.message())?
                            .0;
                        let mut last_seq = 0u64;
                        let mut synced_names = Vec::new();
                        for s in subs {
                            if let Some(sid) = s["id"].as_str() {
                                if let Ok((u, sq)) = sync_single_subscription_with_fetcher(
                                    db,
                                    ws,
                                    user_id,
                                    sid,
                                    &years,
                                    today_d,
                                    false,
                                    &fetch_remote_url,
                                ) {
                                    last_seq = sq;
                                    synced_names.push(u["name"].as_str().unwrap_or(sid).to_string());
                                }
                            }
                        }
                        Ok(json!({
                            "ok": true,
                            "syncSeq": last_seq,
                            "summary": format!("已同步 {} 个第三方订阅日历", synced_names.len()),
                            "synced": synced_names
                        }))
                    }
                }
                "unsubscribe_calendar" => {
                    let sub_id = args
                        .get("subscription_id")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .ok_or("缺少 subscription_id")?;
                    let seq = delete_subscription(db, ws, user_id, sub_id).map_err(|e| e.message())?;
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": "已取消第三方日历订阅并清理关联日程"
                    }))
                }
                _ => Err(format!("未知的日历操作: {}", action)),
            }
        }

        "manage_countdowns" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            match action {
                "create" => {
                    let ctitle = args.get("title").and_then(|v| v.as_str()).ok_or("缺少倒数日标题")?;
                    let tdate = args.get("target_date").and_then(|v| v.as_str()).ok_or("缺少 target_date")?;
                    let mode = args.get("mode").and_then(|v| v.as_str()).unwrap_or("countdown");
                    let inc = if args.get("include_start_day").and_then(|v| v.as_bool()).unwrap_or(false) {
                        1
                    } else {
                        0
                    };
                    let cal = if args.get("show_in_calendar").and_then(|v| v.as_bool()).unwrap_or(true) {
                        1
                    } else {
                        0
                    };
                    let grad = args.get("cover_gradient").and_then(|v| v.as_str()).unwrap_or("emerald");
                    let note = args.get("note").and_then(|v| v.as_str()).unwrap_or("");
                    let cid = gen_id("cd");
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT INTO countdowns (id, user_id, title, target_date, mode, include_start_day, show_in_calendar, cover_gradient, note, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
                                params![cid, user_id, ctitle, tdate, mode, inc, cal, grad, note, ts, ts],
                            )?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "countdown", "create", Some(&cid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已创建倒数日「{}」", ctitle), "countdown_id": cid}))
                }
                "update" => {
                    let cid = args.get("countdown_id").and_then(|v| v.as_str()).ok_or("缺少 countdown_id")?;
                    let (final_title, seq) = db
                        .mutate(|tx| {
                            let (ct, cd, cm, cn): (String, String, String, String) = tx
                                .query_row(
                                    "SELECT title, target_date, mode, note FROM countdowns WHERE id=?1 AND user_id=?2",
                                    params![cid, user_id],
                                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                                )
                                .optional()?
                                .ok_or_else(|| ApiError::NotFound("未找到倒数日"))?;
                            let nt = args.get("title").and_then(|v| v.as_str()).unwrap_or(&ct).to_string();
                            let nd = args.get("target_date").and_then(|v| v.as_str()).unwrap_or(&cd);
                            let nm = args.get("mode").and_then(|v| v.as_str()).unwrap_or(&cm);
                            let nn = args.get("note").and_then(|v| v.as_str()).unwrap_or(&cn);
                            tx.execute(
                                "UPDATE countdowns SET title=?1, target_date=?2, mode=?3, note=?4, updated_at=?5 WHERE id=?6 AND user_id=?7",
                                params![nt, nd, nm, nn, ts, cid, user_id],
                            )?;
                            Ok(nt)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "countdown", "update", Some(cid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已更新倒数日「{}」", final_title)}))
                }
                "delete" => {
                    let cid = args.get("countdown_id").and_then(|v| v.as_str()).ok_or("缺少 countdown_id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute("DELETE FROM countdowns WHERE id=?1 AND user_id=?2", params![cid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "countdown", "delete", Some(cid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除倒数日"}))
                }
                _ => Err(format!("未知的倒数日操作: {}", action)),
            }
        }

        "manage_sticky_and_stats" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("");
            match action {
                "create_sticky" => {
                    let stitle = args.get("title").and_then(|v| v.as_str()).unwrap_or("新便签");
                    let scontent = args.get("content").and_then(|v| v.as_str()).unwrap_or("");
                    let paper = args.get("paper_color").and_then(|v| v.as_str()).unwrap_or("yellow");
                    let ck: Vec<Value> = args
                        .get("checklist")
                        .and_then(|v| v.as_array())
                        .map(|a| {
                            a.iter()
                                .enumerate()
                                .filter_map(|(i, s)| s.as_str().map(|t| json!({"id": format!("sc_{}", i), "title": t, "done": false})))
                                .collect()
                        })
                        .unwrap_or_default();
                    let sid = gen_id("stk");
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute(
                                "INSERT INTO sticky_notes (id, user_id, title, content, paper_color, checklist_json, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                                params![sid, user_id, stitle, scontent, paper, json!(ck).to_string(), ts, ts],
                            )?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "sticky", "create", Some(&sid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已创建便签「{}」", stitle), "sticky_id": sid}))
                }
                "update_sticky" => {
                    let sid = args.get("sticky_id").and_then(|v| v.as_str()).ok_or("缺少 sticky_id")?;
                    let (final_title, seq) = db
                        .mutate(|tx| {
                            let (ct, cc, cp): (String, String, String) = tx
                                .query_row(
                                    "SELECT title, content, paper_color FROM sticky_notes WHERE id=?1 AND user_id=?2",
                                    params![sid, user_id],
                                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                                )
                                .optional()?
                                .ok_or_else(|| ApiError::NotFound("未找到便签"))?;
                            let nt = args.get("title").and_then(|v| v.as_str()).unwrap_or(&ct).to_string();
                            let nc = args.get("content").and_then(|v| v.as_str()).unwrap_or(&cc);
                            let np = args.get("paper_color").and_then(|v| v.as_str()).unwrap_or(&cp);
                            tx.execute(
                                "UPDATE sticky_notes SET title=?1, content=?2, paper_color=?3, updated_at=?4 WHERE id=?5 AND user_id=?6",
                                params![nt, nc, np, ts, sid, user_id],
                            )?;
                            Ok(nt)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "sticky", "update", Some(sid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": format!("已更新便签「{}」", final_title)}))
                }
                "delete_sticky" => {
                    let sid = args.get("sticky_id").and_then(|v| v.as_str()).ok_or("缺少 sticky_id")?;
                    let ((), seq) = db
                        .mutate(|tx| {
                            tx.execute("DELETE FROM sticky_notes WHERE id=?1 AND user_id=?2", params![sid, user_id])?;
                            Ok(())
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "sticky", "delete", Some(sid), seq);
                    Ok(json!({"ok": true, "syncSeq": seq, "summary": "已删除便签"}))
                }
                "get_stats" => {
                    let (mut stats, seq) = db
                        .read(|tx| Ok(compute_overview_stats(tx, user_id)))
                        .map_err(|e| e.message())?;
                    if let Some(obj) = stats.as_object_mut() {
                        obj.insert("ok".into(), json!(true));
                        obj.insert("syncSeq".into(), json!(seq));
                        obj.insert("summary".into(), json!("已读取效率统计与成就概览"));
                    }
                    Ok(stats)
                }
                _ => Err(format!("未知的便签/统计操作: {}", action)),
            }
        }

        "manage_preferences" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("get");
            match action {
                "get" => {
                    let (prefs, seq) = db
                        .read(|tx| Ok(Db::get_setting_val(tx, user_id, "app_preferences", json!({}))))
                        .map_err(|e| e.message())?;
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": "已读取全局偏好与通知提醒设置",
                        "preferences": prefs
                    }))
                }
                "update" => {
                    let allowed_keys = [
                        "scheduleNotifyEnabled",
                        "scheduleNotifyMode",
                        "scheduleLeadMinutes",
                        "scheduleNotifySound",
                        "taskNotifyEnabled",
                        "theme",
                        "accent",
                        "weekStart",
                        "showLunar",
                    ];
                    let (updated, seq) = db
                        .mutate(|tx| {
                            let mut cur = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));
                            if let (Some(dst), Some(src)) = (cur.as_object_mut(), args.as_object()) {
                                for k in &allowed_keys {
                                    if let Some(v) = src.get(*k) {
                                        if *k == "scheduleLeadMinutes" {
                                            if let Some(mins) = v.as_i64() {
                                                dst.insert((*k).to_string(), json!(mins.clamp(1, 1440)));
                                            }
                                        } else {
                                            dst.insert((*k).to_string(), v.clone());
                                        }
                                    }
                                }
                            }
                            Db::set_setting_val(tx, user_id, "app_preferences", &cur)?;
                            Ok(cur)
                        })
                        .map_err(|e| e.message())?;
                    ws.broadcast(user_id, "settings", "update", None, seq);
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": "已更新全局偏好与日程通知提醒设置",
                        "preferences": updated
                    }))
                }
                _ => Err(format!("未知的偏好设置操作: {}", action)),
            }
        }

        "manage_backup" => {
            let action = args.get("action").and_then(|v| v.as_str()).unwrap_or("export_snapshot");
            match action {
                "export_snapshot" => {
                    let (snapshot, seq) = db
                        .read(|tx| export_workspace_snapshot(tx, user_id, Db::get_sync_seq(tx)))
                        .map_err(|e| e.message())?;
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": "已导出当前账户全量工作区快照",
                        "backup": snapshot
                    }))
                }
                "import_snapshot" => {
                    let mode = args.get("mode").and_then(|v| v.as_str()).unwrap_or("merge");
                    let payload = args.get("backup").unwrap_or(args);
                    let (counts, seq) =
                        import_workspace_snapshot(db, ws, user_id, payload, mode).map_err(|e| e.message())?;
                    Ok(json!({
                        "ok": true,
                        "syncSeq": seq,
                        "summary": format!("已按 {} 模式完成全量工作区导入同步", if mode.eq_ignore_ascii_case("replace") { "完全覆盖" } else { "智能合并" }),
                        "imported": counts
                    }))
                }
                _ => Err(format!("未知的备份迁移操作: {}", action)),
            }
        }

        _ => Err(format!("Unknown MCP tool: {}", name)),
    }
}
