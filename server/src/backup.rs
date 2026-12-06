use rusqlite::{params, Connection, OptionalExtension, Transaction};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};

use crate::db::{gen_id, normalize_calendar_type, normalize_quadrant, now_iso, ApiError, Db};
use crate::ws::WsHub;

const BACKUP_FORMAT: &str = "laplace-list-backup";
const BACKUP_VERSION: &str = "2.1.0";

fn val_i64(v: &Value, key: &str, default: i64) -> i64 {
    match v.get(key) {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(default),
        Some(Value::Bool(b)) => {
            if *b {
                1
            } else {
                0
            }
        }
        Some(Value::String(s)) => s.parse::<i64>().unwrap_or(default),
        _ => default,
    }
}

fn val_bool_i64(v: &Value, key: &str, default: bool) -> i64 {
    match v.get(key) {
        Some(Value::Bool(b)) => {
            if *b {
                1
            } else {
                0
            }
        }
        Some(Value::Number(n)) => {
            if n.as_i64().unwrap_or(0) != 0 {
                1
            } else {
                0
            }
        }
        _ => {
            if default {
                1
            } else {
                0
            }
        }
    }
}

fn val_str(v: &Value, key: &str, default: &str) -> String {
    v.get(key)
        .and_then(|x| x.as_str())
        .unwrap_or(default)
        .to_string()
}

fn val_opt_str(v: &Value, key: &str) -> Option<String> {
    v.get(key)
        .and_then(|x| x.as_str())
        .map(|s| s.to_string())
        .filter(|s| !s.is_empty())
}

fn val_json_str(v: &Value, keys: &[&str], fallback: &str) -> String {
    for k in keys {
        if let Some(raw) = v.get(*k) {
            if raw.is_null() {
                continue;
            }
            if let Some(s) = raw.as_str() {
                return s.to_string();
            }
            return raw.to_string();
        }
    }
    fallback.to_string()
}

fn val_opt_json_str(v: &Value, keys: &[&str]) -> Option<String> {
    for k in keys {
        if let Some(raw) = v.get(*k) {
            if raw.is_null() {
                continue;
            }
            if let Some(s) = raw.as_str() {
                if !s.is_empty() {
                    return Some(s.to_string());
                }
                continue;
            }
            return Some(raw.to_string());
        }
    }
    None
}

fn has_valid_backup_shape(b: &Value) -> bool {
    let Some(obj) = b.as_object() else {
        return false;
    };
    if obj.get("format").and_then(|v| v.as_str()) == Some(BACKUP_FORMAT) {
        return true;
    }
    for k in [
        "tasks",
        "lists",
        "folders",
        "calendarEvents",
        "calendars",
        "calendarSubscriptions",
        "tags",
        "filters",
        "countdowns",
        "stickyNotes",
    ] {
        if obj.get(k).map(|v| v.is_array()).unwrap_or(false) {
            return true;
        }
    }
    false
}

/// Exports the full workspace snapshot for `user_id` (excluding `api_keys` and transient logs) inside an MVCC WAL read snapshot.
pub fn export_workspace_snapshot(tx: &Transaction<'_>, user_id: &str, seq: u64) -> Result<Value, ApiError> {
    let prefs = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));

    let folders: Vec<Value> = tx
        .prepare("SELECT id, name, icon, color, sort_order, is_collapsed, created_at, updated_at FROM folders WHERE user_id=?1 ORDER BY sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "name": r.get::<_, String>(1)?,
                "icon": r.get::<_, Option<String>>(2)?,
                "color": r.get::<_, Option<String>>(3)?,
                "sort_order": r.get::<_, i64>(4)?,
                "is_collapsed": r.get::<_, i64>(5)?,
                "created_at": r.get::<_, String>(6)?,
                "updated_at": r.get::<_, String>(7)?,
            }))
        })?
        .flatten()
        .collect();

    let lists: Vec<Value> = tx
        .prepare("SELECT id, folder_id, name, icon, color, kind, view_mode, sort_order, is_archived, is_inbox, created_at, updated_at FROM lists WHERE user_id=?1 AND is_inbox=0 AND id!='inbox' AND kind!='note' ORDER BY sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "folder_id": r.get::<_, Option<String>>(1)?,
                "name": r.get::<_, String>(2)?,
                "icon": r.get::<_, Option<String>>(3)?,
                "color": r.get::<_, Option<String>>(4)?,
                "kind": r.get::<_, String>(5)?,
                "view_mode": r.get::<_, String>(6)?,
                "sort_order": r.get::<_, i64>(7)?,
                "is_archived": r.get::<_, i64>(8)?,
                "is_inbox": r.get::<_, i64>(9)?,
                "created_at": r.get::<_, String>(10)?,
                "updated_at": r.get::<_, String>(11)?,
            }))
        })?
        .flatten()
        .collect();

    let sections: Vec<Value> = tx
        .prepare("SELECT id, list_id, name, sort_order, is_collapsed, created_at, updated_at FROM sections WHERE user_id=?1 ORDER BY sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "list_id": r.get::<_, Option<String>>(1)?,
                "name": r.get::<_, String>(2)?,
                "sort_order": r.get::<_, i64>(3)?,
                "is_collapsed": r.get::<_, i64>(4)?,
                "created_at": r.get::<_, String>(5)?,
                "updated_at": r.get::<_, String>(6)?,
            }))
        })?
        .flatten()
        .collect();

    let tags: Vec<Value> = tx
        .prepare("SELECT id, name, parent_id, color, sort_order, created_at, updated_at FROM tags WHERE user_id=?1 ORDER BY sort_order ASC, name ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "name": r.get::<_, String>(1)?,
                "parent_id": r.get::<_, Option<String>>(2)?,
                "color": r.get::<_, Option<String>>(3)?,
                "sort_order": r.get::<_, i64>(4)?,
                "created_at": r.get::<_, String>(5)?,
                "updated_at": r.get::<_, String>(6)?,
            }))
        })?
        .flatten()
        .collect();

    let tasks: Vec<Value> = tx
        .prepare("SELECT id, list_id, section_id, parent_id, title, content, kind, status, priority, is_pinned, start_date, due_date, is_all_day, time_zone, reminders_json, repeat_rule_json, checklist_json, tags_json, attachments_json, sort_order, completed_at, created_at, updated_at, quadrant FROM tasks WHERE user_id=?1 AND kind='task' ORDER BY sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            let reminders: Value = serde_json::from_str(&r.get::<_, String>(14)?).unwrap_or(json!([]));
            let repeat_rule: Value = r
                .get::<_, Option<String>>(15)?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or(Value::Null);
            let checklist: Value = serde_json::from_str(&r.get::<_, String>(16)?).unwrap_or(json!([]));
            let tgs: Value = serde_json::from_str(&r.get::<_, String>(17)?).unwrap_or(json!([]));
            let attachments: Value = serde_json::from_str(&r.get::<_, String>(18)?).unwrap_or(json!([]));
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "list_id": r.get::<_, Option<String>>(1)?,
                "section_id": r.get::<_, Option<String>>(2)?,
                "parent_id": r.get::<_, Option<String>>(3)?,
                "title": r.get::<_, String>(4)?,
                "content": r.get::<_, String>(5)?,
                "kind": r.get::<_, String>(6)?,
                "status": r.get::<_, String>(7)?,
                "priority": r.get::<_, i64>(8)?,
                "quadrant": r.get::<_, Option<String>>(23)?,
                "is_pinned": r.get::<_, i64>(9)? == 1,
                "start_date": r.get::<_, Option<String>>(10)?,
                "due_date": r.get::<_, Option<String>>(11)?,
                "is_all_day": r.get::<_, i64>(12)? == 1,
                "time_zone": r.get::<_, Option<String>>(13)?,
                "reminders": reminders,
                "repeatRule": repeat_rule,
                "checklist": checklist,
                "tags": tgs,
                "attachments": attachments,
                "sort_order": r.get::<_, i64>(19)?,
                "completed_at": r.get::<_, Option<String>>(20)?,
                "created_at": r.get::<_, String>(21)?,
                "updated_at": r.get::<_, String>(22)?,
            }))
        })?
        .flatten()
        .collect();

    let filters: Vec<Value> = tx
        .prepare("SELECT id, name, icon, color, rules_json, sort_order, created_at, updated_at FROM filters WHERE user_id=?1 ORDER BY sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            let rules: Value = serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or(json!({}));
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "name": r.get::<_, String>(1)?,
                "icon": r.get::<_, Option<String>>(2)?,
                "color": r.get::<_, Option<String>>(3)?,
                "rules": rules,
                "sort_order": r.get::<_, i64>(5)?,
                "created_at": r.get::<_, String>(6)?,
                "updated_at": r.get::<_, String>(7)?,
            }))
        })?
        .flatten()
        .collect();

    let matrix_views: Vec<Value> = tx
        .prepare("SELECT id, name, quadrants_json, sort_order, is_default, created_at, updated_at FROM matrix_views WHERE user_id=?1 ORDER BY sort_order ASC")?
        .query_map(params![user_id], |r| {
            let quadrants: Value = serde_json::from_str(&r.get::<_, String>(2)?).unwrap_or(json!({}));
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "name": r.get::<_, String>(1)?,
                "quadrants": quadrants,
                "sort_order": r.get::<_, i64>(3)?,
                "is_default": r.get::<_, i64>(4)?,
                "created_at": r.get::<_, String>(5)?,
                "updated_at": r.get::<_, String>(6)?,
            }))
        })?
        .flatten()
        .collect();

    let countdowns: Vec<Value> = tx
        .prepare("SELECT id, title, target_date, mode, include_start_day, is_birthday, birth_year, is_lunar, repeat_type, cover_gradient, cover_image, tape_color, note, show_in_calendar, sort_order, created_at, updated_at FROM countdowns WHERE user_id=?1 ORDER BY sort_order ASC, target_date ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "title": r.get::<_, String>(1)?,
                "target_date": r.get::<_, String>(2)?,
                "mode": r.get::<_, String>(3)?,
                "include_start_day": r.get::<_, i64>(4)?,
                "is_birthday": r.get::<_, i64>(5)?,
                "birth_year": r.get::<_, Option<i64>>(6)?,
                "is_lunar": r.get::<_, i64>(7)?,
                "repeat_type": r.get::<_, String>(8)?,
                "cover_gradient": r.get::<_, String>(9)?,
                "cover_image": r.get::<_, Option<String>>(10)?,
                "tape_color": r.get::<_, String>(11)?,
                "note": r.get::<_, String>(12)?,
                "show_in_calendar": r.get::<_, i64>(13)?,
                "sort_order": r.get::<_, i64>(14)?,
                "created_at": r.get::<_, String>(15)?,
                "updated_at": r.get::<_, String>(16)?,
            }))
        })?
        .flatten()
        .collect();

    let sticky_notes: Vec<Value> = tx
        .prepare("SELECT id, title, content, paper_color, checklist_json, x, y, width, height, is_pinned, list_id, created_at, updated_at FROM sticky_notes WHERE user_id=?1 ORDER BY created_at DESC")?
        .query_map(params![user_id], |r| {
            let ck: Value = serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or(json!([]));
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "title": r.get::<_, String>(1)?,
                "content": r.get::<_, String>(2)?,
                "paper_color": r.get::<_, String>(3)?,
                "checklist": ck,
                "x": r.get::<_, i64>(5)?,
                "y": r.get::<_, i64>(6)?,
                "width": r.get::<_, i64>(7)?,
                "height": r.get::<_, i64>(8)?,
                "is_pinned": r.get::<_, i64>(9)?,
                "list_id": r.get::<_, Option<String>>(10)?,
                "created_at": r.get::<_, String>(11)?,
                "updated_at": r.get::<_, String>(12)?,
            }))
        })?
        .flatten()
        .collect();

    let calendars: Vec<Value> = tx
        .prepare("SELECT id, name, color, is_default, is_visible, sort_order, COALESCE(is_subscribed, 0), subscription_id, COALESCE(NULLIF(calendar_type, ''), CASE WHEN COALESCE(is_subscribed, 0) = 1 THEN 'holiday' ELSE 'normal' END), created_at, updated_at FROM calendars WHERE user_id=?1 ORDER BY is_default DESC, sort_order ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            let is_sub = r.get::<_, i64>(6)?;
            let raw_type = r.get::<_, Option<String>>(8)?;
            let cal_type = normalize_calendar_type(raw_type.as_deref(), is_sub != 0);
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "name": r.get::<_, String>(1)?,
                "color": r.get::<_, String>(2)?,
                "calendar_type": cal_type,
                "is_default": r.get::<_, i64>(3)?,
                "is_visible": r.get::<_, i64>(4)?,
                "sort_order": r.get::<_, i64>(5)?,
                "is_subscribed": is_sub,
                "subscription_id": r.get::<_, Option<String>>(7)?,
                "created_at": r.get::<_, String>(9)?,
                "updated_at": r.get::<_, String>(10)?,
            }))
        })?
        .flatten()
        .collect();

    let calendar_events: Vec<Value> = tx
        .prepare("SELECT id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, created_at, updated_at FROM calendar_events WHERE user_id=?1 AND is_deleted=0 ORDER BY start_at ASC, created_at ASC")?
        .query_map(params![user_id], |r| {
            let rep: Value = r
                .get::<_, Option<String>>(8)?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or(Value::Null);
            let rems: Value = serde_json::from_str(&r.get::<_, String>(9)?).unwrap_or(json!([]));
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "calendar_id": r.get::<_, String>(1)?,
                "title": r.get::<_, String>(2)?,
                "location": r.get::<_, String>(3)?,
                "notes": r.get::<_, String>(4)?,
                "start_at": r.get::<_, String>(5)?,
                "end_at": r.get::<_, String>(6)?,
                "is_all_day": r.get::<_, i64>(7)? == 1,
                "repeatRule": rep,
                "reminders": rems,
                "created_at": r.get::<_, String>(10)?,
                "updated_at": r.get::<_, String>(11)?,
            }))
        })?
        .flatten()
        .collect();

    let calendar_subscriptions: Vec<Value> = tx
        .prepare("SELECT id, calendar_id, name, url, COALESCE(preset_key,''), color, enabled, COALESCE(synced_years,''), COALESCE(event_count,0), last_synced_at, COALESCE(last_month_end_key,''), COALESCE(last_jan1_cleanup_year,0), COALESCE(last_error,''), created_at FROM calendar_subscriptions WHERE user_id=?1 ORDER BY created_at ASC")?
        .query_map(params![user_id], |r| {
            Ok(json!({
                "id": r.get::<_, String>(0)?,
                "calendar_id": r.get::<_, Option<String>>(1)?,
                "name": r.get::<_, String>(2)?,
                "url": r.get::<_, String>(3)?,
                "preset_key": r.get::<_, String>(4)?,
                "color": r.get::<_, String>(5)?,
                "enabled": r.get::<_, i64>(6)? != 0,
                "synced_years": r.get::<_, String>(7)?,
                "event_count": r.get::<_, i64>(8)?,
                "last_synced_at": r.get::<_, Option<String>>(9)?,
                "last_month_end_key": r.get::<_, String>(10)?,
                "last_jan1_cleanup_year": r.get::<_, i64>(11)?,
                "last_error": r.get::<_, String>(12)?,
                "created_at": r.get::<_, String>(13)?,
            }))
        })?
        .flatten()
        .collect();

    Ok(json!({
        "format": BACKUP_FORMAT,
        "version": BACKUP_VERSION,
        "exportedAt": now_iso(),
        "serverVersion": "2.0.0",
        "syncSeq": seq,
        "counts": {
            "folders": folders.len(),
            "lists": lists.len(),
            "sections": sections.len(),
            "tags": tags.len(),
            "tasks": tasks.len(),
            "filters": filters.len(),
            "matrixViews": matrix_views.len(),
            "countdowns": countdowns.len(),
            "stickyNotes": sticky_notes.len(),
            "calendars": calendars.len(),
            "calendarEvents": calendar_events.len(),
            "calendarSubscriptions": calendar_subscriptions.len()
        },
        "preferences": prefs,
        "folders": folders,
        "lists": lists,
        "sections": sections,
        "tags": tags,
        "tasks": tasks,
        "filters": filters,
        "matrixViews": matrix_views,
        "countdowns": countdowns,
        "stickyNotes": sticky_notes,
        "calendars": calendars,
        "calendarEvents": calendar_events,
        "calendarSubscriptions": calendar_subscriptions
    }))
}

/// Ensures an incoming entity ID never collides with a row owned by a DIFFERENT user in multi-user SQLite.
fn claim_or_remap_id(
    tx: &Connection,
    table: &str,
    incoming_id: &str,
    prefix: &str,
    user_id: &str,
) -> rusqlite::Result<String> {
    let sql = format!("SELECT user_id FROM {} WHERE id = ?1", table);
    let existing_owner: Option<String> = tx.query_row(&sql, params![incoming_id], |r| r.get(0)).optional()?;
    match existing_owner {
        Some(owner) if owner != user_id => Ok(gen_id(prefix)),
        _ => Ok(incoming_id.to_string()),
    }
}

/// Atomically imports a full workspace snapshot into `user_id`'s isolated workspace inside a single `BEGIN IMMEDIATE` transaction.
/// - `mode == "replace"`: replaces ONLY `user_id`'s workspace rows while preserving all other users & `api_keys`.
/// - `mode == "merge"`: idempotently merges records by ID for `user_id`, remapping any cross-user colliding IDs safely.
pub fn import_workspace_snapshot(
    db: &Db,
    ws: &WsHub,
    user_id: &str,
    payload: &Value,
    mode: &str,
) -> Result<(Value, u64), ApiError> {
    if !has_valid_backup_shape(payload) {
        return Err(ApiError::BadRequest(
            "INVALID_BACKUP",
            "备份文件格式无效：未检测到 LaPlace List 数据结构".to_string(),
        ));
    }

    let replace_mode = mode.eq_ignore_ascii_case("replace");
    let ts = now_iso();

    let (counts, seq) = db.mutate(|tx| {
        if replace_mode {
            tx.execute("DELETE FROM calendar_subscriptions WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM calendar_events WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM calendars WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM sticky_notes WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM countdowns WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM matrix_views WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM filters WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM tasks WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM sections WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM lists WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM folders WHERE user_id=?1", params![user_id])?;
            tx.execute("DELETE FROM tags WHERE user_id=?1", params![user_id])?;
        }

        // 1. Preferences
        if let Some(incoming_prefs) = payload.get("preferences").and_then(|v| v.as_object()) {
            let mut next_prefs = if replace_mode {
                serde_json::Map::new()
            } else {
                Db::get_setting_val(tx, user_id, "app_preferences", json!({}))
                    .as_object()
                    .cloned()
                    .unwrap_or_default()
            };
            for (k, v) in incoming_prefs {
                next_prefs.insert(k.clone(), v.clone());
            }
            Db::set_setting_val(tx, user_id, "app_preferences", &Value::Object(next_prefs))?;
        }

        // 2. Folders
        let folders_arr = payload.get("folders").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut folder_id_map: HashMap<String, String> = HashMap::new();
        let mut folders_cnt = 0usize;
        for f in &folders_arr {
            let raw_fid = val_opt_str(f, "id").unwrap_or_else(|| gen_id("fld"));
            let fid = claim_or_remap_id(tx, "folders", &raw_fid, "fld", user_id)?;
            folder_id_map.insert(raw_fid, fid.clone());
            let name = val_str(f, "name", "未命名文件夹");
            let icon = f.get("icon").and_then(|v| v.as_str()).unwrap_or("folder.fill");
            let color = f.get("color").and_then(|v| v.as_str()).unwrap_or("#36A185");
            let sort_order = val_i64(f, "sort_order", 0);
            let is_collapsed = val_i64(f, "is_collapsed", 0);
            let ca = val_opt_str(f, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(f, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO folders (id, user_id, name, icon, color, sort_order, is_collapsed, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
                 ON CONFLICT(id) DO UPDATE SET
                   name=excluded.name, icon=excluded.icon, color=excluded.color,
                   sort_order=excluded.sort_order, is_collapsed=excluded.is_collapsed, updated_at=excluded.updated_at",
                params![fid, user_id, name, icon, color, sort_order, is_collapsed, ca, ua],
            )?;
            folders_cnt += 1;
        }

        // 3. Lists (skip legacy 'inbox')
        let lists_arr = payload.get("lists").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut list_id_map: HashMap<String, String> = HashMap::new();
        let mut lists_cnt = 0usize;
        for l in &lists_arr {
            let raw_lid = val_opt_str(l, "id").unwrap_or_else(|| gen_id("lst"));
            let is_inbox = val_i64(l, "is_inbox", 0);
            let kind = val_str(l, "kind", "task");
            if raw_lid == "inbox" || is_inbox == 1 || kind == "note" {
                continue;
            }
            let lid = claim_or_remap_id(tx, "lists", &raw_lid, "lst", user_id)?;
            list_id_map.insert(raw_lid, lid.clone());
            let mapped_fid = val_opt_str(l, "folder_id").map(|f| folder_id_map.get(&f).cloned().unwrap_or(f));
            let folder_id = Db::resolve_valid_folder(tx, user_id, mapped_fid.as_deref())?;
            let name = val_str(l, "name", "未命名清单");
            let icon = l.get("icon").and_then(|v| v.as_str()).unwrap_or("list.bullet");
            let color = l.get("color").and_then(|v| v.as_str()).unwrap_or("#36A185");
            let view_mode = val_str(l, "view_mode", "list");
            let sort_order = val_i64(l, "sort_order", 0);
            let is_archived = val_i64(l, "is_archived", 0);
            let ca = val_opt_str(l, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(l, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO lists (id, user_id, folder_id, name, icon, color, kind, view_mode, sort_order, is_archived, is_inbox, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 0, ?11, ?12)
                 ON CONFLICT(id) DO UPDATE SET
                   folder_id=excluded.folder_id, name=excluded.name, icon=excluded.icon, color=excluded.color,
                   kind=excluded.kind, view_mode=excluded.view_mode, sort_order=excluded.sort_order,
                   is_archived=excluded.is_archived, updated_at=excluded.updated_at",
                params![lid, user_id, folder_id, name, icon, color, kind, view_mode, sort_order, is_archived, ca, ua],
            )?;
            lists_cnt += 1;
        }

        // 4. Sections
        let sections_arr = payload.get("sections").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut section_id_map: HashMap<String, String> = HashMap::new();
        let mut sections_cnt = 0usize;
        for s in &sections_arr {
            let raw_sid = val_opt_str(s, "id").unwrap_or_else(|| gen_id("sec"));
            let sid = claim_or_remap_id(tx, "sections", &raw_sid, "sec", user_id)?;
            section_id_map.insert(raw_sid, sid.clone());
            let mapped_lid = val_opt_str(s, "list_id").map(|l| list_id_map.get(&l).cloned().unwrap_or(l));
            let (valid_lid, _) = Db::resolve_valid_list_and_section(tx, user_id, mapped_lid.as_deref(), None)?;
            let name = val_str(s, "name", "默认分组");
            let sort_order = val_i64(s, "sort_order", 0);
            let is_collapsed = val_i64(s, "is_collapsed", 0);
            let ca = val_opt_str(s, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(s, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO sections (id, user_id, list_id, name, sort_order, is_collapsed, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
                 ON CONFLICT(id) DO UPDATE SET
                   list_id=excluded.list_id, name=excluded.name, sort_order=excluded.sort_order,
                   is_collapsed=excluded.is_collapsed, updated_at=excluded.updated_at",
                params![sid, user_id, valid_lid, name, sort_order, is_collapsed, ca, ua],
            )?;
            sections_cnt += 1;
        }

        // 5. Tags (deduplicated per-user on UNIQUE(user_id, name) + two-pass parent_id link)
        let tags_arr = payload.get("tags").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut tag_id_map: HashMap<String, String> = HashMap::new();
        let mut tag_parent_links: Vec<(String, String)> = Vec::new();
        let mut tags_cnt = 0usize;
        for tg in &tags_arr {
            let incoming_id = val_opt_str(tg, "id").unwrap_or_else(|| gen_id("tag"));
            let name = val_str(tg, "name", "").trim().to_string();
            if name.is_empty() {
                continue;
            }
            let color = tg.get("color").and_then(|v| v.as_str()).unwrap_or("#4772FA");
            let sort_order = val_i64(tg, "sort_order", 0);
            let ca = val_opt_str(tg, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(tg, "updated_at").unwrap_or_else(|| ts.clone());

            let existing_by_name: Option<String> = tx
                .query_row(
                    "SELECT id FROM tags WHERE user_id=?1 AND name=?2",
                    params![user_id, name],
                    |r| r.get(0),
                )
                .optional()?;
            let target_id = match existing_by_name {
                Some(eid) => eid,
                None => claim_or_remap_id(tx, "tags", &incoming_id, "tag", user_id)?,
            };
            tag_id_map.insert(incoming_id.clone(), target_id.clone());
            if let Some(pid) = val_opt_str(tg, "parent_id") {
                tag_parent_links.push((target_id.clone(), pid));
            }

            tx.execute(
                "INSERT INTO tags (id, user_id, name, parent_id, color, sort_order, created_at, updated_at)
                 VALUES (?1, ?2, ?3, NULL, ?4, ?5, ?6, ?7)
                 ON CONFLICT(id) DO UPDATE SET
                   name=excluded.name, color=excluded.color, sort_order=excluded.sort_order, updated_at=excluded.updated_at",
                params![target_id, user_id, name, color, sort_order, ca, ua],
            )?;
            tags_cnt += 1;
        }
        for (target_id, raw_parent) in tag_parent_links {
            let mapped_parent = tag_id_map.get(&raw_parent).cloned().unwrap_or(raw_parent);
            if mapped_parent == target_id {
                continue;
            }
            let exists: bool = tx
                .query_row(
                    "SELECT 1 FROM tags WHERE id=?1 AND user_id=?2",
                    params![mapped_parent, user_id],
                    |_| Ok(true),
                )
                .optional()?
                .unwrap_or(false);
            if exists {
                let _ = tx.execute(
                    "UPDATE tags SET parent_id=?1 WHERE id=?2 AND user_id=?3",
                    params![mapped_parent, target_id, user_id],
                );
            }
        }

        // 6. Tasks (two-pass so subtasks never fail parent_id FK regardless of order)
        let tasks_arr = payload.get("tasks").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut task_id_map: HashMap<String, String> = HashMap::new();
        let mut task_parent_links: Vec<(String, String)> = Vec::new();
        let mut tasks_cnt = 0usize;
        for t in &tasks_arr {
            let kind = val_str(t, "kind", "task");
            if kind == "note" {
                continue;
            }
            let raw_tid = val_opt_str(t, "id").unwrap_or_else(|| gen_id("tsk"));
            let tid = claim_or_remap_id(tx, "tasks", &raw_tid, "tsk", user_id)?;
            task_id_map.insert(raw_tid, tid.clone());
            let mapped_lid = val_opt_str(t, "list_id").map(|l| list_id_map.get(&l).cloned().unwrap_or(l));
            let mapped_sid = val_opt_str(t, "section_id").map(|s| section_id_map.get(&s).cloned().unwrap_or(s));
            let (valid_lid, valid_sid) = Db::resolve_valid_list_and_section(
                tx,
                user_id,
                mapped_lid.as_deref(),
                mapped_sid.as_deref(),
            )?;
            if let Some(pid) = val_opt_str(t, "parent_id") {
                task_parent_links.push((tid.clone(), pid));
            }
            let title = val_str(t, "title", "未命名任务");
            let content = val_str(t, "content", "");
            let status = val_str(t, "status", "todo");
            let priority = val_i64(t, "priority", 0);
            let quadrant = normalize_quadrant(val_opt_str(t, "quadrant").as_deref()).map(|s| s.to_string());
            let is_pinned = val_bool_i64(t, "is_pinned", false);
            let start_date = val_opt_str(t, "start_date");
            let due_date = val_opt_str(t, "due_date");
            let is_all_day = val_bool_i64(t, "is_all_day", true);
            let time_zone = val_str(t, "time_zone", "Asia/Shanghai");
            let reminders_json = val_json_str(t, &["reminders", "reminders_json"], "[]");
            let repeat_rule_json = val_opt_json_str(t, &["repeatRule", "repeat_rule", "repeat_rule_json"]);
            let checklist_json = val_json_str(t, &["checklist", "checklist_json"], "[]");
            let tags_json = val_json_str(t, &["tags", "tags_json"], "[]");
            let attachments_json = val_json_str(t, &["attachments", "attachments_json"], "[]");
            let sort_order = val_i64(t, "sort_order", 0);
            let completed_at = val_opt_str(t, "completed_at");
            let ca = val_opt_str(t, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(t, "updated_at").unwrap_or_else(|| ts.clone());

            tx.execute(
                "INSERT INTO tasks (id, user_id, list_id, section_id, parent_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, time_zone, reminders_json, repeat_rule_json, checklist_json, tags_json, attachments_json, sort_order, completed_at, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, NULL, ?5, ?6, 'task', ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23)
                 ON CONFLICT(id) DO UPDATE SET
                   list_id=excluded.list_id, section_id=excluded.section_id, title=excluded.title,
                   content=excluded.content, status=excluded.status, priority=excluded.priority, quadrant=excluded.quadrant,
                   is_pinned=excluded.is_pinned, start_date=excluded.start_date, due_date=excluded.due_date,
                   is_all_day=excluded.is_all_day, time_zone=excluded.time_zone, reminders_json=excluded.reminders_json,
                   repeat_rule_json=excluded.repeat_rule_json, checklist_json=excluded.checklist_json,
                   tags_json=excluded.tags_json, attachments_json=excluded.attachments_json,
                   sort_order=excluded.sort_order, completed_at=excluded.completed_at, updated_at=excluded.updated_at",
                params![
                    tid, user_id, valid_lid, valid_sid, title, content, status, priority, quadrant, is_pinned,
                    start_date, due_date, is_all_day, time_zone, reminders_json, repeat_rule_json,
                    checklist_json, tags_json, attachments_json, sort_order, completed_at, ca, ua
                ],
            )?;
            tasks_cnt += 1;
        }
        for (tid, raw_pid) in task_parent_links {
            let pid = task_id_map.get(&raw_pid).cloned().unwrap_or(raw_pid);
            if pid == tid {
                continue;
            }
            let parent_exists: bool = tx
                .query_row(
                    "SELECT 1 FROM tasks WHERE id=?1 AND user_id=?2",
                    params![pid, user_id],
                    |_| Ok(true),
                )
                .optional()?
                .unwrap_or(false);
            if parent_exists {
                let _ = tx.execute(
                    "UPDATE tasks SET parent_id=?1 WHERE id=?2 AND user_id=?3",
                    params![pid, tid, user_id],
                );
            }
        }

        // 7. Filters
        let filters_arr = payload.get("filters").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut filters_cnt = 0usize;
        for f in &filters_arr {
            let raw_fid = val_opt_str(f, "id").unwrap_or_else(|| gen_id("flt"));
            let fid = claim_or_remap_id(tx, "filters", &raw_fid, "flt", user_id)?;
            let name = val_str(f, "name", "未命名过滤");
            let icon = f.get("icon").and_then(|v| v.as_str()).unwrap_or("line.3.horizontal.decrease");
            let color = f.get("color").and_then(|v| v.as_str()).unwrap_or("#4772FA");
            let rules_json = val_json_str(f, &["rules", "rules_json"], "{}");
            let sort_order = val_i64(f, "sort_order", 0);
            let ca = val_opt_str(f, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(f, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO filters (id, user_id, name, icon, color, rules_json, sort_order, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
                 ON CONFLICT(id) DO UPDATE SET
                   name=excluded.name, icon=excluded.icon, color=excluded.color, rules_json=excluded.rules_json,
                   sort_order=excluded.sort_order, updated_at=excluded.updated_at",
                params![fid, user_id, name, icon, color, rules_json, sort_order, ca, ua],
            )?;
            filters_cnt += 1;
        }

        // 8. Matrix Views
        let matrix_arr = payload
            .get("matrixViews")
            .or_else(|| payload.get("matrix_views"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let mut matrix_cnt = 0usize;
        for m in &matrix_arr {
            let raw_mid = val_opt_str(m, "id").unwrap_or_else(|| gen_id("mtx"));
            let is_default = val_i64(m, "is_default", 0);
            let preferred_mid = if is_default == 1 || raw_mid == "mtx_default" {
                Db::default_matrix_id(user_id)
            } else {
                raw_mid
            };
            let mid = claim_or_remap_id(tx, "matrix_views", &preferred_mid, "mtx", user_id)?;
            let name = val_str(m, "name", "默认四象限");
            let quadrants_json = val_json_str(
                m,
                &["quadrants", "quadrants_json"],
                r#"{"q1":"重要且紧急","q2":"重要不紧急","q3":"紧急不重要","q4":"不重要不紧急"}"#,
            );
            let sort_order = val_i64(m, "sort_order", 0);
            let ca = val_opt_str(m, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(m, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO matrix_views (id, user_id, name, quadrants_json, sort_order, is_default, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
                 ON CONFLICT(id) DO UPDATE SET
                   name=excluded.name, quadrants_json=excluded.quadrants_json, sort_order=excluded.sort_order,
                   is_default=excluded.is_default, updated_at=excluded.updated_at",
                params![mid, user_id, name, quadrants_json, sort_order, is_default, ca, ua],
            )?;
            matrix_cnt += 1;
        }

        // 9. Countdowns
        let countdowns_arr = payload.get("countdowns").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let mut countdowns_cnt = 0usize;
        for c in &countdowns_arr {
            let raw_cid = val_opt_str(c, "id").unwrap_or_else(|| gen_id("cd"));
            let cid = claim_or_remap_id(tx, "countdowns", &raw_cid, "cd", user_id)?;
            let title = val_str(c, "title", "倒数日");
            let target_date = val_str(c, "target_date", &ts[..10]);
            let mode_str = val_str(c, "mode", "countdown");
            let inc = val_bool_i64(c, "include_start_day", false);
            let is_bday = val_bool_i64(c, "is_birthday", false);
            let birth_year = c.get("birth_year").and_then(|v| v.as_i64());
            let is_lunar = val_bool_i64(c, "is_lunar", false);
            let repeat_type = val_str(c, "repeat_type", "none");
            let cover_grad = val_str(c, "cover_gradient", "emerald");
            let cover_img = val_str(c, "cover_image", "");
            let tape_color = val_str(c, "tape_color", "#FDE047");
            let note = val_str(c, "note", "");
            let show_cal = val_bool_i64(c, "show_in_calendar", true);
            let sort_order = val_i64(c, "sort_order", 0);
            let ca = val_opt_str(c, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(c, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO countdowns (id, user_id, title, target_date, mode, include_start_day, is_birthday, birth_year, is_lunar, repeat_type, cover_gradient, cover_image, tape_color, note, show_in_calendar, sort_order, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18)
                 ON CONFLICT(id) DO UPDATE SET
                   title=excluded.title, target_date=excluded.target_date, mode=excluded.mode,
                   include_start_day=excluded.include_start_day, is_birthday=excluded.is_birthday,
                   birth_year=excluded.birth_year, is_lunar=excluded.is_lunar, repeat_type=excluded.repeat_type,
                   cover_gradient=excluded.cover_gradient, cover_image=excluded.cover_image, tape_color=excluded.tape_color,
                   note=excluded.note, show_in_calendar=excluded.show_in_calendar, sort_order=excluded.sort_order,
                   updated_at=excluded.updated_at",
                params![
                    cid, user_id, title, target_date, mode_str, inc, is_bday, birth_year, is_lunar, repeat_type,
                    cover_grad, cover_img, tape_color, note, show_cal, sort_order, ca, ua
                ],
            )?;
            countdowns_cnt += 1;
        }

        // 10. Sticky Notes
        let sticky_arr = payload
            .get("stickyNotes")
            .or_else(|| payload.get("sticky_notes"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let mut sticky_cnt = 0usize;
        for st in &sticky_arr {
            let raw_sid = val_opt_str(st, "id").unwrap_or_else(|| gen_id("stk"));
            let sid = claim_or_remap_id(tx, "sticky_notes", &raw_sid, "stk", user_id)?;
            let title = val_str(st, "title", "桌面便签");
            let content = val_str(st, "content", "");
            let paper_color = val_str(st, "paper_color", "yellow");
            let checklist_json = val_json_str(st, &["checklist", "checklist_json"], "[]");
            let x = val_i64(st, "x", 120);
            let y = val_i64(st, "y", 120);
            let width = val_i64(st, "width", 300);
            let height = val_i64(st, "height", 320);
            let is_pinned = val_bool_i64(st, "is_pinned", true);
            let list_id = val_opt_str(st, "list_id").map(|l| list_id_map.get(&l).cloned().unwrap_or(l));
            let ca = val_opt_str(st, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(st, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO sticky_notes (id, user_id, title, content, paper_color, checklist_json, x, y, width, height, is_pinned, list_id, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
                 ON CONFLICT(id) DO UPDATE SET
                   title=excluded.title, content=excluded.content, paper_color=excluded.paper_color,
                   checklist_json=excluded.checklist_json, x=excluded.x, y=excluded.y, width=excluded.width,
                   height=excluded.height, is_pinned=excluded.is_pinned, list_id=excluded.list_id, updated_at=excluded.updated_at",
                params![sid, user_id, title, content, paper_color, checklist_json, x, y, width, height, is_pinned, list_id, ca, ua],
            )?;
            sticky_cnt += 1;
        }

        // 11. Calendars, Third-Party Subscriptions & Calendar Events
        let subs_arr = payload
            .get("calendarSubscriptions")
            .or_else(|| payload.get("calendar_subscriptions"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let cals_arr = payload.get("calendars").and_then(|v| v.as_array()).cloned().unwrap_or_default();
        let events_arr = payload
            .get("calendarEvents")
            .or_else(|| payload.get("calendar_events"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();

        // Detect existing subscriptions for THIS user in merge mode to avoid duplicate country holiday feeds
        let mut sub_id_map: HashMap<String, String> = HashMap::new();
        let mut cal_id_map: HashMap<String, String> = HashMap::new();
        let mut remapped_sub_cal_ids: HashSet<String> = HashSet::new();

        if !replace_mode {
            let mut existing_by_preset: HashMap<String, (String, String)> = HashMap::new();
            let mut existing_by_url: HashMap<String, (String, String)> = HashMap::new();
            if let Ok(mut stmt) = tx.prepare(
                "SELECT id, COALESCE(calendar_id,''), COALESCE(preset_key,''), url FROM calendar_subscriptions WHERE user_id=?1",
            ) {
                if let Ok(rows) = stmt.query_map(params![user_id], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                    ))
                }) {
                    for (esid, ecid, epk, eurl) in rows.flatten() {
                        if !epk.is_empty() {
                            existing_by_preset.insert(epk, (esid.clone(), ecid.clone()));
                        }
                        if !eurl.is_empty() {
                            existing_by_url.insert(eurl, (esid, ecid));
                        }
                    }
                }
            }
            for s in &subs_arr {
                let isid = val_opt_str(s, "id").unwrap_or_default();
                let icid = val_opt_str(s, "calendar_id").unwrap_or_default();
                let pk = val_str(s, "preset_key", "");
                let url = val_str(s, "url", "");
                let matched = (!pk.is_empty())
                    .then(|| existing_by_preset.get(&pk).cloned())
                    .flatten()
                    .or_else(|| existing_by_url.get(&url).cloned());
                if let Some((esid, ecid)) = matched {
                    if !isid.is_empty() && esid != isid {
                        sub_id_map.insert(isid, esid);
                    }
                    if !icid.is_empty() && !ecid.is_empty() && ecid != icid {
                        cal_id_map.insert(icid, ecid.clone());
                        remapped_sub_cal_ids.insert(ecid);
                    }
                }
            }
        }

        // Pre-resolve subscription IDs so calendars.subscription_id stays accurate if remapped across users
        for s in &subs_arr {
            if let Some(raw_sid) = val_opt_str(s, "id") {
                if !sub_id_map.contains_key(&raw_sid) {
                    let target_sid = claim_or_remap_id(tx, "calendar_subscriptions", &raw_sid, "sub", user_id)?;
                    if target_sid != raw_sid {
                        sub_id_map.insert(raw_sid, target_sid);
                    }
                }
            }
        }

        let mut cals_cnt = 0usize;
        for c in &cals_arr {
            let raw_cid = val_opt_str(c, "id").unwrap_or_else(|| gen_id("cal"));
            if cal_id_map.contains_key(&raw_cid) {
                continue;
            }
            let is_default = if raw_cid == "cal_default" { 1 } else { val_i64(c, "is_default", 0) };
            let preferred_cid = if is_default == 1 {
                Db::default_calendar_id(user_id)
            } else {
                raw_cid.clone()
            };
            let target_cid = claim_or_remap_id(tx, "calendars", &preferred_cid, "cal", user_id)?;
            if target_cid != raw_cid {
                cal_id_map.insert(raw_cid.clone(), target_cid.clone());
            }
            let name = val_str(c, "name", "日历本");
            let color = val_str(c, "color", "#3B82F6");
            let is_visible = val_i64(c, "is_visible", 1);
            let sort_order = val_i64(c, "sort_order", if is_default == 1 { 0 } else { 50 });
            let is_subscribed = val_i64(c, "is_subscribed", 0);
            let calendar_type = normalize_calendar_type(val_opt_str(c, "calendar_type").as_deref(), is_subscribed != 0);
            let sub_id = val_opt_str(c, "subscription_id").map(|s| sub_id_map.get(&s).cloned().unwrap_or(s));
            let ca = val_opt_str(c, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(c, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, sort_order, is_subscribed, subscription_id, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
                 ON CONFLICT(id) DO UPDATE SET
                   name=excluded.name, color=excluded.color, calendar_type=excluded.calendar_type,
                   is_default=excluded.is_default, is_visible=excluded.is_visible, sort_order=excluded.sort_order,
                   is_subscribed=excluded.is_subscribed, subscription_id=excluded.subscription_id,
                   updated_at=excluded.updated_at",
                params![target_cid, user_id, name, color, calendar_type, is_default, is_visible, sort_order, is_subscribed, sub_id, ca, ua],
            )?;
            cals_cnt += 1;
        }

        // Guarantee fallback default calendar/matrix exist for THIS user before linking events & subscriptions
        Db::ensure_user_workspace(tx, user_id)?;

        let mut subs_cnt = 0usize;
        for s in &subs_arr {
            let raw_sid = val_opt_str(s, "id").unwrap_or_else(|| gen_id("sub"));
            let target_sid = sub_id_map.get(&raw_sid).cloned().unwrap_or(raw_sid);
            let raw_cid = val_opt_str(s, "calendar_id").unwrap_or_else(|| gen_id("cal"));
            let mapped_cid = cal_id_map.get(&raw_cid).cloned().unwrap_or(raw_cid.clone());
            let target_cid = claim_or_remap_id(tx, "calendars", &mapped_cid, "cal", user_id)?;
            if target_cid != raw_cid {
                cal_id_map.insert(raw_cid, target_cid.clone());
            }
            let name = val_str(s, "name", "第三方日历");
            let url = val_str(s, "url", "");
            if url.is_empty() {
                continue;
            }
            let preset_key = val_str(s, "preset_key", "");
            let color = val_str(s, "color", "#EF4444");
            let enabled = val_bool_i64(s, "enabled", true);
            let synced_years = val_str(s, "synced_years", "");
            let event_count = val_i64(s, "event_count", 0);
            let last_synced_at = val_opt_str(s, "last_synced_at");
            let last_month_end_key = val_str(s, "last_month_end_key", "");
            let last_jan1_cleanup_year = val_i64(s, "last_jan1_cleanup_year", 0);
            let last_error = val_str(s, "last_error", "");
            let ca = val_opt_str(s, "created_at").unwrap_or_else(|| ts.clone());

            let cal_exists: bool = tx
                .query_row(
                    "SELECT 1 FROM calendars WHERE id=?1 AND user_id=?2",
                    params![target_cid, user_id],
                    |_| Ok(true),
                )
                .optional()?
                .unwrap_or(false);
            if !cal_exists {
                let sub_cal_type = normalize_calendar_type(val_opt_str(s, "calendar_type").as_deref(), true);
                tx.execute(
                    "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, is_subscribed, subscription_id, sort_order, created_at, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, 0, 1, 1, ?6, 50, ?7, ?8)",
                    params![target_cid, user_id, name, color, sub_cal_type, target_sid, ca, ts],
                )?;
            }

            tx.execute(
                "INSERT INTO calendar_subscriptions (id, user_id, calendar_id, name, url, preset_key, color, enabled, synced_years, event_count, last_synced_at, last_month_end_key, last_jan1_cleanup_year, last_error, events_json, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, '[]', ?15)
                 ON CONFLICT(id) DO UPDATE SET
                   calendar_id=excluded.calendar_id, name=excluded.name, url=excluded.url,
                   preset_key=excluded.preset_key, color=excluded.color, enabled=excluded.enabled,
                   synced_years=excluded.synced_years, event_count=excluded.event_count,
                   last_synced_at=excluded.last_synced_at, last_month_end_key=excluded.last_month_end_key,
                   last_jan1_cleanup_year=excluded.last_jan1_cleanup_year, last_error=excluded.last_error",
                params![
                    target_sid, user_id, target_cid, name, url, preset_key, color, enabled, synced_years,
                    event_count, last_synced_at, last_month_end_key, last_jan1_cleanup_year, last_error, ca
                ],
            )?;
            subs_cnt += 1;
        }

        let mut incoming_cal_ids_with_events: HashSet<String> = HashSet::new();
        for ev in &events_arr {
            if let Some(raw_cal) = val_opt_str(ev, "calendar_id") {
                let mapped = cal_id_map.get(&raw_cal).cloned().unwrap_or(raw_cal);
                incoming_cal_ids_with_events.insert(mapped);
            }
        }
        for ecid in &remapped_sub_cal_ids {
            if incoming_cal_ids_with_events.contains(ecid) {
                tx.execute(
                    "DELETE FROM calendar_events WHERE calendar_id=?1 AND user_id=?2",
                    params![ecid, user_id],
                )?;
            }
        }

        let mut events_cnt = 0usize;
        for ev in &events_arr {
            let raw_eid = val_opt_str(ev, "id").unwrap_or_else(|| gen_id("cev"));
            let eid = claim_or_remap_id(tx, "calendar_events", &raw_eid, "cev", user_id)?;
            let raw_cal = val_opt_str(ev, "calendar_id")
                .map(|c| cal_id_map.get(&c).cloned().unwrap_or(c));
            let cal_id = Db::resolve_valid_calendar(tx, user_id, raw_cal.as_deref())?;
            let title = val_str(ev, "title", "未命名日程");
            let location = val_str(ev, "location", "");
            let notes = val_str(ev, "notes", "");
            let start_at = val_str(ev, "start_at", &ts[..10]);
            let end_at = val_opt_str(ev, "end_at").unwrap_or_else(|| start_at.clone());
            let is_all_day = val_bool_i64(ev, "is_all_day", false);
            let repeat_rule_json = val_opt_json_str(ev, &["repeatRule", "repeat_rule", "repeat_rule_json"]);
            let reminders_json = val_json_str(ev, &["reminders", "reminders_json"], "[]");
            let ca = val_opt_str(ev, "created_at").unwrap_or_else(|| ts.clone());
            let ua = val_opt_str(ev, "updated_at").unwrap_or_else(|| ts.clone());
            tx.execute(
                "INSERT INTO calendar_events (id, user_id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, is_deleted, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12, ?13)
                 ON CONFLICT(id) DO UPDATE SET
                   calendar_id=excluded.calendar_id, title=excluded.title, location=excluded.location,
                   notes=excluded.notes, start_at=excluded.start_at, end_at=excluded.end_at,
                   is_all_day=excluded.is_all_day, repeat_rule_json=excluded.repeat_rule_json,
                   reminders_json=excluded.reminders_json, is_deleted=0, updated_at=excluded.updated_at",
                params![
                    eid, user_id, cal_id, title, location, notes, start_at, end_at, is_all_day,
                    repeat_rule_json, reminders_json, ca, ua
                ],
            )?;
            events_cnt += 1;
        }

        // Reconcile accurate event counts on THIS user's subscriptions
        let _ = tx.execute(
            "UPDATE calendar_subscriptions
             SET event_count = COALESCE((SELECT COUNT(*) FROM calendar_events ce WHERE ce.calendar_id = calendar_subscriptions.calendar_id AND ce.user_id = calendar_subscriptions.user_id AND ce.is_deleted = 0), 0)
             WHERE user_id = ?1",
            params![user_id],
        );

        let mode_label = if replace_mode { "完全覆盖恢复" } else { "智能合并导入" };
        Db::log_activity(
            tx,
            user_id,
            "backup",
            "workspace",
            "import",
            &format!(
                "[{}] 导入 {} 条待办、{} 个清单、{} 个日历本、{} 条日程、{} 个节假日订阅",
                mode_label, tasks_cnt, lists_cnt, cals_cnt, events_cnt, subs_cnt
            ),
        )?;

        Ok(json!({
            "mode": if replace_mode { "replace" } else { "merge" },
            "folders": folders_cnt,
            "lists": lists_cnt,
            "sections": sections_cnt,
            "tags": tags_cnt,
            "tasks": tasks_cnt,
            "filters": filters_cnt,
            "matrixViews": matrix_cnt,
            "countdowns": countdowns_cnt,
            "stickyNotes": sticky_cnt,
            "calendars": cals_cnt,
            "calendarEvents": events_cnt,
            "calendarSubscriptions": subs_cnt
        }))
    })?;

    ws.broadcast(user_id, "backup", "import", None, seq);
    Ok((counts, seq))
}
