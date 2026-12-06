use base64::Engine as _;
use flate2::write::GzEncoder;
use flate2::Compression;
use rusqlite::{params, OptionalExtension};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpStream;
use std::sync::Arc;

use crate::backup::{export_workspace_snapshot, import_workspace_snapshot};
use crate::caldav::{generate_full_ics_feed, handle_caldav, is_caldav_request};
use crate::db::{
    gen_id, normalize_calendar_type, normalize_quadrant, now_iso, parse_calendar_type,
    priority_for_quadrant, quadrant_for_priority, ApiError, Db,
};
use crate::engines::{compute_next_recurrence, compute_overview_stats, handle_mcp_rpc, parse_natural_task};
use crate::subscriptions::{
    delete_subscription, fetch_remote_url, load_subscriptions_json, presets_manifest_json,
    subscribe_third_party_calendar_with_fetcher, sync_single_subscription_with_fetcher,
};
use crate::ws::WsHub;

pub struct AppState {
    pub db: Db,
    pub ws: WsHub,
}

pub struct HttpResponse {
    pub status: u16,
    pub content_type: &'static str,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl HttpResponse {
    pub fn with_headers(
        status: u16,
        content_type: &'static str,
        headers: Vec<(String, String)>,
        body: Vec<u8>,
    ) -> Self {
        Self {
            status,
            content_type,
            headers,
            body,
        }
    }
}

pub fn api_err_res(err: ApiError) -> HttpResponse {
    match err {
        ApiError::BadRequest(code, msg) => json_res(400, json!({"error": code, "message": msg})),
        ApiError::NotFound(code) => json_res(404, json!({"error": code})),
        ApiError::Forbidden(code) => json_res(403, json!({"error": code})),
        ApiError::Conflict(code, msg) => json_res(409, json!({"error": code, "message": msg})),
        ApiError::PreconditionFailed => json_res(412, json!({"error": "PRECONDITION_FAILED"})),
        ApiError::Db(e) => json_res(
            500,
            json!({"error": "DATABASE_ERROR", "message": format!("数据库错误: {}", e)}),
        ),
    }
}

pub fn handle_connection(mut stream: TcpStream, state: Arc<AppState>) {
    let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(30)));
    let mut reader = BufReader::new(match stream.try_clone() {
        Ok(s) => s,
        Err(_) => return,
    });

    let mut request_line = String::new();
    if reader.read_line(&mut request_line).unwrap_or(0) == 0 {
        return;
    }
    let parts: Vec<&str> = request_line.trim().split_whitespace().collect();
    if parts.len() < 2 {
        return;
    }
    let method = parts[0].to_uppercase();
    let raw_target = parts[1];

    let mut headers: HashMap<String, String> = HashMap::new();
    loop {
        let mut line = String::new();
        if reader.read_line(&mut line).unwrap_or(0) == 0 {
            break;
        }
        let trimmed = line.trim();
        if trimmed.is_empty() {
            break;
        }
        if let Some((k, v)) = trimmed.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }

    let (path, query) = split_path_query(raw_target);

    // WebSocket Upgrade path (/ws)
    if path == "/ws"
        && headers
            .get("upgrade")
            .map(|v| v.eq_ignore_ascii_case("websocket"))
            .unwrap_or(false)
    {
        let api_key = extract_api_key(&headers, &query);
        let Some(key_info) = api_key.as_deref().and_then(|k| state.db.verify_api_key(k)) else {
            let _ = stream.write_all(b"HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n");
            return;
        };
        if let Some(ws_key) = headers.get("sec-websocket-key") {
            let _ = stream.set_read_timeout(None);
            let cur_seq = state.db.read(|_| Ok(())).map(|(_, s)| s).unwrap_or(1);
            state
                .ws
                .handle_upgrade(stream, ws_key, &key_info.user_id, &key_info.name, cur_seq);
        }
        return;
    }

    // Honor Expect: 100-continue (frequently sent by Android/Xiaomi & Apple CalDAV clients on PUT/REPORT)
    if headers
        .get("expect")
        .map(|v| v.to_ascii_lowercase().contains("100-continue"))
        .unwrap_or(false)
    {
        let _ = stream.write_all(b"HTTP/1.1 100 Continue\r\n\r\n");
        let _ = stream.flush();
    }

    // Read HTTP Body (supports both Content-Length and Transfer-Encoding: chunked)
    let is_chunked = headers
        .get("transfer-encoding")
        .map(|v| v.to_ascii_lowercase().contains("chunked"))
        .unwrap_or(false);

    let body_bytes = if is_chunked {
        read_chunked_body(&mut reader, 32 * 1024 * 1024)
    } else {
        let content_len: usize = headers
            .get("content-length")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0)
            .min(32 * 1024 * 1024);
        let mut buf = vec![0u8; content_len];
        if content_len > 0 && reader.read_exact(&mut buf).is_err() {
            return;
        }
        buf
    };

    let accept_gzip = headers
        .get("accept-encoding")
        .map(|v| v.contains("gzip"))
        .unwrap_or(false);

    let resp = route_request(&method, &path, &query, &headers, &body_bytes, &state);
    write_http_response(&mut stream, &method, resp, accept_gzip);
}

fn read_chunked_body<R: BufRead>(reader: &mut R, max_bytes: usize) -> Vec<u8> {
    let mut out = Vec::new();
    loop {
        let mut size_line = String::new();
        if reader.read_line(&mut size_line).unwrap_or(0) == 0 {
            break;
        }
        let hex_part = size_line.trim().split(';').next().unwrap_or("");
        let Ok(chunk_size) = usize::from_str_radix(hex_part, 16) else {
            break;
        };
        if chunk_size == 0 {
            let mut trailer = String::new();
            let _ = reader.read_line(&mut trailer);
            break;
        }
        if out.len().saturating_add(chunk_size) > max_bytes {
            break;
        }
        let start = out.len();
        out.resize(start + chunk_size, 0);
        if reader.read_exact(&mut out[start..]).is_err() {
            break;
        }
        let mut crlf = [0u8; 2];
        let _ = reader.read_exact(&mut crlf);
    }
    out
}

fn split_path_query(raw: &str) -> (String, HashMap<String, String>) {
    // Strip absolute URI origin if sent by CalDAV/proxy clients (e.g. http://host:3721/caldav/)
    let raw_path_part = if let Some(idx) = raw.find("://") {
        let after_scheme = &raw[idx + 3..];
        match after_scheme.find('/') {
            Some(slash) => &after_scheme[slash..],
            None => "/",
        }
    } else {
        raw
    };
    let mut map = HashMap::new();
    let (p, q) = match raw_path_part.split_once('?') {
        Some((a, b)) => (a, b),
        None => (raw_path_part, ""),
    };
    for pair in q.split('&').filter(|s| !s.is_empty()) {
        if let Some((k, v)) = pair.split_once('=') {
            map.insert(percent_decode(k), percent_decode(v));
        }
    }
    (percent_decode(p), map)
}

pub fn percent_decode(s: &str) -> String {
    let mut out = Vec::with_capacity(s.len());
    let bytes = s.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

pub fn extract_api_key(headers: &HashMap<String, String>, query: &HashMap<String, String>) -> Option<String> {
    if let Some(k) = headers.get("x-api-key") {
        if !k.trim().is_empty() {
            return Some(k.trim().to_string());
        }
    }
    if let Some(auth) = headers.get("authorization") {
        if auth.len() > 7 && auth[..7].eq_ignore_ascii_case("bearer ") {
            return Some(auth[7..].trim().to_string());
        }
        if auth.len() > 6 && auth[..6].eq_ignore_ascii_case("basic ") {
            let b64 = auth[6..].trim();
            if let Ok(decoded_bytes) = base64::engine::general_purpose::STANDARD.decode(b64) {
                if let Ok(decoded_str) = String::from_utf8(decoded_bytes) {
                    if let Some((user, pass)) = decoded_str.split_once(':') {
                        if !pass.trim().is_empty() {
                            return Some(pass.trim().to_string());
                        }
                        if !user.trim().is_empty() {
                            return Some(user.trim().to_string());
                        }
                    }
                }
            }
        }
    }
    query.get("api_key").cloned()
}

fn json_res(status: u16, val: Value) -> HttpResponse {
    HttpResponse {
        status,
        content_type: "application/json; charset=utf-8",
        headers: Vec::new(),
        body: val.to_string().into_bytes(),
    }
}

fn parse_body(bytes: &[u8]) -> Value {
    if bytes.is_empty() {
        json!({})
    } else {
        serde_json::from_slice(bytes).unwrap_or_else(|_| json!({}))
    }
}

fn get_rss_mb() -> u64 {
    #[cfg(target_os = "linux")]
    {
        if let Ok(s) = std::fs::read_to_string("/proc/self/statm") {
            if let Some(pages) = s.split_whitespace().nth(1).and_then(|v| v.parse::<u64>().ok()) {
                return ((pages * 4096) + 524_288) / (1024 * 1024);
            }
        }
    }
    #[cfg(target_os = "macos")]
    {
        let mut usage: libc::rusage = unsafe { std::mem::zeroed() };
        if unsafe { libc::getrusage(libc::RUSAGE_SELF, &mut usage) } == 0 {
            return ((usage.ru_maxrss as u64) + 524_288) / (1024 * 1024);
        }
    }
    2
}

fn normalize_matrix_quadrants(raw: &Value) -> Value {
    let pick_title = |k: &str, fallback: &str| -> String {
        match raw.get(k) {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Object(obj)) => obj
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or(fallback)
                .to_string(),
            _ => fallback.to_string(),
        }
    };
    let list_ids = raw
        .get("listIds")
        .and_then(|v| v.as_array())
        .or_else(|| raw.pointer("/q1/listIds").and_then(|v| v.as_array()))
        .cloned();
    let mut out = json!({
        "q1": pick_title("q1", "重要且紧急"),
        "q2": pick_title("q2", "重要不紧急"),
        "q3": pick_title("q3", "紧急不重要"),
        "q4": pick_title("q4", "不重要不紧急"),
    });
    if let Some(ids) = list_ids {
        if let Some(map) = out.as_object_mut() {
            map.insert("listIds".to_string(), Value::Array(ids));
        }
    }
    out
}

fn hydrate_task_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Value> {
    let reminders: Value = serde_json::from_str(&r.get::<_, String>(13)?).unwrap_or(json!([]));
    let repeat_rule: Value = r
        .get::<_, Option<String>>(14)?
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or(Value::Null);
    let checklist: Value = serde_json::from_str(&r.get::<_, String>(15)?).unwrap_or(json!([]));
    let tags: Value = serde_json::from_str(&r.get::<_, String>(16)?).unwrap_or(json!([]));
    let attachments: Value = serde_json::from_str(&r.get::<_, String>(17)?).unwrap_or(json!([]));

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
        "quadrant": r.get::<_, Option<String>>(22)?,
        "is_pinned": r.get::<_, i64>(9)? == 1,
        "start_date": r.get::<_, Option<String>>(10)?,
        "due_date": r.get::<_, Option<String>>(11)?,
        "is_all_day": r.get::<_, i64>(12)? == 1,
        "reminders": reminders,
        "repeatRule": repeat_rule,
        "checklist": checklist,
        "tags": tags,
        "attachments": attachments,
        "sort_order": r.get::<_, i64>(18)?,
        "completed_at": r.get::<_, Option<String>>(19)?,
        "created_at": r.get::<_, String>(20)?,
        "updated_at": r.get::<_, String>(21)?,
    }))
}

const TASK_SELECT: &str = "SELECT id, list_id, section_id, parent_id, title, content, kind, status, priority, is_pinned, start_date, due_date, is_all_day, reminders_json, repeat_rule_json, checklist_json, tags_json, attachments_json, sort_order, completed_at, created_at, updated_at, quadrant FROM tasks";

const CAL_EVENT_SELECT: &str = "SELECT id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, created_at, updated_at FROM calendar_events";

fn hydrate_calendar_event_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Value> {
    let repeat_rule: Value = r
        .get::<_, Option<String>>(8)?
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or(Value::Null);
    let reminders: Value = serde_json::from_str(&r.get::<_, String>(9)?).unwrap_or(json!([]));

    Ok(json!({
        "id": r.get::<_, String>(0)?,
        "calendar_id": r.get::<_, String>(1)?,
        "title": r.get::<_, String>(2)?,
        "location": r.get::<_, String>(3)?,
        "notes": r.get::<_, String>(4)?,
        "start_at": r.get::<_, String>(5)?,
        "end_at": r.get::<_, String>(6)?,
        "is_all_day": r.get::<_, i64>(7)? == 1,
        "repeatRule": repeat_rule,
        "reminders": reminders,
        "created_at": r.get::<_, String>(10)?,
        "updated_at": r.get::<_, String>(11)?,
    }))
}

pub fn route_request(
    method: &str,
    path: &str,
    query: &HashMap<String, String>,
    headers: &HashMap<String, String>,
    body_bytes: &[u8],
    state: &AppState,
) -> HttpResponse {
    // Public health endpoint (no auth, pure JSON)
    if method == "GET" && path == "/api/v1/health" {
        let sync_seq = state.db.read(|_| Ok(())).map(|(_, s)| s).unwrap_or(1);
        return json_res(
            200,
            json!({
                "ok": true,
                "name": "LaPlace List Server (Rust)",
                "version": "2.0.0",
                "syncSeq": sync_seq,
                "onlineClients": state.ws.online_count(),
                "memoryMB": get_rss_mb(),
                "timestamp": now_iso()
            }),
        );
    }

    // CalDAV & WebDAV Discovery / Two-Way Sync (RFC 4791 / RFC 4918 / RFC 6764)
    if is_caldav_request(method, path) {
        return handle_caldav(method, path, query, headers, body_bytes, state);
    }

    // Strict API Key Auth (= User Password) for all other routes
    let Some(key_info) = extract_api_key(headers, query)
        .as_deref()
        .and_then(|k| state.db.verify_api_key(k))
    else {
        return json_res(401, json!({"error": "UNAUTHORIZED", "message": "无效或缺失账户密钥"}));
    };
    let user_id = key_info.user_id.as_str();

    // MCP JSON-RPC 2.0 (isolated to authenticated user's account)
    if method == "POST" && path == "/mcp" {
        let rpc = parse_body(body_bytes);
        return json_res(200, handle_mcp_rpc(&state.db, &state.ws, user_id, &rpc));
    }

    // Fast sync cursor check
    if method == "GET" && path == "/api/v1/sync/status" {
        return match state.db.read(|_| Ok(())) {
            Ok(((), seq)) => json_res(
                200,
                json!({
                    "ok": true,
                    "syncSeq": seq,
                    "onlineClients": state.ws.online_count_for_user(user_id),
                    "timestamp": now_iso()
                }),
            ),
            Err(e) => api_err_res(e),
        };
    }

    // Auth verify (1 key == 1 user account; startup key is fixed unique admin)
    if method == "GET" && path == "/api/v1/auth/verify" {
        return json_res(
            200,
            json!({
                "ok": true,
                "serverName": "LaPlace List Server (Rust)",
                "serverVersion": "2.0.0",
                "key": key_info,
                "user": {
                    "id": key_info.user_id,
                    "name": key_info.name,
                    "role": key_info.role,
                    "isAdmin": key_info.is_admin()
                },
                "memoryMB": get_rss_mb()
            }),
        );
    }

    // Admin-only Multi-User Management API (ready for future user registration; fixed unique admin key only)
    if path == "/api/v1/admin/users" || path.starts_with("/api/v1/admin/users/") {
        if !key_info.is_admin() {
            return json_res(
                403,
                json!({"error": "ADMIN_ONLY", "message": "仅管理员密钥可管理多用户账户"}),
            );
        }
        if method == "GET" && path == "/api/v1/admin/users" {
            return match state.db.list_user_accounts() {
                Ok(users) => json_res(200, json!({"users": users})),
                Err(e) => api_err_res(e),
            };
        }
        if method == "POST" && path == "/api/v1/admin/users" {
            let b = parse_body(body_bytes);
            let name = b.get("name").and_then(|v| v.as_str()).unwrap_or("新用户");
            let custom_key = b
                .get("apiKey")
                .or_else(|| b.get("api_key"))
                .or_else(|| b.get("password"))
                .and_then(|v| v.as_str());
            return match state.db.create_user_account(name, custom_key) {
                Ok(created) => json_res(201, created),
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" && path.starts_with("/api/v1/admin/users/") {
            let target = &path["/api/v1/admin/users/".len()..];
            if target.is_empty() || target.contains('/') {
                return json_res(400, json!({"error": "INVALID_ID"}));
            }
            return match state.db.delete_user_account(target) {
                Ok(()) => json_res(200, json!({"ok": true})),
                Err(e) => api_err_res(e),
            };
        }
        return json_res(405, json!({"error": "METHOD_NOT_ALLOWED"}));
    }

    // Bootstrap single-shot hydration (MVCC WAL Snapshot Isolation strictly scoped to `user_id`)
    if method == "GET" && path == "/api/v1/bootstrap" {
        return match state.db.read(|tx| {
            let prefs = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));

            let folders: Vec<Value> = tx
                .prepare("SELECT id, name, icon, color FROM folders WHERE user_id=?1 ORDER BY sort_order ASC")?
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "name": r.get::<_, String>(1)?,
                        "icon": r.get::<_, Option<String>>(2)?,
                        "color": r.get::<_, Option<String>>(3)?
                    }))
                })?
                .flatten()
                .collect();

            let lists: Vec<Value> = tx
                .prepare("SELECT id, folder_id, name, icon, color, kind, view_mode FROM lists WHERE user_id=?1 AND is_archived=0 AND is_inbox=0 AND kind='task' ORDER BY sort_order ASC, created_at ASC")?
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "folder_id": r.get::<_, Option<String>>(1)?,
                        "name": r.get::<_, String>(2)?,
                        "icon": r.get::<_, Option<String>>(3)?,
                        "color": r.get::<_, Option<String>>(4)?,
                        "kind": r.get::<_, String>(5)?,
                        "view_mode": r.get::<_, String>(6)?
                    }))
                })?
                .flatten()
                .collect();

            let sections: Vec<Value> = tx
                .prepare("SELECT id, list_id, name FROM sections WHERE user_id=?1 ORDER BY sort_order ASC")?
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "list_id": r.get::<_, Option<String>>(1)?,
                        "name": r.get::<_, String>(2)?
                    }))
                })?
                .flatten()
                .collect();

            let tags: Vec<Value> = tx
                .prepare("SELECT id, name, color FROM tags WHERE user_id=?1 ORDER BY sort_order ASC, name ASC")?
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "name": r.get::<_, String>(1)?,
                        "color": r.get::<_, Option<String>>(2)?
                    }))
                })?
                .flatten()
                .collect();

            let tasks: Vec<Value> = tx
                .prepare(&format!(
                    "{} WHERE user_id=?1 AND status!='deleted' AND kind='task' ORDER BY is_pinned DESC, sort_order ASC, created_at DESC",
                    TASK_SELECT
                ))?
                .query_map(params![user_id], hydrate_task_row)?
                .flatten()
                .collect();

            let deleted_tasks: Vec<Value> = tx
                .prepare(&format!(
                    "{} WHERE user_id=?1 AND status='deleted' AND kind='task' ORDER BY updated_at DESC LIMIT 200",
                    TASK_SELECT
                ))?
                .query_map(params![user_id], hydrate_task_row)?
                .flatten()
                .collect();

            let filters: Vec<Value> = tx
                .prepare("SELECT id, name, icon, color, rules_json FROM filters WHERE user_id=?1 ORDER BY sort_order ASC")?
                .query_map(params![user_id], |r| {
                    let rules: Value = serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or(json!({}));
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "name": r.get::<_, String>(1)?,
                        "icon": r.get::<_, Option<String>>(2)?,
                        "color": r.get::<_, Option<String>>(3)?,
                        "rules": rules
                    }))
                })?
                .flatten()
                .collect();

            let matrix_views: Vec<Value> = tx
                .prepare("SELECT id, name, is_default, quadrants_json FROM matrix_views WHERE user_id=?1 ORDER BY sort_order ASC")?
                .query_map(params![user_id], |r| {
                    let raw_q: Value = serde_json::from_str(&r.get::<_, String>(3)?).unwrap_or(json!({}));
                    let q = normalize_matrix_quadrants(&raw_q);
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "name": r.get::<_, String>(1)?,
                        "is_default": r.get::<_, i64>(2)?,
                        "quadrants": q
                    }))
                })?
                .flatten()
                .collect();

            let countdowns: Vec<Value> = tx
                .prepare("SELECT id, title, target_date, mode, include_start_day, cover_gradient, tape_color, note, show_in_calendar FROM countdowns WHERE user_id=?1 ORDER BY sort_order ASC, target_date ASC")?
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "title": r.get::<_, String>(1)?,
                        "target_date": r.get::<_, String>(2)?,
                        "mode": r.get::<_, String>(3)?,
                        "include_start_day": r.get::<_, i64>(4)?,
                        "cover_gradient": r.get::<_, String>(5)?,
                        "tape_color": r.get::<_, String>(6)?,
                        "note": r.get::<_, String>(7)?,
                        "show_in_calendar": r.get::<_, i64>(8)?
                    }))
                })?
                .flatten()
                .collect();

            let sticky_notes: Vec<Value> = tx
                .prepare("SELECT id, title, content, paper_color, checklist_json FROM sticky_notes WHERE user_id=?1 ORDER BY created_at DESC")?
                .query_map(params![user_id], |r| {
                    let ck: Value = serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or(json!([]));
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "title": r.get::<_, String>(1)?,
                        "content": r.get::<_, String>(2)?,
                        "paper_color": r.get::<_, String>(3)?,
                        "checklist": ck
                    }))
                })?
                .flatten()
                .collect();

            let calendars: Vec<Value> = tx
                .prepare("SELECT id, name, color, is_default, is_visible, COALESCE(is_subscribed, 0), subscription_id, COALESCE(NULLIF(calendar_type, ''), CASE WHEN COALESCE(is_subscribed, 0) = 1 THEN 'holiday' ELSE 'normal' END) FROM calendars WHERE user_id=?1 ORDER BY is_default DESC, sort_order ASC, created_at ASC")?
                .query_map(params![user_id], |r| {
                    let is_sub = r.get::<_, i64>(5)?;
                    let raw_type = r.get::<_, Option<String>>(7)?;
                    let cal_type = normalize_calendar_type(raw_type.as_deref(), is_sub != 0);
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "name": r.get::<_, String>(1)?,
                        "color": r.get::<_, String>(2)?,
                        "calendar_type": cal_type,
                        "is_default": r.get::<_, i64>(3)?,
                        "is_visible": r.get::<_, i64>(4)?,
                        "is_subscribed": is_sub,
                        "subscription_id": r.get::<_, Option<String>>(6)?
                    }))
                })?
                .flatten()
                .collect();

            let calendar_events: Vec<Value> = tx
                .prepare(&format!(
                    "{} WHERE user_id=?1 AND is_deleted=0 ORDER BY start_at ASC, created_at ASC",
                    CAL_EVENT_SELECT
                ))?
                .query_map(params![user_id], hydrate_calendar_event_row)?
                .flatten()
                .collect();

            let calendar_subscriptions = load_subscriptions_json(tx, user_id)?;

            Ok((
                prefs,
                folders,
                lists,
                sections,
                tags,
                tasks,
                deleted_tasks,
                calendars,
                calendar_events,
                calendar_subscriptions,
                filters,
                matrix_views,
                countdowns,
                sticky_notes,
            ))
        }) {
            Ok((
                (
                    prefs,
                    folders,
                    lists,
                    sections,
                    tags,
                    tasks,
                    deleted_tasks,
                    calendars,
                    calendar_events,
                    calendar_subscriptions,
                    filters,
                    matrix_views,
                    countdowns,
                    sticky_notes,
                ),
                seq,
            )) => json_res(
                200,
                json!({
                    "syncSeq": seq,
                    "server": {
                        "name": "LaPlace List Server (Rust)",
                        "version": "2.0.0",
                        "syncSeq": seq,
                        "onlineClients": state.ws.online_count_for_user(user_id),
                        "memoryMB": get_rss_mb()
                    },
                    "preferences": prefs,
                    "folders": folders,
                    "lists": lists,
                    "sections": sections,
                    "tags": tags,
                    "tasks": tasks,
                    "deletedTasks": deleted_tasks,
                    "calendars": calendars,
                    "calendarEvents": calendar_events,
                    "calendarSubscriptions": calendar_subscriptions,
                    "calendarPresets": presets_manifest_json(),
                    "filters": filters,
                    "matrixViews": matrix_views,
                    "countdowns": countdowns,
                    "stickyNotes": sticky_notes
                }),
            ),
            Err(e) => api_err_res(e),
        };
    }

    // Settings
    if method == "PUT" && path == "/api/v1/settings" {
        let b = parse_body(body_bytes);
        return match state.db.mutate(|tx| {
            let mut cur = Db::get_setting_val(tx, user_id, "app_preferences", json!({}));
            if let (Some(dst), Some(src)) = (cur.as_object_mut(), b.as_object()) {
                for (k, v) in src {
                    dst.insert(k.clone(), v.clone());
                }
            }
            Db::set_setting_val(tx, user_id, "app_preferences", &cur)?;
            Ok(cur)
        }) {
            Ok((cur, seq)) => {
                state.ws.broadcast(user_id, "settings", "update", None, seq);
                json_res(200, json!({"preferences": cur, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    // Lists / Sections / Matrix Views
    if method == "POST" && path == "/api/v1/lists" {
        let b = parse_body(body_bytes);
        let id = gen_id("lst");
        let ts = now_iso();
        return match state.db.mutate(|tx| {
            let folder_id = Db::resolve_valid_folder(tx, user_id, b.get("folder_id").and_then(|v| v.as_str()))?;
            let kind = if b.get("kind").and_then(|v| v.as_str()) == Some("note") {
                "note"
            } else {
                "task"
            };
            tx.execute(
                "INSERT INTO lists (id, user_id, folder_id, name, icon, color, kind, view_mode, sort_order, is_archived, is_inbox, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 99, 0, 0, ?9, ?10)",
                params![
                    id,
                    user_id,
                    folder_id,
                    b.get("name").and_then(|v| v.as_str()).unwrap_or("新清单"),
                    b.get("icon").and_then(|v| v.as_str()).unwrap_or("list.bullet"),
                    b.get("color").and_then(|v| v.as_str()).unwrap_or("#36A185"),
                    kind,
                    b.get("view_mode").and_then(|v| v.as_str()).unwrap_or("list"),
                    ts,
                    ts
                ],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "list", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/lists/") {
        let id = &path["/api/v1/lists/".len()..];
        if id.contains('/') {
            return json_res(400, json!({"error": "INVALID_ID"}));
        }
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((n, i, c, v)) = tx
                    .query_row(
                        "SELECT name, COALESCE(icon,''), COALESCE(color,''), view_mode FROM lists WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| {
                            Ok((
                                r.get::<_, String>(0)?,
                                r.get::<_, String>(1)?,
                                r.get::<_, String>(2)?,
                                r.get::<_, String>(3)?,
                            ))
                        },
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                tx.execute(
                    "UPDATE lists SET name=?1, icon=?2, color=?3, view_mode=?4, updated_at=?5 WHERE id=?6 AND user_id=?7",
                    params![
                        b.get("name").and_then(|x| x.as_str()).unwrap_or(&n),
                        b.get("icon").and_then(|x| x.as_str()).unwrap_or(&i),
                        b.get("color").and_then(|x| x.as_str()).unwrap_or(&c),
                        b.get("view_mode").and_then(|x| x.as_str()).unwrap_or(&v),
                        now_iso(),
                        id,
                        user_id
                    ],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "list", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                tx.execute(
                    "UPDATE tasks SET list_id=NULL, section_id=NULL WHERE list_id=?1 AND user_id=?2",
                    params![id, user_id],
                )?;
                tx.execute("DELETE FROM sections WHERE list_id=?1 AND user_id=?2", params![id, user_id])?;
                tx.execute("DELETE FROM lists WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "list", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    if method == "POST" && path == "/api/v1/sections" {
        let b = parse_body(body_bytes);
        let id = gen_id("sec");
        let ts = now_iso();
        let raw_lid = b.get("list_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty());
        return match state.db.mutate(|tx| {
            let (lid, _) = Db::resolve_valid_list_and_section(tx, user_id, raw_lid, None)?;
            if raw_lid.is_some() && lid.is_none() {
                return Err(ApiError::NotFound("LIST_NOT_FOUND"));
            }
            tx.execute(
                "INSERT INTO sections (id, user_id, list_id, name, sort_order, is_collapsed, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, 0, ?5, ?6)",
                params![id, user_id, lid, b.get("name").and_then(|v| v.as_str()).unwrap_or("新分组"), ts, ts],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "section", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if method == "DELETE" && path.starts_with("/api/v1/sections/") {
        let id = &path["/api/v1/sections/".len()..];
        return match state.db.mutate(|tx| {
            tx.execute(
                "UPDATE tasks SET section_id=NULL WHERE section_id=?1 AND user_id=?2",
                params![id, user_id],
            )?;
            tx.execute("DELETE FROM sections WHERE id=?1 AND user_id=?2", params![id, user_id])?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "section", "delete", Some(id), seq);
                json_res(200, json!({"ok": true, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if method == "POST" && path == "/api/v1/matrix-views" {
        let b = parse_body(body_bytes);
        let id = gen_id("mtx");
        let ts = now_iso();
        let q = b.get("quadrants").cloned().unwrap_or_else(|| {
            json!({"q1":"重要且紧急","q2":"重要不紧急","q3":"紧急不重要","q4":"不重要不紧急"})
        });
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT INTO matrix_views (id, user_id, name, quadrants_json, sort_order, is_default, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, 0, ?5, ?6)",
                params![id, user_id, b.get("name").and_then(|v| v.as_str()).unwrap_or("自定义四象限"), q.to_string(), ts, ts],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "matrix", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/matrix-views/") {
        let id = &path["/api/v1/matrix-views/".len()..];
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((cur_name, cur_q)) = tx
                    .query_row(
                        "SELECT name, quadrants_json FROM matrix_views WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                let next_name = b.get("name").and_then(|v| v.as_str()).unwrap_or(&cur_name);
                let next_q = b.get("quadrants").map(|v| v.to_string()).unwrap_or(cur_q);
                tx.execute(
                    "UPDATE matrix_views SET name=?1, quadrants_json=?2, updated_at=?3 WHERE id=?4 AND user_id=?5",
                    params![next_name, next_q, now_iso(), id, user_id],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "matrix", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                let is_def: Option<i64> = tx
                    .query_row(
                        "SELECT is_default FROM matrix_views WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                match is_def {
                    None => Err(ApiError::NotFound("NOT_FOUND")),
                    Some(1) => Err(ApiError::BadRequest("CANNOT_DELETE_DEFAULT", "不能删除默认四象限".into())),
                    _ => {
                        tx.execute("DELETE FROM matrix_views WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                        Ok(())
                    }
                }
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "matrix", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Tags CRUD
    if method == "POST" && path == "/api/v1/tags" {
        let b = parse_body(body_bytes);
        let name = b
            .get("name")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .trim_start_matches('#')
            .to_string();
        if name.is_empty() {
            return json_res(400, json!({"error": "EMPTY_NAME"}));
        }
        let cand_id = gen_id("tag");
        let ts = now_iso();
        let color = b.get("color").and_then(|v| v.as_str()).unwrap_or("#2E9E83");
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT OR IGNORE INTO tags (id, user_id, name, color, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, 99, ?5, ?6)",
                params![cand_id, user_id, name, color, ts, ts],
            )?;
            let actual_id: String = tx.query_row(
                "SELECT id FROM tags WHERE user_id = ?1 AND name = ?2",
                params![user_id, name],
                |r| r.get(0),
            )?;
            Ok(actual_id)
        }) {
            Ok((actual_id, seq)) => {
                state.ws.broadcast(user_id, "tag", "create", Some(&actual_id), seq);
                json_res(201, json!({"id": actual_id, "name": name, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/tags/") {
        let id = &path["/api/v1/tags/".len()..];
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((old_name, old_color)) = tx
                    .query_row(
                        "SELECT name, COALESCE(color,'#2E9E83') FROM tags WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                let new_name = b
                    .get("name")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().trim_start_matches('#'))
                    .filter(|s| !s.is_empty())
                    .unwrap_or(&old_name)
                    .to_string();
                let new_color = b.get("color").and_then(|v| v.as_str()).unwrap_or(&old_color);
                let ts = now_iso();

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
                            params![new_color, ts, target_id, user_id],
                        )?;
                        tx.execute("DELETE FROM tags WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                    } else {
                        tx.execute(
                            "UPDATE tags SET name=?1, color=?2, updated_at=?3 WHERE id=?4 AND user_id=?5",
                            params![new_name, new_color, ts, id, user_id],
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
                        params![new_color, ts, id, user_id],
                    )?;
                }
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "tag", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                if let Some(old_name) = tx
                    .query_row(
                        "SELECT name FROM tags WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| r.get::<_, String>(0),
                    )
                    .optional()?
                {
                    tx.execute("DELETE FROM tags WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                    let ts = now_iso();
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
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "tag", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Filters CRUD
    if method == "POST" && path == "/api/v1/filters" {
        let b = parse_body(body_bytes);
        let name = b
            .get("name")
            .and_then(|v| v.as_str())
            .unwrap_or("自定义过滤器")
            .trim()
            .to_string();
        let id = gen_id("flt");
        let ts = now_iso();
        let rules = b
            .get("rules")
            .cloned()
            .unwrap_or_else(|| json!({"logic": "AND", "conditions": []}));
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT INTO filters (id, user_id, name, icon, color, rules_json, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, 'line.3.horizontal.decrease', ?4, ?5, 99, ?6, ?7)",
                params![id, user_id, name, b.get("color").and_then(|v| v.as_str()).unwrap_or("#2E9E83"), rules.to_string(), ts, ts],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "filter", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/filters/") {
        let id = &path["/api/v1/filters/".len()..];
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((cur_name, cur_col, cur_rules)) = tx
                    .query_row(
                        "SELECT name, COALESCE(color, '#2E9E83'), rules_json FROM filters WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?)),
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                tx.execute(
                    "UPDATE filters SET name=?1, color=?2, rules_json=?3, updated_at=?4 WHERE id=?5 AND user_id=?6",
                    params![
                        b.get("name").and_then(|v| v.as_str()).unwrap_or(&cur_name),
                        b.get("color").and_then(|v| v.as_str()).unwrap_or(&cur_col),
                        b.get("rules").map(|v| v.to_string()).unwrap_or(cur_rules),
                        now_iso(),
                        id,
                        user_id
                    ],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "filter", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                tx.execute("DELETE FROM filters WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "filter", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Independent Calendars & Calendar Events CRUD
    if method == "POST" && path == "/api/v1/calendars" {
        let b = parse_body(body_bytes);
        let name = b
            .get("name")
            .and_then(|v| v.as_str())
            .unwrap_or("新日历")
            .trim()
            .to_string();
        if name.is_empty() {
            return json_res(400, json!({"error": "EMPTY_NAME"}));
        }
        let id = gen_id("cal");
        let ts = now_iso();
        let color = b.get("color").and_then(|v| v.as_str()).unwrap_or("#3B82F6");
        let calendar_type = normalize_calendar_type(b.get("calendar_type").and_then(|v| v.as_str()), false);
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, 0, 1, 99, ?6, ?7)",
                params![id, user_id, name, color, calendar_type, ts, ts],
            )?;
            Db::log_activity(tx, user_id, "calendar", &id, "create", &format!("新建日历本：{}", name))?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "calendar", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "calendar_type": calendar_type, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/calendars/") {
        let id = &path["/api/v1/calendars/".len()..];
        if id.contains('/') {
            return json_res(400, json!({"error": "INVALID_ID"}));
        }
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((cur_name, cur_color, cur_vis, cur_sub, cur_type_raw)) = tx
                    .query_row(
                        "SELECT name, color, is_visible, COALESCE(is_subscribed, 0), calendar_type FROM calendars WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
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
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                let cur_type = normalize_calendar_type(cur_type_raw.as_deref(), cur_sub != 0);
                let next_name = b
                    .get("name")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty())
                    .unwrap_or(&cur_name);
                let next_color = b.get("color").and_then(|v| v.as_str()).unwrap_or(&cur_color);
                let next_vis = b
                    .get("is_visible")
                    .and_then(|v| v.as_bool().or_else(|| v.as_i64().map(|n| n != 0)))
                    .map(|v| if v { 1 } else { 0 })
                    .unwrap_or(cur_vis);
                let next_type = parse_calendar_type(b.get("calendar_type").and_then(|v| v.as_str())).unwrap_or(cur_type);
                let ts = now_iso();
                tx.execute(
                    "UPDATE calendars SET name=?1, color=?2, is_visible=?3, calendar_type=?4, updated_at=?5 WHERE id=?6 AND user_id=?7",
                    params![next_name, next_color, next_vis, next_type, ts, id, user_id],
                )?;
                tx.execute(
                    "UPDATE calendar_subscriptions SET name=?1, color=?2 WHERE calendar_id=?3 AND user_id=?4",
                    params![next_name, next_color, id, user_id],
                )?;
                Ok(next_type)
            }) {
                Ok((next_type, seq)) => {
                    state.ws.broadcast(user_id, "calendar", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "calendar_type": next_type, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                let is_def: Option<i64> = tx
                    .query_row(
                        "SELECT is_default FROM calendars WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                match is_def {
                    None => Err(ApiError::NotFound("NOT_FOUND")),
                    Some(1) => Err(ApiError::BadRequest(
                        "CANNOT_DELETE_DEFAULT_CALENDAR",
                        "不能删除默认日历".into(),
                    )),
                    _ => {
                        tx.execute(
                            "DELETE FROM calendar_subscriptions WHERE calendar_id=?1 AND user_id=?2",
                            params![id, user_id],
                        )?;
                        tx.execute(
                            "DELETE FROM calendar_events WHERE calendar_id=?1 AND user_id=?2",
                            params![id, user_id],
                        )?;
                        tx.execute("DELETE FROM calendars WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                        Ok(())
                    }
                }
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "calendar", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Third-Party Calendar Subscriptions (Presets & Custom .ics Feeds with Auto Month-End & New-Year Lifecycle)
    if method == "GET" && path == "/api/v1/calendar-subscriptions/presets" {
        return json_res(200, json!({"presets": presets_manifest_json()}));
    }

    if method == "GET" && path == "/api/v1/calendar-subscriptions" {
        return match state.db.read(|tx| Ok(load_subscriptions_json(tx, user_id)?)) {
            Ok((subs, seq)) => json_res(
                200,
                json!({
                    "subscriptions": subs,
                    "presets": presets_manifest_json(),
                    "syncSeq": seq
                }),
            ),
            Err(e) => api_err_res(e),
        };
    }

    if method == "POST" && path == "/api/v1/calendar-subscriptions" {
        let b = parse_body(body_bytes);
        let preset_key = b.get("preset_key").and_then(|v| v.as_str());
        let url = b.get("url").and_then(|v| v.as_str());
        let name = b.get("name").and_then(|v| v.as_str());
        let color = b.get("color").and_then(|v| v.as_str());
        let calendar_type = b.get("calendar_type").and_then(|v| v.as_str());
        let today = chrono::Local::now().date_naive();
        return match subscribe_third_party_calendar_with_fetcher(
            &state.db,
            &state.ws,
            user_id,
            preset_key,
            url,
            name,
            color,
            calendar_type,
            today,
            &fetch_remote_url,
        ) {
            Ok((sub, seq)) => {
                let cal_id = sub.get("calendar_id").and_then(|v| v.as_str()).unwrap_or("").to_string();
                json_res(201, json!({"id": cal_id, "subscription": sub, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if method == "POST" && path.starts_with("/api/v1/calendar-subscriptions/") && path.ends_with("/sync") {
        let sub_id = &path["/api/v1/calendar-subscriptions/".len()..path.len() - "/sync".len()];
        let today = chrono::Local::now().date_naive();
        use chrono::Datelike;
        let years = if today.month() == 12 && today.day() == 31 {
            vec![today.year(), today.year() + 1]
        } else {
            vec![today.year()]
        };
        return match sync_single_subscription_with_fetcher(
            &state.db,
            &state.ws,
            user_id,
            sub_id,
            &years,
            today,
            false,
            &fetch_remote_url,
        ) {
            Ok((sub, seq)) => json_res(200, json!({"subscription": sub, "syncSeq": seq})),
            Err(e) => api_err_res(e),
        };
    }

    if method == "DELETE" && path.starts_with("/api/v1/calendar-subscriptions/") {
        let sub_id = &path["/api/v1/calendar-subscriptions/".len()..];
        if sub_id.contains('/') {
            return json_res(400, json!({"error": "INVALID_ID"}));
        }
        return match delete_subscription(&state.db, &state.ws, user_id, sub_id) {
            Ok(seq) => json_res(200, json!({"ok": true, "syncSeq": seq})),
            Err(e) => api_err_res(e),
        };
    }

    if method == "POST" && path == "/api/v1/calendar-events" {
        let b = parse_body(body_bytes);
        let title = b
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("新日程")
            .trim()
            .to_string();
        if title.is_empty() {
            return json_res(400, json!({"error": "EMPTY_TITLE"}));
        }
        let id = gen_id("evt");
        let ts = now_iso();
        let today = ts[..10].to_string();
        let raw_cal_id = b.get("calendar_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty());
        let is_all_day = b.get("is_all_day").and_then(|v| v.as_bool()).unwrap_or(false);
        let default_start = if is_all_day {
            today.clone()
        } else {
            format!("{}T09:00:00", today)
        };
        let start_at = b
            .get("start_at")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .unwrap_or(&default_start)
            .to_string();
        let default_end = if is_all_day {
            start_at[..10.min(start_at.len())].to_string()
        } else {
            format!("{}T10:00:00", &start_at[..10.min(start_at.len())])
        };
        let end_at = b
            .get("end_at")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .unwrap_or(&default_end)
            .to_string();
        let location = b.get("location").and_then(|v| v.as_str()).unwrap_or("");
        let notes = b.get("notes").and_then(|v| v.as_str()).unwrap_or("");
        let repeat_json = b.get("repeatRule").filter(|v| !v.is_null()).map(|v| v.to_string());
        let reminders_str = b.get("reminders").cloned().unwrap_or(json!([])).to_string();

        return match state.db.mutate(|tx| {
            let target_cal = Db::resolve_valid_calendar(tx, user_id, raw_cal_id)?;
            tx.execute(
                "INSERT INTO calendar_events (id, user_id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, is_deleted, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12, ?13)",
                params![
                    id,
                    user_id,
                    target_cal,
                    title,
                    location,
                    notes,
                    start_at,
                    end_at,
                    if is_all_day { 1 } else { 0 },
                    repeat_json,
                    reminders_str,
                    ts,
                    ts
                ],
            )?;
            let ev = tx.query_row(
                &format!("{} WHERE id=?1 AND user_id=?2", CAL_EVENT_SELECT),
                params![id, user_id],
                hydrate_calendar_event_row,
            )?;
            Db::log_activity(tx, user_id, "calendar_event", &id, "create", &format!("新建日程：{}", title))?;
            Ok(ev)
        }) {
            Ok((ev, seq)) => {
                state.ws.broadcast(user_id, "calendar_event", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "event": ev, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/calendar-events/") {
        let id = &path["/api/v1/calendar-events/".len()..];
        if id.contains('/') {
            return json_res(400, json!({"error": "INVALID_ID"}));
        }
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some(cur) = tx
                    .query_row(
                        &format!("{} WHERE id=?1 AND user_id=?2 AND is_deleted=0", CAL_EVENT_SELECT),
                        params![id, user_id],
                        hydrate_calendar_event_row,
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                if let Some(exp_upd) = b.get("if_updated_at").and_then(|v| v.as_str()) {
                    if cur["updated_at"].as_str() != Some(exp_upd) {
                        return Err(ApiError::Conflict("CONFLICT", "该日程已被其他设备更新".into()));
                    }
                }

                let ts = now_iso();
                let requested_cal = b
                    .get("calendar_id")
                    .and_then(|v| v.as_str())
                    .or_else(|| cur["calendar_id"].as_str());
                let cal_id = Db::resolve_valid_calendar(tx, user_id, requested_cal)?;
                let title = b
                    .get("title")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| cur["title"].as_str().unwrap_or("日程"));
                let location = b
                    .get("location")
                    .and_then(|v| v.as_str())
                    .unwrap_or_else(|| cur["location"].as_str().unwrap_or(""));
                let notes = b
                    .get("notes")
                    .and_then(|v| v.as_str())
                    .unwrap_or_else(|| cur["notes"].as_str().unwrap_or(""));
                let start_at = b
                    .get("start_at")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| cur["start_at"].as_str().unwrap_or(""));
                let end_at = b
                    .get("end_at")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| cur["end_at"].as_str().unwrap_or(start_at));
                let is_all_day = b
                    .get("is_all_day")
                    .and_then(|v| v.as_bool())
                    .unwrap_or_else(|| cur["is_all_day"].as_bool().unwrap_or(false));
                let repeat_val = match b.get("repeatRule") {
                    Some(Value::Null) => None,
                    Some(v) => Some(v.to_string()),
                    None => (!cur["repeatRule"].is_null()).then(|| cur["repeatRule"].to_string()),
                };
                let reminders_str = b.get("reminders").unwrap_or(&cur["reminders"]).to_string();

                tx.execute(
                    "UPDATE calendar_events SET calendar_id=?1, title=?2, location=?3, notes=?4, start_at=?5, end_at=?6, is_all_day=?7, repeat_rule_json=?8, reminders_json=?9, updated_at=?10 WHERE id=?11 AND user_id=?12",
                    params![
                        cal_id,
                        title,
                        location,
                        notes,
                        start_at,
                        end_at,
                        if is_all_day { 1 } else { 0 },
                        repeat_val,
                        reminders_str,
                        ts,
                        id,
                        user_id
                    ],
                )?;
                let updated = tx.query_row(
                    &format!("{} WHERE id=?1 AND user_id=?2", CAL_EVENT_SELECT),
                    params![id, user_id],
                    hydrate_calendar_event_row,
                )?;
                Ok(updated)
            }) {
                Ok((updated, seq)) => {
                    state.ws.broadcast(user_id, "calendar_event", "update", Some(id), seq);
                    json_res(200, json!({"event": updated, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                tx.execute(
                    "UPDATE calendar_events SET is_deleted=1, updated_at=?1 WHERE id=?2 AND user_id=?3",
                    params![now_iso(), id, user_id],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "calendar_event", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Empty Trash
    if method == "DELETE" && path == "/api/v1/tasks/trash" {
        return match state.db.mutate(|tx| {
            tx.execute("DELETE FROM tasks WHERE status='deleted' AND user_id=?1", params![user_id])?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "task", "empty_trash", None, seq);
                json_res(200, json!({"ok": true, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    // Tasks Quick-Add (NLP)
    if method == "POST" && path == "/api/v1/tasks/quick-add" {
        let b = parse_body(body_bytes);
        let raw = b.get("text").and_then(|v| v.as_str()).unwrap_or("").trim();
        if raw.is_empty() {
            return json_res(400, json!({"error": "EMPTY_TEXT"}));
        }
        let parsed = parse_natural_task(raw);
        let id = gen_id("tsk");
        return match state.db.mutate(|tx| {
            let mut raw_lid: Option<String> = b
                .get("list_id")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string());
            if let Some(hint) = &parsed.list_hint {
                if let Some(found) = tx
                    .query_row(
                        "SELECT id FROM lists WHERE user_id=?1 AND name LIKE ?2 LIMIT 1",
                        params![user_id, format!("%{}%", hint)],
                        |r| r.get::<_, String>(0),
                    )
                    .optional()?
                {
                    raw_lid = Some(found);
                }
            }
            let (list_id, section_id) = Db::resolve_valid_list_and_section(
                tx,
                user_id,
                raw_lid.as_deref(),
                b.get("section_id").and_then(|v| v.as_str()),
            )?;

            let ts = now_iso();
            for tg in &parsed.tags {
                tx.execute(
                    "INSERT OR IGNORE INTO tags (id, user_id, name, color, created_at, updated_at) VALUES (?1, ?2, ?3, '#4772FA', ?4, ?5)",
                    params![gen_id("tag"), user_id, tg, ts, ts],
                )?;
            }
            let due = parsed
                .due_date
                .clone()
                .or_else(|| b.get("defaultDueDate").and_then(|v| v.as_str()).map(|s| s.to_string()));
            let start = parsed.start_date.clone().or_else(|| due.clone());
            let explicit_quad = normalize_quadrant(b.get("quadrant").and_then(|v| v.as_str()));
            let prio = b
                .get("priority")
                .and_then(|v| v.as_i64())
                .or_else(|| explicit_quad.map(priority_for_quadrant))
                .unwrap_or(parsed.priority);
            let quadrant = explicit_quad.unwrap_or_else(|| quadrant_for_priority(prio));

            tx.execute(
                "INSERT INTO tasks (id, user_id, list_id, section_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, tags_json, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, '', 'task', 'todo', ?6, ?7, 0, ?8, ?9, ?10, ?11, ?12, ?13, ?14)",
                params![
                    id,
                    user_id,
                    list_id,
                    section_id,
                    parsed.title,
                    prio,
                    quadrant,
                    start,
                    due,
                    if parsed.is_all_day { 1 } else { 0 },
                    parsed.repeat_rule.as_ref().map(|v| v.to_string()),
                    json!(parsed.tags).to_string(),
                    ts,
                    ts
                ],
            )?;
            let task = tx.query_row(
                &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                params![id, user_id],
                hydrate_task_row,
            )?;
            Db::log_activity(tx, user_id, "task", &id, "create", &format!("快速创建：{}", parsed.title))?;
            Ok(task)
        }) {
            Ok((task, seq)) => {
                state.ws.broadcast(user_id, "task", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "task": task, "parsed": parsed, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    // Create Task / Note
    if method == "POST" && path == "/api/v1/tasks" {
        let b = parse_body(body_bytes);
        let kind = if b.get("kind").and_then(|v| v.as_str()) == Some("note") {
            "note"
        } else {
            "task"
        };
        let id = gen_id(if kind == "note" { "note" } else { "tsk" });
        let ts = now_iso();
        let title = b.get("title").and_then(|v| v.as_str()).unwrap_or("未命名").trim().to_string();
        let tags_val = b.get("tags").cloned().unwrap_or(json!([]));

        return match state.db.mutate(|tx| {
            let (list_id, section_id) = Db::resolve_valid_list_and_section(
                tx,
                user_id,
                b.get("list_id").and_then(|v| v.as_str()),
                b.get("section_id").and_then(|v| v.as_str()),
            )?;
            let parent_id: Option<String> = match b.get("parent_id").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                Some(pid) => tx
                    .query_row(
                        "SELECT id FROM tasks WHERE id=?1 AND user_id=?2",
                        params![pid, user_id],
                        |r| r.get(0),
                    )
                    .optional()?,
                None => None,
            };
            if let Some(arr) = tags_val.as_array() {
                for tg in arr.iter().filter_map(|v| v.as_str()).map(|s| s.trim().trim_start_matches('#')).filter(|s| !s.is_empty()) {
                    tx.execute(
                        "INSERT OR IGNORE INTO tags (id, user_id, name, color, created_at, updated_at) VALUES (?1, ?2, ?3, '#4772FA', ?4, ?5)",
                        params![gen_id("tag"), user_id, tg, ts, ts],
                    )?;
                }
            }
            let explicit_quad = normalize_quadrant(b.get("quadrant").and_then(|v| v.as_str()));
            let prio = b
                .get("priority")
                .and_then(|v| v.as_i64())
                .or_else(|| explicit_quad.map(priority_for_quadrant))
                .unwrap_or(0);
            let quadrant = explicit_quad.unwrap_or_else(|| quadrant_for_priority(prio));
            tx.execute(
                "INSERT INTO tasks (id, user_id, list_id, section_id, parent_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20)",
                params![
                    id,
                    user_id,
                    list_id,
                    section_id,
                    parent_id,
                    title,
                    b.get("content").and_then(|v| v.as_str()).unwrap_or(""),
                    kind,
                    b.get("status").and_then(|v| v.as_str()).unwrap_or("todo"),
                    prio,
                    quadrant,
                    if b.get("is_pinned").and_then(|v| v.as_bool()).unwrap_or(false) { 1 } else { 0 },
                    b.get("start_date").and_then(|v| v.as_str()),
                    b.get("due_date").and_then(|v| v.as_str()),
                    if b.get("is_all_day").and_then(|v| v.as_bool()) == Some(false) { 0 } else { 1 },
                    b.get("repeatRule").filter(|v| !v.is_null()).map(|v| v.to_string()),
                    b.get("checklist").cloned().unwrap_or(json!([])).to_string(),
                    tags_val.to_string(),
                    ts,
                    ts
                ],
            )?;
            let task = tx.query_row(
                &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                params![id, user_id],
                hydrate_task_row,
            )?;
            Db::log_activity(tx, user_id, "task", &id, "create", &format!("创建：{}", title))?;
            Ok(task)
        }) {
            Ok((task, seq)) => {
                state.ws.broadcast(user_id, "task", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "task": task, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    // Skip Recurring Task
    if method == "POST" && path.starts_with("/api/v1/tasks/") && path.ends_with("/skip") {
        let id = &path["/api/v1/tasks/".len()..path.len() - "/skip".len()];
        return match state.db.mutate(|tx| {
            let row: Option<(Option<String>, Option<String>, Option<String>)> = tx
                .query_row(
                    "SELECT start_date, due_date, repeat_rule_json FROM tasks WHERE id=?1 AND user_id=?2",
                    params![id, user_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            let Some((s, d, Some(rjson))) = row else {
                return Err(ApiError::BadRequest("NOT_RECURRING", "非重复任务".into()));
            };
            if let Ok(rule) = serde_json::from_str::<Value>(&rjson) {
                if let Some((ns, nd, nr)) = compute_next_recurrence(&rule, s.as_deref(), d.as_deref()) {
                    tx.execute(
                        "UPDATE tasks SET start_date=?1, due_date=?2, repeat_rule_json=?3, updated_at=?4 WHERE id=?5 AND user_id=?6",
                        params![ns, nd, nr.map(|v| v.to_string()), now_iso(), id, user_id],
                    )?;
                }
            }
            let task = tx.query_row(
                &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                params![id, user_id],
                hydrate_task_row,
            )?;
            Ok(task)
        }) {
            Ok((task, seq)) => {
                state.ws.broadcast(user_id, "task", "update", Some(id), seq);
                json_res(200, json!({"task": task, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    // Patch / Delete Task
    if path.starts_with("/api/v1/tasks/") {
        let id = &path["/api/v1/tasks/".len()..];
        if !id.contains('/') && method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some(cur) = tx
                    .query_row(
                        &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                        params![id, user_id],
                        hydrate_task_row,
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                if let Some(exp_upd) = b.get("if_updated_at").and_then(|v| v.as_str()) {
                    if cur["updated_at"].as_str() != Some(exp_upd) {
                        return Err(ApiError::Conflict("CONFLICT", "该任务已被其他设备更新".into()));
                    }
                }

                let ts = now_iso();
                let cur_status = cur["status"].as_str().unwrap_or("todo");
                let next_status = b.get("status").and_then(|v| v.as_str()).unwrap_or(cur_status);
                let became_done = cur_status != "done" && next_status == "done";
                let completed_at = if next_status == "done" {
                    Some(
                        cur["completed_at"]
                            .as_str()
                            .map(|s| s.to_string())
                            .unwrap_or_else(|| ts.clone()),
                    )
                } else if next_status == "todo" {
                    None
                } else {
                    cur["completed_at"].as_str().map(|s| s.to_string())
                };

                let opt_str_field = |k: &str| -> Option<String> {
                    match b.get(k) {
                        Some(Value::Null) => None,
                        Some(Value::String(s)) => Some(s.clone()),
                        _ => cur.get(k).and_then(|v| v.as_str()).map(|s| s.to_string()),
                    }
                };

                let raw_list_id = opt_str_field("list_id");
                let raw_section_id = opt_str_field("section_id");
                let (list_id, section_id) = Db::resolve_valid_list_and_section(
                    tx,
                    user_id,
                    raw_list_id.as_deref(),
                    raw_section_id.as_deref(),
                )?;

                let title = b
                    .get("title")
                    .and_then(|v| v.as_str())
                    .unwrap_or_else(|| cur["title"].as_str().unwrap_or(""));
                let content = b
                    .get("content")
                    .and_then(|v| v.as_str())
                    .unwrap_or_else(|| cur["content"].as_str().unwrap_or(""));
                let kind = b
                    .get("kind")
                    .and_then(|v| v.as_str())
                    .unwrap_or_else(|| cur["kind"].as_str().unwrap_or("task"));
                let has_quad_patch = b.get("quadrant").is_some();
                let has_prio_patch = b.get("priority").is_some();
                let cur_quad = cur.get("quadrant").and_then(|v| v.as_str()).map(|s| s.to_string());
                let cur_prio = cur["priority"].as_i64().unwrap_or(0);
                let (priority, quadrant) = match (
                    b.get("priority").and_then(|v| v.as_i64()),
                    b.get("quadrant"),
                ) {
                    (Some(p), Some(qv)) => {
                        let q = qv.as_str().and_then(|s| normalize_quadrant(Some(s))).map(|s| s.to_string());
                        (p, q)
                    }
                    (None, Some(qv)) => {
                        let q = qv.as_str().and_then(|s| normalize_quadrant(Some(s))).map(|s| s.to_string());
                        let p = q.as_deref().map(priority_for_quadrant).unwrap_or(cur_prio);
                        (p, q)
                    }
                    (Some(p), None) if has_prio_patch && !has_quad_patch => {
                        (p, Some(quadrant_for_priority(p).to_string()))
                    }
                    _ => (cur_prio, cur_quad),
                };
                let is_pinned = b
                    .get("is_pinned")
                    .and_then(|v| v.as_bool())
                    .unwrap_or_else(|| cur["is_pinned"].as_bool().unwrap_or(false));
                let start_date = opt_str_field("start_date");
                let due_date = opt_str_field("due_date");
                let is_all_day = b
                    .get("is_all_day")
                    .and_then(|v| v.as_bool())
                    .unwrap_or_else(|| cur["is_all_day"].as_bool().unwrap_or(true));
                let repeat_val = match b.get("repeatRule") {
                    Some(Value::Null) => None,
                    Some(v) => Some(v.to_string()),
                    None => (!cur["repeatRule"].is_null()).then(|| cur["repeatRule"].to_string()),
                };
                let checklist_str = b.get("checklist").unwrap_or(&cur["checklist"]).to_string();
                let tags_ref = b.get("tags").unwrap_or(&cur["tags"]);
                if let Some(arr) = b.get("tags").and_then(|v| v.as_array()) {
                    for tg in arr
                        .iter()
                        .filter_map(|v| v.as_str())
                        .map(|s| s.trim().trim_start_matches('#'))
                        .filter(|s| !s.is_empty())
                    {
                        tx.execute(
                            "INSERT OR IGNORE INTO tags (id, user_id, name, color, created_at, updated_at) VALUES (?1, ?2, ?3, '#4772FA', ?4, ?5)",
                            params![gen_id("tag"), user_id, tg, ts, ts],
                        )?;
                    }
                }
                let tags_str = tags_ref.to_string();

                tx.execute(
                    "UPDATE tasks SET list_id=?1, section_id=?2, title=?3, content=?4, kind=?5, status=?6, priority=?7, quadrant=?8, is_pinned=?9, start_date=?10, due_date=?11, is_all_day=?12, repeat_rule_json=?13, checklist_json=?14, tags_json=?15, completed_at=?16, updated_at=?17 WHERE id=?18 AND user_id=?19",
                    params![
                        list_id,
                        section_id,
                        title,
                        content,
                        kind,
                        next_status,
                        priority,
                        quadrant,
                        if is_pinned { 1 } else { 0 },
                        start_date,
                        due_date,
                        if is_all_day { 1 } else { 0 },
                        repeat_val,
                        checklist_str,
                        tags_str,
                        completed_at,
                        ts,
                        id,
                        user_id
                    ],
                )?;

                // Atomic recurrence / Ebbinghaus next instance spawning (exact-once guaranteed by IMMEDIATE tx)
                let mut next_recurring = Value::Null;
                if became_done && !cur["repeatRule"].is_null() {
                    if let Some((ns, nd, nr)) = compute_next_recurrence(
                        &cur["repeatRule"],
                        cur["start_date"].as_str(),
                        cur["due_date"].as_str(),
                    ) {
                        let nid = gen_id("tsk");
                        tx.execute(
                            "INSERT INTO tasks (id, user_id, list_id, section_id, title, content, kind, status, priority, quadrant, is_pinned, start_date, due_date, is_all_day, repeat_rule_json, checklist_json, tags_json, created_at, updated_at)
                             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 'todo', ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18)",
                            params![
                                nid,
                                user_id,
                                list_id,
                                section_id,
                                title,
                                content,
                                kind,
                                priority,
                                quadrant,
                                if is_pinned { 1 } else { 0 },
                                ns,
                                nd,
                                if is_all_day { 1 } else { 0 },
                                nr.map(|v| v.to_string()),
                                checklist_str,
                                tags_str,
                                ts,
                                ts
                            ],
                        )?;
                        next_recurring = tx.query_row(
                            &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                            params![nid, user_id],
                            hydrate_task_row,
                        )?;
                    }
                }

                if became_done {
                    Db::log_activity(tx, user_id, "task", id, "complete", &format!("完成：{}", title))?;
                }
                let updated = tx.query_row(
                    &format!("{} WHERE id=?1 AND user_id=?2", TASK_SELECT),
                    params![id, user_id],
                    hydrate_task_row,
                )?;
                Ok((updated, next_recurring))
            }) {
                Ok(((updated, next_recurring), seq)) => {
                    state.ws.broadcast(user_id, "task", "update", Some(id), seq);
                    json_res(
                        200,
                        json!({"task": updated, "nextRecurringTask": next_recurring, "syncSeq": seq}),
                    )
                }
                Err(e) => api_err_res(e),
            };
        }

        if !id.contains('/') && method == "DELETE" {
            let perm = query.get("permanent").map(|s| s.as_str()) == Some("1");
            return match state.db.mutate(|tx| {
                if perm {
                    tx.execute("DELETE FROM tasks WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                } else {
                    tx.execute(
                        "UPDATE tasks SET status='deleted', updated_at=?1 WHERE id=?2 AND user_id=?3",
                        params![now_iso(), id, user_id],
                    )?;
                }
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "task", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Countdowns
    if method == "POST" && path == "/api/v1/countdowns" {
        let b = parse_body(body_bytes);
        let id = gen_id("cd");
        let ts = now_iso();
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT INTO countdowns (id, user_id, title, target_date, mode, include_start_day, cover_gradient, tape_color, note, show_in_calendar, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, '#FDE047', ?8, 1, 99, ?9, ?10)",
                params![
                    id,
                    user_id,
                    b.get("title").and_then(|v| v.as_str()).unwrap_or("纪念日"),
                    b.get("target_date").and_then(|v| v.as_str()).unwrap_or(&ts[..10]),
                    if b.get("mode").and_then(|v| v.as_str()) == Some("countup") { "countup" } else { "countdown" },
                    if b.get("include_start_day").and_then(|v| v.as_bool()).unwrap_or(false) { 1 } else { 0 },
                    b.get("cover_gradient").and_then(|v| v.as_str()).unwrap_or("emerald"),
                    b.get("note").and_then(|v| v.as_str()).unwrap_or(""),
                    ts,
                    ts
                ],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "countdown", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/countdowns/") {
        let id = &path["/api/v1/countdowns/".len()..];
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((t, td, m, inc, cg, nt)) = tx
                    .query_row(
                        "SELECT title, target_date, mode, include_start_day, cover_gradient, note FROM countdowns WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| {
                            Ok((
                                r.get::<_, String>(0)?,
                                r.get::<_, String>(1)?,
                                r.get::<_, String>(2)?,
                                r.get::<_, i64>(3)?,
                                r.get::<_, String>(4)?,
                                r.get::<_, String>(5)?,
                            ))
                        },
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                let next_inc = b
                    .get("include_start_day")
                    .and_then(|v| v.as_bool())
                    .map(|v| if v { 1 } else { 0 })
                    .unwrap_or(inc);
                tx.execute(
                    "UPDATE countdowns SET title=?1, target_date=?2, mode=?3, include_start_day=?4, cover_gradient=?5, note=?6, updated_at=?7 WHERE id=?8 AND user_id=?9",
                    params![
                        b.get("title").and_then(|v| v.as_str()).unwrap_or(&t),
                        b.get("target_date").and_then(|v| v.as_str()).unwrap_or(&td),
                        b.get("mode").and_then(|v| v.as_str()).unwrap_or(&m),
                        next_inc,
                        b.get("cover_gradient").and_then(|v| v.as_str()).unwrap_or(&cg),
                        b.get("note").and_then(|v| v.as_str()).unwrap_or(&nt),
                        now_iso(),
                        id,
                        user_id
                    ],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "countdown", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                tx.execute("DELETE FROM countdowns WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "countdown", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Sticky Notes
    if method == "POST" && path == "/api/v1/sticky-notes" {
        let b = parse_body(body_bytes);
        let id = gen_id("stk");
        let ts = now_iso();
        return match state.db.mutate(|tx| {
            tx.execute(
                "INSERT INTO sticky_notes (id, user_id, title, content, paper_color, checklist_json, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![
                    id,
                    user_id,
                    b.get("title").and_then(|v| v.as_str()).unwrap_or("桌面便签"),
                    b.get("content").and_then(|v| v.as_str()).unwrap_or(""),
                    b.get("paper_color").and_then(|v| v.as_str()).unwrap_or("yellow"),
                    b.get("checklist").cloned().unwrap_or(json!([])).to_string(),
                    ts,
                    ts
                ],
            )?;
            Ok(())
        }) {
            Ok(((), seq)) => {
                state.ws.broadcast(user_id, "sticky", "create", Some(&id), seq);
                json_res(201, json!({"id": id, "syncSeq": seq}))
            }
            Err(e) => api_err_res(e),
        };
    }

    if path.starts_with("/api/v1/sticky-notes/") {
        let id = &path["/api/v1/sticky-notes/".len()..];
        if method == "PATCH" {
            let b = parse_body(body_bytes);
            return match state.db.mutate(|tx| {
                let Some((t, c, p, ck)) = tx
                    .query_row(
                        "SELECT title, content, paper_color, checklist_json FROM sticky_notes WHERE id=?1 AND user_id=?2",
                        params![id, user_id],
                        |r| {
                            Ok((
                                r.get::<_, String>(0)?,
                                r.get::<_, String>(1)?,
                                r.get::<_, String>(2)?,
                                r.get::<_, String>(3)?,
                            ))
                        },
                    )
                    .optional()?
                else {
                    return Err(ApiError::NotFound("NOT_FOUND"));
                };
                tx.execute(
                    "UPDATE sticky_notes SET title=?1, content=?2, paper_color=?3, checklist_json=?4, updated_at=?5 WHERE id=?6 AND user_id=?7",
                    params![
                        b.get("title").and_then(|v| v.as_str()).unwrap_or(&t),
                        b.get("content").and_then(|v| v.as_str()).unwrap_or(&c),
                        b.get("paper_color").and_then(|v| v.as_str()).unwrap_or(&p),
                        b.get("checklist").map(|v| v.to_string()).unwrap_or(ck),
                        now_iso(),
                        id,
                        user_id
                    ],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "sticky", "update", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
        if method == "DELETE" {
            return match state.db.mutate(|tx| {
                tx.execute("DELETE FROM sticky_notes WHERE id=?1 AND user_id=?2", params![id, user_id])?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "sticky", "delete", Some(id), seq);
                    json_res(200, json!({"ok": true, "syncSeq": seq}))
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    // Stats / Activities / ICS / Backup (Read Snapshot scoped to `user_id`)
    if method == "GET" && path == "/api/v1/stats/overview" {
        return match state.db.read(|tx| Ok(compute_overview_stats(tx, user_id))) {
            Ok((stats, _)) => json_res(200, stats),
            Err(e) => api_err_res(e),
        };
    }

    if method == "GET" && path == "/api/v1/activities" {
        return match state.db.read(|tx| {
            let mut stmt = tx.prepare(
                "SELECT id, entity_type, action, summary, created_at FROM activity_logs WHERE user_id=?1 ORDER BY created_at DESC LIMIT 60",
            )?;
            let acts: Vec<Value> = stmt
                .query_map(params![user_id], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "entity_type": r.get::<_, String>(1)?,
                        "action": r.get::<_, String>(2)?,
                        "summary": r.get::<_, String>(3)?,
                        "created_at": r.get::<_, String>(4)?
                    }))
                })?
                .flatten()
                .collect();
            Ok(acts)
        }) {
            Ok((acts, _)) => json_res(200, json!({"activities": acts})),
            Err(e) => api_err_res(e),
        };
    }

    if (method == "GET" || method == "HEAD") && path == "/api/v1/calendar/feed.ics" {
        return match state.db.read(|tx| Ok(generate_full_ics_feed(tx, user_id, None))) {
            Ok((ics, _)) => HttpResponse::with_headers(
                200,
                "text/calendar; charset=utf-8",
                Vec::new(),
                ics.into_bytes(),
            ),
            Err(e) => api_err_res(e),
        };
    }

    if method == "GET" && path == "/api/v1/backup/export" {
        return match state.db.read(|tx| {
            let seq = Db::get_sync_seq(tx);
            export_workspace_snapshot(tx, user_id, seq)
        }) {
            Ok((snapshot, _)) => {
                let fname = format!("laplace-list-backup-{}.json", chrono::Local::now().format("%Y%m%d-%H%M%S"));
                HttpResponse::with_headers(
                    200,
                    "application/json; charset=utf-8",
                    vec![(
                        "Content-Disposition".to_string(),
                        format!("attachment; filename=\"{}\"", fname),
                    )],
                    snapshot.to_string().into_bytes(),
                )
            }
            Err(e) => api_err_res(e),
        };
    }

    if method == "POST" && path == "/api/v1/backup/import" {
        let b: Value = match serde_json::from_slice(body_bytes) {
            Ok(v) => v,
            Err(_) => {
                return json_res(
                    400,
                    json!({"error": "INVALID_JSON", "message": "导入失败：文件不是有效的 JSON 格式"}),
                )
            }
        };
        let mode = query
            .get("mode")
            .map(|s| s.as_str())
            .or_else(|| b.get("mode").and_then(|v| v.as_str()))
            .or_else(|| b.get("importMode").and_then(|v| v.as_str()))
            .unwrap_or("merge");
        let backup_payload = b.get("backup").or_else(|| b.get("data")).unwrap_or(&b);
        return match import_workspace_snapshot(&state.db, &state.ws, user_id, backup_payload, mode) {
            Ok((counts, seq)) => json_res(
                200,
                json!({
                    "ok": true,
                    "syncSeq": seq,
                    "imported": counts
                }),
            ),
            Err(e) => api_err_res(e),
        };
    }

    json_res(404, json!({"error": "NOT_FOUND", "path": path}))
}

fn write_http_response(stream: &mut TcpStream, req_method: &str, resp: HttpResponse, accept_gzip: bool) {
    let reason = match resp.status {
        200 => "OK",
        201 => "Created",
        204 => "No Content",
        207 => "Multi-Status",
        301 => "Moved Permanently",
        302 => "Found",
        304 => "Not Modified",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        409 => "Conflict",
        412 => "Precondition Failed",
        500 => "Internal Server Error",
        _ => "Error",
    };

    let mut extra_hdrs = String::new();
    for (k, v) in &resp.headers {
        extra_hdrs.push_str(&format!("{}: {}\r\n", k, v));
    }

    let is_head = req_method == "HEAD";
    let no_body_status = resp.status == 204 || resp.status == 304;

    if !is_head && !no_body_status && accept_gzip && resp.body.len() > 1024 && resp.status != 207 {
        let mut enc = GzEncoder::new(Vec::new(), Compression::fast());
        if enc.write_all(&resp.body).is_ok() {
            if let Ok(gz) = enc.finish() {
                let head = format!(
                    "HTTP/1.1 {} {}\r\nContent-Type: {}\r\n{}Content-Encoding: gzip\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    resp.status, reason, resp.content_type, extra_hdrs, gz.len()
                );
                let _ = stream.write_all(head.as_bytes());
                let _ = stream.write_all(&gz);
                return;
            }
        }
    }

    let content_len = if no_body_status { 0 } else { resp.body.len() };
    let ct_line = if resp.content_type.is_empty() || no_body_status {
        String::new()
    } else {
        format!("Content-Type: {}\r\n", resp.content_type)
    };
    let head = format!(
        "HTTP/1.1 {} {}\r\n{}{}Content-Length: {}\r\nConnection: close\r\n\r\n",
        resp.status, reason, ct_line, extra_hdrs, content_len
    );
    let _ = stream.write_all(head.as_bytes());
    if !is_head && !no_body_status && !resp.body.is_empty() {
        let _ = stream.write_all(&resp.body);
    }
}
