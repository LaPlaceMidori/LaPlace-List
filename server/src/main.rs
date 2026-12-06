mod backup;
mod caldav;
mod config;
mod db;
mod engines;
mod http;
mod subscriptions;
mod ws;

use std::net::TcpListener;
use std::sync::Arc;
use std::thread;

use crate::config::Config;
use crate::db::Db;
use crate::http::{handle_connection, AppState};
use crate::ws::WsHub;

fn main() {
    let cfg = Config::load();
    let db = Db::open(&cfg.db_path).expect("failed to open SQLite database");
    let master_key = db.ensure_master_key(&cfg);
    db.seed_initial_data();

    let bind_addr = format!("{}:{}", cfg.host, cfg.port);
    let listener = TcpListener::bind(&bind_addr).expect("failed to bind TCP port");

    println!();
    println!("==============================================================");
    println!("  🦀 LaPlace List Server v2.0.0 (Pure Rust Headless Engine)");
    println!("  🔗 API URL   : http://127.0.0.1:{}", cfg.port);
    println!("  📅 CalDAV    : http://127.0.0.1:{}/caldav/", cfg.port);
    println!("  🔑 AdminKey  : {} (固定唯一管理员密钥)", master_key);
    println!("  🔌 WebSocket : ws://127.0.0.1:{}/ws", cfg.port);
    println!("  🤖 MCP RPC   : http://127.0.0.1:{}/mcp", cfg.port);
    println!("  💾 SQLite DB : {}", cfg.db_path.display());
    println!("==============================================================");
    println!();

    let state = Arc::new(AppState {
        db,
        ws: WsHub::new(),
    });
    crate::subscriptions::spawn_subscription_scheduler(Arc::clone(&state));

    for incoming in listener.incoming().flatten() {
        let st = Arc::clone(&state);
        // Ultra-slim 256KB stack per connection thread for rock-bottom RSS
        let _ = thread::Builder::new()
            .stack_size(256 * 1024)
            .spawn(move || handle_connection(incoming, st));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::ADMIN_USER_ID;
    use crate::engines::{compute_next_recurrence, handle_mcp_rpc, parse_natural_task};
    use crate::http::route_request;
    use serde_json::{json, Value};
    use std::collections::HashMap;
    use std::sync::Barrier;

    fn make_auth_headers(api_key: &str) -> HashMap<String, String> {
        let mut h = HashMap::new();
        h.insert("x-api-key".to_string(), api_key.to_string());
        h
    }

    #[test]
    fn test_nlp_and_ebbinghaus_and_mcp() {
        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_rust_test_key".into();
        let db = Db::open_memory().unwrap();
        let master = db.ensure_master_key(&cfg);
        assert_eq!(master, "lp_live_rust_test_key");
        assert!(db.verify_api_key("lp_live_rust_test_key").is_some());
        assert!(db.verify_api_key("wrong").is_none());
        db.seed_initial_data();

        let parsed = parse_natural_task("明天 14:00-15:30 复习 Rust 内存模型 !高 #Rust服务端 艾宾浩斯");
        assert_eq!(parsed.priority, 5);
        assert!(parsed.tags.contains(&"Rust服务端".to_string()));
        let rule = parsed.repeat_rule.unwrap();
        let (_, next_due, next_rule) =
            compute_next_recurrence(&rule, parsed.start_date.as_deref(), parsed.due_date.as_deref()).unwrap();
        assert!(next_due.is_some());
        assert_eq!(next_rule.unwrap()["ebbinghausStep"], 1);

        let ws = WsHub::new();
        // Verify MCP create_tasks gracefully falls back to NULL list_id when given a non-existent list_id
        let rpc = handle_mcp_rpc(
            &db,
            &ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0",
                "id": 1,
                "method": "tools/call",
                "params": {
                    "name": "create_tasks",
                    "arguments": {
                        "tasks": [{"title": "MCP Rust 任务", "priority": 5, "list_id": "lst_deleted_ghost"}]
                    }
                }
            }),
        );
        assert_eq!(rpc["result"]["isError"], false);
        let text = rpc["result"]["content"][0]["text"].as_str().unwrap();
        assert!(text.contains("MCP Rust 任务"));

        // Verify MCP manage_preferences updates global schedule reminder rules
        let pref_rpc = handle_mcp_rpc(
            &db,
            &ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0",
                "id": 2,
                "method": "tools/call",
                "params": {
                    "name": "manage_preferences",
                    "arguments": {
                        "action": "update",
                        "scheduleNotifyEnabled": true,
                        "scheduleNotifyMode": "both",
                        "scheduleLeadMinutes": 15
                    }
                }
            }),
        );
        assert_eq!(pref_rpc["result"]["isError"], false);
        let pref_out: Value = serde_json::from_str(pref_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(pref_out["preferences"]["scheduleLeadMinutes"], 15);
        assert_eq!(pref_out["preferences"]["scheduleNotifyMode"], "both");

        // Verify MCP manage_calendar creates & queries event with reminder_mode + lead_minutes -> [15, 0]
        let cal_rpc = handle_mcp_rpc(
            &db,
            &ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "create_event",
                        "title": "MCP 每日晨会",
                        "start_at": "2026-12-03T09:30:00",
                        "end_at": "2026-12-03T10:00:00",
                        "repeat_type": "daily",
                        "reminder_mode": "both",
                        "lead_minutes": 20
                    }
                }
            }),
        );
        assert_eq!(cal_rpc["result"]["isError"], false);
        let cal_out: Value = serde_json::from_str(cal_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(cal_out["created"][0]["reminders"], json!([20, 0]));

        let q_rpc = handle_mcp_rpc(
            &db,
            &ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0",
                "id": 4,
                "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {"action": "query_events", "search": "晨会"}
                }
            }),
        );
        let q_out: Value = serde_json::from_str(q_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(q_out["events"][0]["reminders"], json!([20, 0]));
    }

    #[test]
    fn test_wal_multi_client_concurrent_rw_and_fk_races() {
        let tmp_dir = std::env::temp_dir().join(format!("laplace_wal_stress_{}", crate::db::gen_id("t")));
        let _ = std::fs::create_dir_all(&tmp_dir);
        let db_path = tmp_dir.join("stress.sqlite");

        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_stress_master_key".into();
        let db = Db::open(&db_path).unwrap();
        let key = db.ensure_master_key(&cfg);
        db.seed_initial_data();

        let state = Arc::new(AppState { db, ws: WsHub::new() });
        let headers = make_auth_headers(&key);
        let empty_q = HashMap::new();

        // Seed 1 shared list, 1 shared calendar, 1 shared multi-field task, and 1 recurring task
        let r_list = route_request(
            "POST",
            "/api/v1/lists",
            &empty_q,
            &headers,
            json!({"name": "即将被并发删除的清单"}).to_string().as_bytes(),
            &state,
        );
        assert_eq!(r_list.status, 201);
        let shared_list_id = serde_json::from_slice::<Value>(&r_list.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();

        let r_cal = route_request(
            "POST",
            "/api/v1/calendars",
            &empty_q,
            &headers,
            json!({"name": "即将被并发删除的日历"}).to_string().as_bytes(),
            &state,
        );
        assert_eq!(r_cal.status, 201);
        let shared_cal_id = serde_json::from_slice::<Value>(&r_cal.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();

        let r_shared_task = route_request(
            "POST",
            "/api/v1/tasks",
            &empty_q,
            &headers,
            json!({"title": "初始标题", "content": "初始备注", "priority": 0})
                .to_string()
                .as_bytes(),
            &state,
        );
        assert_eq!(r_shared_task.status, 201);
        let shared_task_id = serde_json::from_slice::<Value>(&r_shared_task.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();

        let r_rec_task = route_request(
            "POST",
            "/api/v1/tasks",
            &empty_q,
            &headers,
            json!({
                "title": "每日打卡重复任务",
                "due_date": "2026-12-03",
                "start_date": "2026-12-03",
                "repeatRule": {"type": "daily", "interval": 1, "basis": "due"}
            })
            .to_string()
            .as_bytes(),
            &state,
        );
        assert_eq!(r_rec_task.status, 201);
        let rec_task_id = serde_json::from_slice::<Value>(&r_rec_task.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();

        // Spawn 10 concurrent threads simulating simultaneous multi-device traffic
        let barrier = Arc::new(Barrier::new(10));
        let mut handles = Vec::new();

        // Threads 0..4: 4 clients each creating 20 distinct tasks & events targeting shared_list_id / shared_cal_id
        for client_idx in 0..4 {
            let st = Arc::clone(&state);
            let bar = Arc::clone(&barrier);
            let h = headers.clone();
            let lid = shared_list_id.clone();
            let cid = shared_cal_id.clone();
            handles.push(thread::spawn(move || {
                let q = HashMap::new();
                bar.wait();
                for i in 0..20 {
                    let resp = route_request(
                        "POST",
                        "/api/v1/tasks",
                        &q,
                        &h,
                        json!({
                            "title": format!("Client-{}-Task-{}", client_idx, i),
                            "list_id": lid,
                            "tags": [format!("tag_{}", client_idx)]
                        })
                        .to_string()
                        .as_bytes(),
                        &st,
                    );
                    assert_eq!(resp.status, 201, "concurrent task create must never fail");
                    let tid = serde_json::from_slice::<Value>(&resp.body).unwrap()["id"]
                        .as_str()
                        .unwrap()
                        .to_string();

                    let p_resp = route_request(
                        "PATCH",
                        &format!("/api/v1/tasks/{}", tid),
                        &q,
                        &h,
                        json!({"priority": 3}).to_string().as_bytes(),
                        &st,
                    );
                    assert_eq!(p_resp.status, 200, "concurrent task patch must never fail");

                    let ev_resp = route_request(
                        "POST",
                        "/api/v1/calendar-events",
                        &q,
                        &h,
                        json!({
                            "title": format!("Client-{}-Event-{}", client_idx, i),
                            "calendar_id": cid,
                            "start_at": "2026-12-03",
                            "end_at": "2026-12-03",
                            "is_all_day": true
                        })
                        .to_string()
                        .as_bytes(),
                        &st,
                    );
                    assert_eq!(ev_resp.status, 201, "concurrent event create must never fail");
                }
            }));
        }

        // Thread 4: Deletes shared_list_id & shared_cal_id mid-flight while Threads 0..4 are inserting into them!
        {
            let st = Arc::clone(&state);
            let bar = Arc::clone(&barrier);
            let h = headers.clone();
            let lid = shared_list_id.clone();
            let cid = shared_cal_id.clone();
            handles.push(thread::spawn(move || {
                let q = HashMap::new();
                bar.wait();
                let r1 = route_request("DELETE", &format!("/api/v1/lists/{}", lid), &q, &h, b"", &st);
                assert_eq!(r1.status, 200);
                let r2 = route_request("DELETE", &format!("/api/v1/calendars/{}", cid), &q, &h, b"", &st);
                assert_eq!(r2.status, 200);
            }));
        }

        // Threads 5 & 6: Concurrently patch DIFFERENT fields on the SAME task + BOTH complete the SAME recurring task
        for idx in 0..2 {
            let st = Arc::clone(&state);
            let bar = Arc::clone(&barrier);
            let h = headers.clone();
            let stid = shared_task_id.clone();
            let rtid = rec_task_id.clone();
            handles.push(thread::spawn(move || {
                let q = HashMap::new();
                bar.wait();
                let patch = if idx == 0 {
                    json!({"priority": 5, "is_pinned": true})
                } else {
                    json!({"content": "B端补充的详细备注"})
                };
                let r = route_request(
                    "PATCH",
                    &format!("/api/v1/tasks/{}", stid),
                    &q,
                    &h,
                    patch.to_string().as_bytes(),
                    &st,
                );
                assert_eq!(r.status, 200);

                // Both threads race to complete the exact same recurring task
                let rr = route_request(
                    "PATCH",
                    &format!("/api/v1/tasks/{}", rtid),
                    &q,
                    &h,
                    json!({"status": "done"}).to_string().as_bytes(),
                    &st,
                );
                assert_eq!(rr.status, 200);
            }));
        }

        // Threads 7, 8, 9: 3 concurrent reader clients continuously polling /api/v1/bootstrap
        for _ in 0..3 {
            let st = Arc::clone(&state);
            let bar = Arc::clone(&barrier);
            let h = headers.clone();
            handles.push(thread::spawn(move || {
                let q = HashMap::new();
                bar.wait();
                let mut prev_seq = 0u64;
                for _ in 0..25 {
                    let resp = route_request("GET", "/api/v1/bootstrap", &q, &h, b"", &st);
                    assert_eq!(resp.status, 200);
                    let snap: Value = serde_json::from_slice(&resp.body).unwrap();
                    let seq = snap["syncSeq"].as_u64().unwrap();
                    assert!(seq >= prev_seq, "bootstrap syncSeq must never regress");
                    prev_seq = seq;
                }
            }));
        }

        for h in handles {
            h.join().expect("worker thread panicked");
        }

        // Verify final database consistency via /api/v1/bootstrap
        let final_resp = route_request("GET", "/api/v1/bootstrap", &empty_q, &headers, b"", &state);
        assert_eq!(final_resp.status, 200);
        let snap: Value = serde_json::from_slice(&final_resp.body).unwrap();
        let tasks = snap["tasks"].as_array().unwrap();

        // All 4 * 20 = 80 client tasks must exist with priority 3 (zero lost writes!)
        let client_tasks: Vec<&Value> = tasks
            .iter()
            .filter(|t| t["title"].as_str().unwrap_or("").starts_with("Client-"))
            .collect();
        assert_eq!(client_tasks.len(), 80);
        assert!(client_tasks.iter().all(|t| t["priority"].as_i64() == Some(3)));

        // Both field edits on shared_task_id must be preserved
        let merged_task = tasks.iter().find(|t| t["id"].as_str() == Some(&shared_task_id)).unwrap();
        assert_eq!(merged_task["priority"], 5);
        assert_eq!(merged_task["is_pinned"], true);
        assert_eq!(merged_task["content"], "B端补充的详细备注");

        // Recurring task must have spawned EXACTLY ONE next todo instance (1 done + 1 todo = 2 total)
        let rec_instances: Vec<&Value> = tasks
            .iter()
            .filter(|t| t["title"].as_str() == Some("每日打卡重复任务"))
            .collect();
        assert_eq!(rec_instances.len(), 2, "must spawn exact-once next recurring task");

        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[test]
    fn test_caldav_if_match_and_optimistic_locking() {
        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_caldav_lock_key".into();
        let db = Db::open_memory().unwrap();
        let key = db.ensure_master_key(&cfg);
        db.seed_initial_data();
        let state = Arc::new(AppState { db, ws: WsHub::new() });
        let q = HashMap::new();

        let ics_v1 = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:evt_lock_1\r\nSUMMARY:版本1会议\r\nDTSTART;VALUE=DATE:20261205\r\nDTEND;VALUE=DATE:20261206\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
        let mut h_create = make_auth_headers(&key);
        h_create.insert("if-none-match".into(), "*".into());

        // 1. Create with If-None-Match: * succeeds (201)
        let r1 = route_request(
            "PUT",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &h_create,
            ics_v1.as_bytes(),
            &state,
        );
        assert_eq!(r1.status, 201);
        let etag_v1 = r1
            .headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("etag"))
            .unwrap()
            .1
            .clone();

        // 2. Duplicate create with If-None-Match: * fails with 412 Precondition Failed
        let r_dup = route_request(
            "PUT",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &h_create,
            ics_v1.as_bytes(),
            &state,
        );
        assert_eq!(r_dup.status, 412);

        // 3. Update with matching If-Match succeeds (204)
        let ics_v2 = ics_v1.replace("版本1会议", "版本2会议");
        let mut h_upd_ok = make_auth_headers(&key);
        h_upd_ok.insert("if-match".into(), etag_v1.clone());
        let r2 = route_request(
            "PUT",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &h_upd_ok,
            ics_v2.as_bytes(),
            &state,
        );
        assert_eq!(r2.status, 204);

        // 4. Stale client attempting PUT or DELETE with old etag_v1 is rejected with 412!
        let ics_stale = ics_v1.replace("版本1会议", "过期端错误覆盖");
        let r_stale = route_request(
            "PUT",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &h_upd_ok,
            ics_stale.as_bytes(),
            &state,
        );
        assert_eq!(r_stale.status, 412);

        let r_del_stale = route_request(
            "DELETE",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &h_upd_ok,
            b"",
            &state,
        );
        assert_eq!(r_del_stale.status, 412);

        // Verify event still holds "版本2会议"
        let r_get = route_request(
            "GET",
            "/caldav/calendars/user/cal_default/evt_lock_1.ics",
            &q,
            &make_auth_headers(&key),
            b"",
            &state,
        );
        assert_eq!(r_get.status, 200);
        assert!(String::from_utf8_lossy(&r_get.body).contains("版本2会议"));
    }

    #[test]
    fn test_third_party_subscription_monthly_and_new_year_lifecycle() {
        use crate::subscriptions::{
            run_lifecycle_maintenance_with_fetcher, subscribe_third_party_calendar_with_fetcher,
        };
        use chrono::NaiveDate;
        use std::sync::atomic::{AtomicBool, Ordering};

        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_sub_lifecycle_key".into();
        let db = Db::open_memory().unwrap();
        let key = db.ensure_master_key(&cfg);
        db.seed_initial_data();
        let state = Arc::new(AppState { db, ws: WsHub::new() });

        let has_extra_dec_notice = Arc::new(AtomicBool::new(false));
        let flag_ref = Arc::clone(&has_extra_dec_notice);

        let mock_fetcher = move |_url: &str| -> Result<String, String> {
            let mut ics = String::from(
                "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n\
                 BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20250101\r\nSUMMARY:元日\r\nRRULE:FREQ=YEARLY;COUNT=5\r\nEND:VEVENT\r\n\
                 BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20250113\r\nSUMMARY:成人の日\r\nRRULE:FREQ=YEARLY;COUNT=5;BYDAY=2MO;BYMONTH=1\r\nEND:VEVENT\r\n\
                 BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20260217\r\nSUMMARY:春节\r\nEND:VEVENT\r\n\
                 BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20270206\r\nSUMMARY:春节\r\nEND:VEVENT\r\n",
            );
            if flag_ref.load(Ordering::SeqCst) {
                ics.push_str("BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20261225\r\nSUMMARY:新增年末调休通知\r\nEND:VEVENT\r\n");
            }
            ics.push_str("END:VCALENDAR\r\n");
            Ok(ics)
        };

        // 1. Add subscription on 2026-11-10 -> Must import ONLY 2026 events (including Happy Monday 2026-01-12)
        let d_add = NaiveDate::from_ymd_opt(2026, 11, 10).unwrap();
        let (sub, _) = subscribe_third_party_calendar_with_fetcher(
            &state.db,
            &state.ws,
            ADMIN_USER_ID,
            None,
            Some("https://example.com/holidays.ics"),
            Some("中日测试节假日"),
            Some("#EF4444"),
            None,
            d_add,
            &mock_fetcher,
        )
        .unwrap();
        assert_eq!(sub["calendar_type"], "holiday");
        assert_eq!(sub["synced_years"], "2026");
        assert_eq!(sub["event_count"], 3); // 2026-01-01 元日, 2026-01-12 成人の日, 2026-02-17 春节

        // 2. Upstream publishes a new notice; run scheduler on month-end 2026-11-30 -> refreshes 2026!
        has_extra_dec_notice.store(true, Ordering::SeqCst);
        let d_nov_end = NaiveDate::from_ymd_opt(2026, 11, 30).unwrap();
        let touched_nov = run_lifecycle_maintenance_with_fetcher(&state.db, &state.ws, d_nov_end, &mock_fetcher).unwrap();
        assert!(touched_nov >= 1);

        let q = HashMap::new();
        let boot_nov = serde_json::from_slice::<Value>(
            &route_request("GET", "/api/v1/bootstrap", &q, &make_auth_headers(&key), b"", &state).body,
        )
        .unwrap();
        let evs_nov = boot_nov["calendarEvents"].as_array().unwrap();
        assert_eq!(evs_nov.len(), 4);
        assert!(evs_nov.iter().any(|e| e["title"] == "新增年末调休通知" && e["start_at"] == "2026-12-25"));
        assert!(evs_nov.iter().any(|e| e["title"] == "成人の日" && e["start_at"] == "2026-01-12"));

        // 3. Dec 31 (2026-12-31) -> Must pre-fetch & import NEXT YEAR (2027) while keeping 2026!
        let d_dec_31 = NaiveDate::from_ymd_opt(2026, 12, 31).unwrap();
        run_lifecycle_maintenance_with_fetcher(&state.db, &state.ws, d_dec_31, &mock_fetcher).unwrap();

        let boot_dec31 = serde_json::from_slice::<Value>(
            &route_request("GET", "/api/v1/bootstrap", &q, &make_auth_headers(&key), b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_dec31["calendarSubscriptions"][0]["synced_years"], "2026,2027");
        let evs_dec31 = boot_dec31["calendarEvents"].as_array().unwrap();
        assert_eq!(evs_dec31.len(), 7); // 4 in 2026 + 3 in 2027 (2027-01-01, 2027-01-11 成人の日, 2027-02-06 春节)
        assert!(evs_dec31.iter().any(|e| e["title"] == "成人の日" && e["start_at"] == "2027-01-11"));

        // 4. Jan 1 of Next Year (2027-01-01) -> Must DELETE all 2026 (last year) events and keep 2027!
        let d_jan_1 = NaiveDate::from_ymd_opt(2027, 1, 1).unwrap();
        run_lifecycle_maintenance_with_fetcher(&state.db, &state.ws, d_jan_1, &mock_fetcher).unwrap();

        let boot_jan1 = serde_json::from_slice::<Value>(
            &route_request("GET", "/api/v1/bootstrap", &q, &make_auth_headers(&key), b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_jan1["calendarSubscriptions"][0]["synced_years"], "2027");
        let evs_jan1 = boot_jan1["calendarEvents"].as_array().unwrap();
        assert_eq!(evs_jan1.len(), 3);
        assert!(evs_jan1.iter().all(|e| e["start_at"].as_str().unwrap().starts_with("2027-")));
    }

    #[test]
    fn test_full_workspace_export_and_cross_server_import() {
        use chrono::NaiveDate;
        use crate::subscriptions::subscribe_third_party_calendar_with_fetcher;

        let setup_server = |api_key: &str| -> Arc<AppState> {
            let mut cfg = Config::load();
            cfg.env_api_key = api_key.into();
            let db = Db::open_memory().unwrap();
            db.ensure_master_key(&cfg);
            db.seed_initial_data();
            Arc::new(AppState {
                db,
                ws: WsHub::new(),
            })
        };

        // 1. Populate Server A across all major modules
        let srv_a = setup_server("lp_live_server_a_key");
        let hdr_a = make_auth_headers("lp_live_server_a_key");
        let q = HashMap::new();

        // Preferences on Server A
        route_request(
            "PUT",
            "/api/v1/settings",
            &q,
            &hdr_a,
            r#"{"scheduleLeadMinutes":25,"scheduleNotifyMode":"both","accent":"blue"}"#.as_bytes(),
            &srv_a,
        );
        // Folder, List, Section, Tag (with colliding name on Server B), Parent Task + Subtask, Countdown, Sticky Note, Calendar + Event
        let lst_res: Value = serde_json::from_slice(
            &route_request(
                "POST",
                "/api/v1/lists",
                &q,
                &hdr_a,
                r##"{"name":"服务端A清单","color":"#3B82F6"}"##.as_bytes(),
                &srv_a,
            )
            .body,
        )
        .unwrap();
        let list_id_a = lst_res["id"].as_str().unwrap().to_string();

        route_request(
            "POST",
            "/api/v1/tags",
            &q,
            &hdr_a,
            r##"{"name":"工作","color":"#EF4444"}"##.as_bytes(),
            &srv_a,
        );

        let t_parent: Value = serde_json::from_slice(
            &route_request(
                "POST",
                "/api/v1/tasks",
                &q,
                &hdr_a,
                serde_json::to_vec(&json!({"title":"ServerA父任务","list_id":list_id_a,"tags":["工作"],"priority":5}))
                    .unwrap()
                    .as_slice(),
                &srv_a,
            )
            .body,
        )
        .unwrap();
        let parent_id_a = t_parent["id"].as_str().unwrap().to_string();

        route_request(
            "POST",
            "/api/v1/tasks",
            &q,
            &hdr_a,
            serde_json::to_vec(&json!({"title":"ServerA子任务","parent_id":parent_id_a,"list_id":list_id_a}))
                .unwrap()
                .as_slice(),
            &srv_a,
        );

        route_request(
            "POST",
            "/api/v1/countdowns",
            &q,
            &hdr_a,
            r#"{"title":"发布日","target_date":"2026-12-31"}"#.as_bytes(),
            &srv_a,
        );
        route_request(
            "POST",
            "/api/v1/sticky-notes",
            &q,
            &hdr_a,
            r#"{"title":"A便签","content":"迁移测试内容"}"#.as_bytes(),
            &srv_a,
        );
        route_request(
            "POST",
            "/api/v1/calendar-events",
            &q,
            &hdr_a,
            r#"{"title":"架构评审","calendar_id":"cal_default","start_at":"2026-12-03T10:00:00","end_at":"2026-12-03T11:00:00","is_all_day":false,"reminders":[25,0]}"#.as_bytes(),
            &srv_a,
        );

        let mock_ics = |_u: &str| -> Result<String, String> {
            Ok("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20261001\r\nSUMMARY:国庆节\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n".to_string())
        };
        subscribe_third_party_calendar_with_fetcher(
            &srv_a.db,
            &srv_a.ws,
            ADMIN_USER_ID,
            None,
            Some("https://example.com/cn_holidays.ics"),
            Some("中国测试节假日"),
            Some("#EF4444"),
            None,
            NaiveDate::from_ymd_opt(2026, 12, 3).unwrap(),
            &mock_ics,
        )
        .unwrap();

        // Export from Server A
        let export_resp = route_request("GET", "/api/v1/backup/export", &q, &hdr_a, b"", &srv_a);
        assert_eq!(export_resp.status, 200);
        let backup_json: Value = serde_json::from_slice(&export_resp.body).unwrap();
        assert_eq!(backup_json["format"], "laplace-list-backup");
        assert!(backup_json["tasks"].as_array().unwrap().len() >= 2);
        assert!(backup_json["calendarEvents"].as_array().unwrap().len() >= 2);
        assert_eq!(backup_json["calendarSubscriptions"].as_array().unwrap().len(), 1);

        // 2. Server B already has its own API key, local task, colliding tag name "工作", and same holiday URL subscription under another ID!
        let srv_b = setup_server("lp_live_server_b_key");
        let hdr_b = make_auth_headers("lp_live_server_b_key");
        route_request(
            "POST",
            "/api/v1/tags",
            &q,
            &hdr_b,
            r##"{"name":"工作","color":"#3B82F6"}"##.as_bytes(),
            &srv_b,
        );
        route_request(
            "POST",
            "/api/v1/tasks",
            &q,
            &hdr_b,
            r#"{"title":"ServerB本地保留任务"}"#.as_bytes(),
            &srv_b,
        );
        subscribe_third_party_calendar_with_fetcher(
            &srv_b.db,
            &srv_b.ws,
            ADMIN_USER_ID,
            None,
            Some("https://example.com/cn_holidays.ics"),
            Some("中国测试节假日"),
            Some("#EF4444"),
            None,
            NaiveDate::from_ymd_opt(2026, 12, 3).unwrap(),
            &mock_ics,
        )
        .unwrap();

        // Invalid backup must be rejected cleanly
        let bad_resp = route_request("POST", "/api/v1/backup/import", &q, &hdr_b, br#"{"hello":"world"}"#, &srv_b);
        assert_eq!(bad_resp.status, 400);

        // 3. Import Server A -> Server B in MERGE mode
        let mut q_merge = HashMap::new();
        q_merge.insert("mode".to_string(), "merge".to_string());
        let merge_resp = route_request("POST", "/api/v1/backup/import", &q_merge, &hdr_b, &export_resp.body, &srv_b);
        assert_eq!(merge_resp.status, 200);

        // Server B API key must remain intact; both Server A and Server B tasks must exist; subscriptions deduplicated!
        let verify_b = route_request("GET", "/api/v1/auth/verify", &q, &hdr_b, b"", &srv_b);
        assert_eq!(verify_b.status, 200);
        let boot_b_merge: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr_b, b"", &srv_b).body,
        )
        .unwrap();
        let tasks_merge = boot_b_merge["tasks"].as_array().unwrap();
        assert!(tasks_merge.iter().any(|t| t["title"] == "ServerA父任务"));
        assert!(tasks_merge.iter().any(|t| t["title"] == "ServerA子任务"));
        assert!(tasks_merge.iter().any(|t| t["title"] == "ServerB本地保留任务"));
        assert_eq!(boot_b_merge["preferences"]["scheduleLeadMinutes"], 25);
        assert_eq!(boot_b_merge["tags"].as_array().unwrap().len(), 1); // Deduplicated on name!
        assert_eq!(boot_b_merge["calendarSubscriptions"].as_array().unwrap().len(), 1); // Deduplicated on url!

        // 4. Import Server A -> Server B in REPLACE mode via MCP tool
        let rpc_res = handle_mcp_rpc(
            &srv_b.db,
            &srv_b.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0",
                "id": 9,
                "method": "tools/call",
                "params": {
                    "name": "manage_backup",
                    "arguments": {
                        "action": "import_snapshot",
                        "mode": "replace",
                        "backup": backup_json
                    }
                }
            }),
        );
        assert_eq!(rpc_res["result"]["isError"], false);

        // Server B API key STILL works! Server B-only task is replaced away cleanly!
        assert_eq!(route_request("GET", "/api/v1/auth/verify", &q, &hdr_b, b"", &srv_b).status, 200);
        let boot_b_replace: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr_b, b"", &srv_b).body,
        )
        .unwrap();
        let tasks_rep = boot_b_replace["tasks"].as_array().unwrap();
        assert_eq!(tasks_rep.len(), 2);
        assert!(!tasks_rep.iter().any(|t| t["title"] == "ServerB本地保留任务"));
        assert_eq!(boot_b_replace["countdowns"].as_array().unwrap().len(), 1);
        assert_eq!(boot_b_replace["stickyNotes"].as_array().unwrap().len(), 1);
        assert_eq!(boot_b_replace["calendarSubscriptions"].as_array().unwrap().len(), 1);
        assert!(boot_b_replace["calendarEvents"]
            .as_array()
            .unwrap()
            .iter()
            .any(|e| e["title"] == "架构评审"));
    }

    #[test]
    fn test_task_quadrant_persistence_mcp_and_backup() {
        let setup_server = |api_key: &str| -> Arc<AppState> {
            let mut cfg = Config::load();
            cfg.env_api_key = api_key.into();
            let db = Db::open_memory().unwrap();
            db.ensure_master_key(&cfg);
            db.seed_initial_data();
            Arc::new(AppState {
                db,
                ws: WsHub::new(),
            })
        };
        let srv = setup_server("lp_live_quadrant_a");
        let hdr = make_auth_headers("lp_live_quadrant_a");
        let q = HashMap::new();

        // 1. Create list & task via MCP with explicit quadrant q1 (without priority -> auto-sync priority=5)
        let list_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 1, "method": "tools/call",
                "params": {"name": "manage_lists_and_sections", "arguments": {"action": "create_list", "name": "工作"}}
            }),
        );
        let list_txt = list_rpc["result"]["content"][0]["text"].as_str().unwrap();
        let list_val: Value = serde_json::from_str(list_txt).unwrap();
        let lid = list_val["list_id"].as_str().unwrap().to_string();

        let create_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 2, "method": "tools/call",
                "params": {
                    "name": "create_tasks",
                    "arguments": {
                        "tasks": [{"title": "紧急线上修复", "list_id": lid, "quadrant": "q1"}]
                    }
                }
            }),
        );
        assert_eq!(create_rpc["result"]["isError"], false);
        let c_val: Value = serde_json::from_str(create_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        let tid = c_val["created"][0]["id"].as_str().unwrap().to_string();
        assert_eq!(c_val["created"][0]["quadrant"], "q1");
        assert_eq!(c_val["created"][0]["priority"], 5);

        // 2. Query by quadrant via MCP
        let q_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 3, "method": "tools/call",
                "params": {"name": "query_tasks", "arguments": {"quadrant": "q1"}}
            }),
        );
        let q_val: Value = serde_json::from_str(q_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(q_val["count"], 1);
        assert_eq!(q_val["items"][0]["quadrant"], "q1");

        // 3. Patch via HTTP API to quadrant q2 -> priority syncs to 3
        let patch_body = json!({"quadrant": "q2"}).to_string();
        let patch_res = route_request("PATCH", &format!("/api/v1/tasks/{}", tid), &q, &hdr, patch_body.as_bytes(), &srv);
        assert_eq!(patch_res.status, 200);
        let patch_json: Value = serde_json::from_slice(&patch_res.body).unwrap();
        assert_eq!(patch_json["task"]["quadrant"], "q2");
        assert_eq!(patch_json["task"]["priority"], 3);

        // 4. Backup export & import preserves quadrant
        let exp_res = route_request("GET", "/api/v1/backup/export", &q, &hdr, b"", &srv);
        assert_eq!(exp_res.status, 200);
        let exp_json: Value = serde_json::from_slice(&exp_res.body).unwrap();
        assert_eq!(exp_json["tasks"][0]["quadrant"], "q2");

        let srv_b = setup_server("lp_live_quadrant_b");
        let hdr_b = make_auth_headers("lp_live_quadrant_b");
        let imp_res = route_request("POST", "/api/v1/backup/import", &q, &hdr_b, &exp_res.body, &srv_b);
        assert_eq!(imp_res.status, 200);
        let boot_b: Value = serde_json::from_slice(&route_request("GET", "/api/v1/bootstrap", &q, &hdr_b, b"", &srv_b).body).unwrap();
        assert_eq!(boot_b["tasks"][0]["quadrant"], "q2");
        assert_eq!(boot_b["tasks"][0]["priority"], 3);
    }

    #[test]
    fn test_multi_user_key_isolation_calendar_mcp_caldav_backup() {
        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_fixed_admin_key".into();
        let db = Db::open_memory().unwrap();
        let admin_key = db.ensure_master_key(&cfg);
        assert_eq!(admin_key, "lp_live_fixed_admin_key");
        db.seed_initial_data();
        let state = Arc::new(AppState {
            db,
            ws: WsHub::new(),
        });
        let q = HashMap::new();
        let admin_hdr = make_auth_headers(&admin_key);

        // 1. Legacy device-key endpoint must be completely gone (404)
        assert_eq!(
            route_request("GET", "/api/v1/auth/keys", &q, &admin_hdr, b"", &state).status,
            404
        );
        assert_eq!(
            route_request("POST", "/api/v1/auth/keys", &q, &admin_hdr, br#"{"name":"dev"}"#, &state).status,
            404
        );

        // 2. Verify Admin identity
        let v_admin: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/auth/verify", &q, &admin_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(v_admin["user"]["role"], "admin");
        assert_eq!(v_admin["user"]["isAdmin"], true);
        assert_eq!(v_admin["key"]["is_master"], 1);

        // 3. Admin creates regular User B (1 key == 1 user password)
        let create_u_resp = route_request(
            "POST",
            "/api/v1/admin/users",
            &q,
            &admin_hdr,
            r#"{"name":"普通用户B"}"#.as_bytes(),
            &state,
        );
        assert_eq!(create_u_resp.status, 201);
        let user_b: Value = serde_json::from_slice(&create_u_resp.body).unwrap();
        let user_b_key = user_b["apiKey"].as_str().unwrap().to_string();
        let user_b_uid = user_b["user_id"].as_str().unwrap().to_string();
        let user_b_hdr = make_auth_headers(&user_b_key);

        // Verify User B identity & non-admin restrictions
        let v_b: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/auth/verify", &q, &user_b_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(v_b["user"]["role"], "user");
        assert_eq!(v_b["user"]["isAdmin"], false);
        assert_eq!(v_b["key"]["is_master"], 0);
        assert_eq!(
            route_request("GET", "/api/v1/admin/users", &q, &user_b_hdr, b"", &state).status,
            403
        );
        assert_eq!(
            route_request("POST", "/api/v1/admin/users", &q, &user_b_hdr, br#"{"name":"hack"}"#, &state).status,
            403
        );
        // Even Admin cannot delete the fixed unique admin account
        assert_eq!(
            route_request("DELETE", "/api/v1/admin/users/usr_admin", &q, &admin_hdr, b"", &state).status,
            403
        );

        // 4. Both Admin and User B create tasks, identical tag "#工作", calendars, and calendar events
        let t_admin_resp = route_request(
            "POST",
            "/api/v1/tasks",
            &q,
            &admin_hdr,
            r#"{"title":"管理员私密任务","tags":["工作"],"quadrant":"q1"}"#.as_bytes(),
            &state,
        );
        assert_eq!(t_admin_resp.status, 201);
        let t_admin_id = serde_json::from_slice::<Value>(&t_admin_resp.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();

        let t_b_resp = route_request(
            "POST",
            "/api/v1/tasks",
            &q,
            &user_b_hdr,
            r#"{"title":"用户B个人任务","tags":["工作"],"quadrant":"q2"}"#.as_bytes(),
            &state,
        );
        assert_eq!(t_b_resp.status, 201);

        let ev_admin_resp = route_request(
            "POST",
            "/api/v1/calendar-events",
            &q,
            &admin_hdr,
            r#"{"title":"管理员日程","start_at":"2026-12-10T09:00:00","end_at":"2026-12-10T10:00:00","is_all_day":false}"#.as_bytes(),
            &state,
        );
        assert_eq!(ev_admin_resp.status, 201);

        // User B creates an event via MCP (confirming every key has full MCP access to its own account!)
        let mcp_b_cal = route_request(
            "POST",
            "/mcp",
            &q,
            &user_b_hdr,
            serde_json::to_vec(&json!({
                "jsonrpc": "2.0",
                "id": 1,
                "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "create_event",
                        "title": "用户B的MCP日程",
                        "start_at": "2026-12-10T14:00:00",
                        "end_at": "2026-12-10T15:00:00"
                    }
                }
            }))
            .unwrap()
            .as_slice(),
            &state,
        );
        assert_eq!(mcp_b_cal.status, 200);
        let mcp_b_json: Value = serde_json::from_slice(&mcp_b_cal.body).unwrap();
        assert_eq!(mcp_b_json["result"]["isError"], false);

        // 5. Verify strict isolation across Bootstrap, MCP, CalDAV, and .ics feeds
        let boot_admin: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &admin_hdr, b"", &state).body,
        )
        .unwrap();
        let boot_b: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &user_b_hdr, b"", &state).body,
        )
        .unwrap();

        assert_eq!(boot_admin["tasks"].as_array().unwrap().len(), 1);
        assert_eq!(boot_admin["tasks"][0]["title"], "管理员私密任务");
        assert_eq!(boot_admin["calendarEvents"].as_array().unwrap().len(), 1);
        assert_eq!(boot_admin["calendarEvents"][0]["title"], "管理员日程");

        assert_eq!(boot_b["tasks"].as_array().unwrap().len(), 1);
        assert_eq!(boot_b["tasks"][0]["title"], "用户B个人任务");
        assert_eq!(boot_b["calendarEvents"].as_array().unwrap().len(), 1);
        assert_eq!(boot_b["calendarEvents"][0]["title"], "用户B的MCP日程");

        // User B querying MCP tasks sees ONLY User B's task
        let mcp_b_q: Value = serde_json::from_slice(
            &route_request(
                "POST",
                "/mcp",
                &q,
                &user_b_hdr,
                serde_json::to_vec(&json!({
                    "jsonrpc": "2.0", "id": 2, "method": "tools/call",
                    "params": {"name": "query_tasks", "arguments": {}}
                }))
                .unwrap()
                .as_slice(),
                &state,
            )
            .body,
        )
        .unwrap();
        let mcp_b_q_txt = mcp_b_q["result"]["content"][0]["text"].as_str().unwrap();
        assert!(mcp_b_q_txt.contains("用户B个人任务"));
        assert!(!mcp_b_q_txt.contains("管理员私密任务"));

        // .ics feed & CalDAV isolation
        let ics_admin = String::from_utf8_lossy(
            &route_request("GET", "/api/v1/calendar/feed.ics", &q, &admin_hdr, b"", &state).body,
        )
        .to_string();
        assert!(ics_admin.contains("管理员日程"));
        assert!(!ics_admin.contains("用户B的MCP日程"));

        let ics_b = String::from_utf8_lossy(
            &route_request("GET", "/api/v1/calendar/feed.ics", &q, &user_b_hdr, b"", &state).body,
        )
        .to_string();
        assert!(ics_b.contains("用户B的MCP日程"));
        assert!(!ics_b.contains("管理员日程"));

        // Cross-user mutation protection: User B cannot PATCH or DELETE Admin's task!
        assert_eq!(
            route_request(
                "PATCH",
                &format!("/api/v1/tasks/{}", t_admin_id),
                &q,
                &user_b_hdr,
                r#"{"title":"被越权修改"}"#.as_bytes(),
                &state,
            )
            .status,
            404
        );
        let _ = route_request("DELETE", &format!("/api/v1/tasks/{}", t_admin_id), &q, &user_b_hdr, b"", &state);
        let boot_admin_after: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &admin_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_admin_after["tasks"][0]["title"], "管理员私密任务");

        // 6. Backup replace import by User B using Admin's exported JSON must remap colliding IDs & NEVER touch Admin!
        let exp_admin = route_request("GET", "/api/v1/backup/export", &q, &admin_hdr, b"", &state);
        assert_eq!(exp_admin.status, 200);
        let mut q_rep = HashMap::new();
        q_rep.insert("mode".into(), "replace".into());
        let imp_b = route_request("POST", "/api/v1/backup/import", &q_rep, &user_b_hdr, &exp_admin.body, &state);
        assert_eq!(imp_b.status, 200);

        let boot_admin_post_imp: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &admin_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_admin_post_imp["tasks"].as_array().unwrap().len(), 1);
        assert_eq!(boot_admin_post_imp["tasks"][0]["id"], t_admin_id);
        assert_eq!(boot_admin_post_imp["calendarEvents"].as_array().unwrap().len(), 1);

        let boot_b_post_imp: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &user_b_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_b_post_imp["tasks"].as_array().unwrap().len(), 1);
        assert_ne!(boot_b_post_imp["tasks"][0]["id"], t_admin_id); // Cleanly remapped ID!

        // 7. Admin deletes User B -> User B key revoked (401) & Admin's workspace 100% intact
        let del_u = route_request(
            "DELETE",
            &format!("/api/v1/admin/users/{}", user_b_uid),
            &q,
            &admin_hdr,
            b"",
            &state,
        );
        assert_eq!(del_u.status, 200);
        assert_eq!(
            route_request("GET", "/api/v1/auth/verify", &q, &user_b_hdr, b"", &state).status,
            401
        );
        let boot_admin_final: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &admin_hdr, b"", &state).body,
        )
        .unwrap();
        assert_eq!(boot_admin_final["tasks"].as_array().unwrap().len(), 1);
        assert_eq!(boot_admin_final["calendarEvents"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn test_calendar_type_migration_http_backup_subscriptions_and_mcp() {
        use crate::db::{normalize_calendar_type, parse_calendar_type};
        use crate::engines::handle_mcp_rpc;
        use crate::subscriptions::subscribe_third_party_calendar_with_fetcher;
        use chrono::NaiveDate;
        use rusqlite::Connection;

        // 0. Helper normalization & Chinese aliases
        assert_eq!(normalize_calendar_type(None, false), "normal");
        assert_eq!(normalize_calendar_type(None, true), "holiday");
        assert_eq!(normalize_calendar_type(Some("普通"), false), "normal");
        assert_eq!(normalize_calendar_type(Some("普通日历"), true), "normal");
        assert_eq!(normalize_calendar_type(Some("节假日"), false), "holiday");
        assert_eq!(normalize_calendar_type(Some("节日"), false), "holiday");
        assert_eq!(normalize_calendar_type(Some("特殊"), false), "special");
        assert_eq!(normalize_calendar_type(Some("特殊日期"), false), "special");
        assert_eq!(normalize_calendar_type(Some("生日"), false), "special");
        assert_eq!(normalize_calendar_type(Some("纪念日"), false), "special");
        assert_eq!(normalize_calendar_type(Some("SPECIAL"), false), "special");
        assert_eq!(parse_calendar_type(Some("unknown")), None);

        // 1. Legacy DB migration (table created WITHOUT calendar_type) + backfill is_subscribed=1 -> holiday
        let tmp_path = std::env::temp_dir().join(format!("laplace_caltype_mig_{}.db", db::gen_id("t")));
        {
            let legacy = Connection::open(&tmp_path).unwrap();
            legacy
                .execute_batch(
                    "
                    CREATE TABLE calendars (
                      id TEXT PRIMARY KEY,
                      user_id TEXT NOT NULL DEFAULT 'usr_admin',
                      name TEXT NOT NULL,
                      color TEXT NOT NULL DEFAULT '#3B82F6',
                      is_default INTEGER NOT NULL DEFAULT 0,
                      is_visible INTEGER NOT NULL DEFAULT 1,
                      is_subscribed INTEGER NOT NULL DEFAULT 0,
                      subscription_id TEXT,
                      sort_order INTEGER NOT NULL DEFAULT 0,
                      created_at TEXT NOT NULL,
                      updated_at TEXT NOT NULL
                    );
                    INSERT INTO calendars (id, user_id, name, color, is_default, is_visible, is_subscribed, sort_order, created_at, updated_at)
                      VALUES ('cal_default', 'usr_admin', '默认日历', '#3B82F6', 1, 1, 0, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z');
                    INSERT INTO calendars (id, user_id, name, color, is_default, is_visible, is_subscribed, sort_order, created_at, updated_at)
                      VALUES ('cal_legacy_sub', 'usr_admin', '旧版节假日订阅', '#EF4444', 0, 1, 1, 50, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z');
                    ",
                )
                .unwrap();
        }
        let mig_db = Db::open(&tmp_path).unwrap();
        let mut mig_cfg = Config::load();
        mig_cfg.env_api_key = "lp_live_caltype_mig_key".into();
        mig_db.ensure_master_key(&mig_cfg);
        mig_db.seed_initial_data();
        // Run seed_initial_data twice to confirm idempotency
        mig_db.seed_initial_data();
        let mig_state = Arc::new(AppState {
            db: mig_db,
            ws: WsHub::new(),
        });
        let q = HashMap::new();
        let mig_hdr = make_auth_headers("lp_live_caltype_mig_key");
        let mig_boot: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &mig_hdr, b"", &mig_state).body,
        )
        .unwrap();
        let mig_cals = mig_boot["calendars"].as_array().unwrap();
        let def_cal = mig_cals.iter().find(|c| c["id"] == "cal_default").unwrap();
        let sub_cal = mig_cals.iter().find(|c| c["id"] == "cal_legacy_sub").unwrap();
        assert_eq!(def_cal["calendar_type"], "normal");
        assert_eq!(sub_cal["calendar_type"], "holiday");
        drop(mig_state);
        let _ = std::fs::remove_file(&tmp_path);
        let _ = std::fs::remove_file(format!("{}-wal", tmp_path.display()));
        let _ = std::fs::remove_file(format!("{}-shm", tmp_path.display()));

        // 2. HTTP POST / PATCH / bootstrap calendar_type
        let setup_server = |api_key: &str| -> Arc<AppState> {
            let mut cfg = Config::load();
            cfg.env_api_key = api_key.into();
            let db = Db::open_memory().unwrap();
            db.ensure_master_key(&cfg);
            db.seed_initial_data();
            Arc::new(AppState { db, ws: WsHub::new() })
        };
        let srv = setup_server("lp_live_caltype_http");
        let hdr = make_auth_headers("lp_live_caltype_http");

        let post_sp = route_request(
            "POST",
            "/api/v1/calendars",
            &q,
            &hdr,
            r##"{"name":"生日与纪念日","color":"#EC4899","calendar_type":"special"}"##.as_bytes(),
            &srv,
        );
        assert_eq!(post_sp.status, 201);
        let sp_json: Value = serde_json::from_slice(&post_sp.body).unwrap();
        let sp_id = sp_json["id"].as_str().unwrap().to_string();
        assert_eq!(sp_json["calendar_type"], "special");

        let post_def = route_request(
            "POST",
            "/api/v1/calendars",
            &q,
            &hdr,
            r##"{"name":"工作排期","color":"#10B981"}"##.as_bytes(),
            &srv,
        );
        assert_eq!(post_def.status, 201);
        let def_json: Value = serde_json::from_slice(&post_def.body).unwrap();
        let work_id = def_json["id"].as_str().unwrap().to_string();
        assert_eq!(def_json["calendar_type"], "normal");

        // PATCH calendar_type from normal -> holiday, and verify renaming without calendar_type preserves it
        let patch_hol = route_request(
            "PATCH",
            &format!("/api/v1/calendars/{}", work_id),
            &q,
            &hdr,
            r#"{"calendar_type":"holiday"}"#.as_bytes(),
            &srv,
        );
        assert_eq!(patch_hol.status, 200);
        let patch_hol_json: Value = serde_json::from_slice(&patch_hol.body).unwrap();
        assert_eq!(patch_hol_json["calendar_type"], "holiday");

        let patch_rename = route_request(
            "PATCH",
            &format!("/api/v1/calendars/{}", work_id),
            &q,
            &hdr,
            r#"{"name":"自定义假期"}"#.as_bytes(),
            &srv,
        );
        assert_eq!(patch_rename.status, 200);
        let patch_rename_json: Value = serde_json::from_slice(&patch_rename.body).unwrap();
        assert_eq!(patch_rename_json["calendar_type"], "holiday");

        // Subscription defaults to holiday, and supports custom override
        let mock_ics = |_u: &str| -> Result<String, String> {
            Ok("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nDTSTART;VALUE=DATE:20260501\r\nSUMMARY:劳动节\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n".to_string())
        };
        let (sub_default, _) = subscribe_third_party_calendar_with_fetcher(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            None,
            Some("https://example.com/hol1.ics"),
            Some("订阅假日"),
            Some("#EF4444"),
            None,
            NaiveDate::from_ymd_opt(2026, 4, 1).unwrap(),
            &mock_ics,
        )
        .unwrap();
        assert_eq!(sub_default["calendar_type"], "holiday");

        let (sub_special, _) = subscribe_third_party_calendar_with_fetcher(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            None,
            Some("https://example.com/bday.ics"),
            Some("家庭生日订阅"),
            Some("#EC4899"),
            Some("special"),
            NaiveDate::from_ymd_opt(2026, 4, 1).unwrap(),
            &mock_ics,
        )
        .unwrap();
        assert_eq!(sub_special["calendar_type"], "special");

        let boot: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr, b"", &srv).body,
        )
        .unwrap();
        let cals = boot["calendars"].as_array().unwrap();
        assert_eq!(cals.iter().find(|c| c["id"] == "cal_default").unwrap()["calendar_type"], "normal");
        assert_eq!(cals.iter().find(|c| c["id"] == sp_id.as_str()).unwrap()["calendar_type"], "special");
        assert_eq!(cals.iter().find(|c| c["id"] == work_id.as_str()).unwrap()["calendar_type"], "holiday");
        assert_eq!(
            cals.iter()
                .find(|c| c["id"] == sub_default["calendar_id"])
                .unwrap()["calendar_type"],
            "holiday"
        );
        assert_eq!(
            cals.iter()
                .find(|c| c["id"] == sub_special["calendar_id"])
                .unwrap()["calendar_type"],
            "special"
        );

        // 3. Backup export & import preserves calendar_type + older backup fallback
        let exp_res = route_request("GET", "/api/v1/backup/export", &q, &hdr, b"", &srv);
        assert_eq!(exp_res.status, 200);
        let mut exp_json: Value = serde_json::from_slice(&exp_res.body).unwrap();
        let exp_cals = exp_json["calendars"].as_array().unwrap();
        assert_eq!(
            exp_cals.iter().find(|c| c["id"] == sp_id.as_str()).unwrap()["calendar_type"],
            "special"
        );
        assert_eq!(
            exp_cals.iter().find(|c| c["id"] == work_id.as_str()).unwrap()["calendar_type"],
            "holiday"
        );

        // Import into fresh server B
        let srv_b = setup_server("lp_live_caltype_backup_b");
        let hdr_b = make_auth_headers("lp_live_caltype_backup_b");
        let imp_res = route_request("POST", "/api/v1/backup/import", &q, &hdr_b, &exp_res.body, &srv_b);
        assert_eq!(imp_res.status, 200);
        let boot_b: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr_b, b"", &srv_b).body,
        )
        .unwrap();
        let cals_b = boot_b["calendars"].as_array().unwrap();
        assert_eq!(cals_b.iter().find(|c| c["id"] == sp_id.as_str()).unwrap()["calendar_type"], "special");
        assert_eq!(cals_b.iter().find(|c| c["id"] == work_id.as_str()).unwrap()["calendar_type"], "holiday");

        // Older backup without calendar_type field: is_subscribed=1 -> holiday, is_subscribed=0 -> normal
        if let Some(arr) = exp_json["calendars"].as_array_mut() {
            for c in arr.iter_mut() {
                if let Some(obj) = c.as_object_mut() {
                    obj.remove("calendar_type");
                }
            }
        }
        let srv_c = setup_server("lp_live_caltype_legacy_c");
        let hdr_c = make_auth_headers("lp_live_caltype_legacy_c");
        let imp_legacy = route_request(
            "POST",
            "/api/v1/backup/import",
            &q,
            &hdr_c,
            serde_json::to_vec(&exp_json).unwrap().as_slice(),
            &srv_c,
        );
        assert_eq!(imp_legacy.status, 200);
        let boot_c: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr_c, b"", &srv_c).body,
        )
        .unwrap();
        let cals_c = boot_c["calendars"].as_array().unwrap();
        assert_eq!(cals_c.iter().find(|c| c["id"] == sp_id.as_str()).unwrap()["calendar_type"], "normal");
        assert_eq!(
            cals_c.iter().find(|c| c["id"] == sub_default["calendar_id"]).unwrap()["calendar_type"],
            "holiday"
        );

        // 4. MCP tools: tools/list schema + get_workspace_overview + create_calendar + update_calendar + query_events
        let list_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({"jsonrpc": "2.0", "id": 10, "method": "tools/list"}),
        );
        let mc_tool = list_rpc["result"]["tools"]
            .as_array()
            .unwrap()
            .iter()
            .find(|t| t["name"] == "manage_calendar")
            .unwrap();
        let actions = mc_tool["inputSchema"]["properties"]["action"]["enum"].as_array().unwrap();
        assert!(actions.iter().any(|a| a == "update_calendar"));
        assert!(mc_tool["inputSchema"]["properties"].get("calendar_type").is_some());
        assert!(mc_tool["inputSchema"]["properties"].get("is_visible").is_some());

        let create_cal_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 11, "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "create_calendar",
                        "title": "纪念日专属",
                        "color": "#F43F5E",
                        "calendar_type": "special"
                    }
                }
            }),
        );
        let c_cal: Value = serde_json::from_str(create_cal_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        let mcp_cid = c_cal["calendar_id"].as_str().unwrap().to_string();
        assert_eq!(c_cal["calendar_type"], "special");

        // Create event in that special calendar & verify query_events includes calendar_type & calendar_name
        let _ = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 12, "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "create_event",
                        "calendar_id": mcp_cid,
                        "title": "结婚纪念日",
                        "start_at": "2026-08-08",
                        "is_all_day": true
                    }
                }
            }),
        );
        let q_ev_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 13, "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "query_events",
                        "calendar_id": mcp_cid
                    }
                }
            }),
        );
        let q_ev: Value = serde_json::from_str(q_ev_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(q_ev["events"][0]["calendar_type"], "special");
        assert_eq!(q_ev["events"][0]["calendar_name"], "纪念日专属");

        // Update calendar via MCP update_calendar
        let upd_cal_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 14, "method": "tools/call",
                "params": {
                    "name": "manage_calendar",
                    "arguments": {
                        "action": "update_calendar",
                        "calendar_id": mcp_cid,
                        "name": "节庆备忘",
                        "calendar_type": "holiday",
                        "is_visible": false
                    }
                }
            }),
        );
        let u_cal: Value = serde_json::from_str(upd_cal_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert_eq!(u_cal["ok"], true);
        assert_eq!(u_cal["name"], "节庆备忘");
        assert_eq!(u_cal["calendar_type"], "holiday");
        assert_eq!(u_cal["is_visible"], false);

        // Verify get_workspace_overview includes calendar_type on every calendar
        let ov_rpc = handle_mcp_rpc(
            &srv.db,
            &srv.ws,
            ADMIN_USER_ID,
            &json!({
                "jsonrpc": "2.0", "id": 15, "method": "tools/call",
                "params": {"name": "get_workspace_overview", "arguments": {}}
            }),
        );
        let ov: Value = serde_json::from_str(ov_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        let ov_cals = ov["calendars"].as_array().unwrap();
        let mcp_cal_ov = ov_cals.iter().find(|c| c["id"] == mcp_cid.as_str()).unwrap();
        assert_eq!(mcp_cal_ov["name"], "节庆备忘");
        assert_eq!(mcp_cal_ov["calendar_type"], "holiday");
        assert_eq!(mcp_cal_ov["is_visible"], false);
        assert_eq!(ov_cals.iter().find(|c| c["id"] == "cal_default").unwrap()["calendar_type"], "normal");
    }

    #[test]
    fn test_filters_removed_with_legacy_db_and_backup_compatibility() {
        use rusqlite::Connection;

        // 1. Existing SQLite DB that already has a legacy `filters` table (even pre-multi-user without user_id)
        let tmp_path = std::env::temp_dir().join(format!("laplace_legacy_filters_{}.db", db::gen_id("t")));
        {
            let legacy = Connection::open(&tmp_path).unwrap();
            legacy
                .execute_batch(
                    "
                    CREATE TABLE filters (
                      id TEXT PRIMARY KEY,
                      name TEXT NOT NULL,
                      icon TEXT DEFAULT 'line.3.horizontal.decrease',
                      color TEXT DEFAULT '#4772FA',
                      rules_json TEXT NOT NULL,
                      sort_order INTEGER NOT NULL DEFAULT 0,
                      created_at TEXT NOT NULL,
                      updated_at TEXT NOT NULL
                    );
                    INSERT INTO filters (id, name, rules_json, created_at, updated_at)
                      VALUES ('flt_legacy_1', '高优紧急', '{\"logic\":\"AND\",\"conditions\":[]}', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z');
                    ",
                )
                .unwrap();
        }

        let db = Db::open(&tmp_path).unwrap();
        let mut cfg = Config::load();
        cfg.env_api_key = "lp_live_no_filters_key".into();
        let key = db.ensure_master_key(&cfg);
        db.seed_initial_data();
        db.seed_initial_data(); // idempotency check
        let state = Arc::new(AppState {
            db,
            ws: WsHub::new(),
        });
        let q = HashMap::new();
        let hdr = make_auth_headers(&key);

        // 2. /api/v1/filters endpoints must be gone (404)
        assert_eq!(
            route_request("POST", "/api/v1/filters", &q, &hdr, br#"{"name":"x"}"#, &state).status,
            404
        );
        assert_eq!(
            route_request("PATCH", "/api/v1/filters/flt_legacy_1", &q, &hdr, br#"{"name":"y"}"#, &state).status,
            404
        );
        assert_eq!(
            route_request("DELETE", "/api/v1/filters/flt_legacy_1", &q, &hdr, b"", &state).status,
            404
        );

        // 3. Lists & Tags still work 100%, and /api/v1/bootstrap excludes `filters`
        assert_eq!(
            route_request("POST", "/api/v1/lists", &q, &hdr, r##"{"name":"工作清单","color":"#3B82F6"}"##.as_bytes(), &state).status,
            201
        );
        assert_eq!(
            route_request("POST", "/api/v1/tags", &q, &hdr, r##"{"name":"重要","color":"#EF4444"}"##.as_bytes(), &state).status,
            201
        );
        let boot: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr, b"", &state).body,
        )
        .unwrap();
        assert!(boot.as_object().unwrap().get("filters").is_none());
        assert_eq!(boot["lists"].as_array().unwrap().len(), 1);
        assert_eq!(boot["tags"].as_array().unwrap().len(), 1);

        // 4. MCP manifest, initialize, overview & manage_tags (zero filter references; tags intact)
        let init_rpc = handle_mcp_rpc(&state.db, &state.ws, ADMIN_USER_ID, &json!({"jsonrpc": "2.0", "id": 1, "method": "initialize"}));
        assert!(!init_rpc["result"]["instructions"].as_str().unwrap().contains("过滤器"));

        let tools_rpc = handle_mcp_rpc(&state.db, &state.ws, ADMIN_USER_ID, &json!({"jsonrpc": "2.0", "id": 2, "method": "tools/list"}));
        let tools = tools_rpc["result"]["tools"].as_array().unwrap();
        assert!(!tools.iter().any(|t| t["name"] == "manage_tags_and_filters"));
        let tag_tool = tools.iter().find(|t| t["name"] == "manage_tags").expect("manage_tags tool must exist");
        let tag_actions = tag_tool["inputSchema"]["properties"]["action"]["enum"].as_array().unwrap();
        assert_eq!(tag_actions.len(), 3);
        assert!(!tag_actions.iter().any(|a| a.as_str().unwrap().contains("filter")));

        let ov_rpc = handle_mcp_rpc(
            &state.db,
            &state.ws,
            ADMIN_USER_ID,
            &json!({"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "get_workspace_overview", "arguments": {}}}),
        );
        let ov: Value = serde_json::from_str(ov_rpc["result"]["content"][0]["text"].as_str().unwrap()).unwrap();
        assert!(ov.as_object().unwrap().get("filters").is_none());
        assert_eq!(ov["tags"].as_array().unwrap().len(), 1);

        let create_tag_rpc = handle_mcp_rpc(
            &state.db,
            &state.ws,
            ADMIN_USER_ID,
            &json!({"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "manage_tags", "arguments": {"action": "create_tag", "name": "MCP标签"}}}),
        );
        assert_eq!(create_tag_rpc["result"]["isError"], false);
        let legacy_filter_rpc = handle_mcp_rpc(
            &state.db,
            &state.ws,
            ADMIN_USER_ID,
            &json!({"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "manage_tags", "arguments": {"action": "create_filter", "name": "禁止"}}}),
        );
        assert_eq!(legacy_filter_rpc["result"]["isError"], true);

        // 5. User creation & deletion succeeds safely even with legacy `filters` table present
        let u_res = route_request("POST", "/api/v1/admin/users", &q, &hdr, r#"{"name":"临时用户"}"#.as_bytes(), &state);
        assert_eq!(u_res.status, 201);
        let uid = serde_json::from_slice::<Value>(&u_res.body).unwrap()["user_id"].as_str().unwrap().to_string();
        assert_eq!(
            route_request("DELETE", &format!("/api/v1/admin/users/{}", uid), &q, &hdr, b"", &state).status,
            200
        );

        // 6. Backup export omits `filters`, and importing a legacy backup JSON containing `"filters"` succeeds cleanly in both merge & replace modes
        let exp_res = route_request("GET", "/api/v1/backup/export", &q, &hdr, b"", &state);
        assert_eq!(exp_res.status, 200);
        let mut exp_json: Value = serde_json::from_slice(&exp_res.body).unwrap();
        assert!(exp_json.as_object().unwrap().get("filters").is_none());
        assert!(exp_json["counts"].as_object().unwrap().get("filters").is_none());

        // Inject legacy `"filters"` key into backup JSON and import into a fresh DB (which has NO `filters` table)
        exp_json["filters"] = json!([{
            "id": "flt_old_1",
            "name": "旧版过滤器",
            "color": "#4772FA",
            "rules": {"logic": "AND", "conditions": [{"field": "priority", "op": "gte", "value": 3}]}
        }]);
        exp_json["counts"]["filters"] = json!(1);

        let mut cfg_b = Config::load();
        cfg_b.env_api_key = "lp_live_fresh_target_key".into();
        let db_b = Db::open_memory().unwrap();
        let key_b = db_b.ensure_master_key(&cfg_b);
        db_b.seed_initial_data();
        let srv_b = Arc::new(AppState { db: db_b, ws: WsHub::new() });
        let hdr_b = make_auth_headers(&key_b);

        let mut q_merge = HashMap::new();
        q_merge.insert("mode".into(), "merge".into());
        let imp_merge = route_request(
            "POST",
            "/api/v1/backup/import",
            &q_merge,
            &hdr_b,
            serde_json::to_vec(&exp_json).unwrap().as_slice(),
            &srv_b,
        );
        assert_eq!(imp_merge.status, 200);
        let imp_merge_val: Value = serde_json::from_slice(&imp_merge.body).unwrap();
        assert!(imp_merge_val["imported"].as_object().unwrap().get("filters").is_none());

        let mut q_replace = HashMap::new();
        q_replace.insert("mode".into(), "replace".into());
        let imp_replace = route_request(
            "POST",
            "/api/v1/backup/import",
            &q_replace,
            &hdr_b,
            serde_json::to_vec(&exp_json).unwrap().as_slice(),
            &srv_b,
        );
        assert_eq!(imp_replace.status, 200);
        let imp_replace_val: Value = serde_json::from_slice(&imp_replace.body).unwrap();
        assert!(imp_replace_val["imported"].as_object().unwrap().get("filters").is_none());

        // Even a legacy payload containing ONLY `"filters"` is accepted gracefully without error
        let imp_filters_only = route_request(
            "POST",
            "/api/v1/backup/import",
            &q_merge,
            &hdr_b,
            r#"{"filters":[{"id":"flt_only","name":"仅过滤器"}]}"#.as_bytes(),
            &srv_b,
        );
        assert_eq!(imp_filters_only.status, 200);

        let boot_b: Value = serde_json::from_slice(
            &route_request("GET", "/api/v1/bootstrap", &q, &hdr_b, b"", &srv_b).body,
        )
        .unwrap();
        assert!(boot_b.as_object().unwrap().get("filters").is_none());
        assert_eq!(boot_b["lists"].as_array().unwrap().len(), 1);
        assert_eq!(boot_b["tags"].as_array().unwrap().len(), 2); // "重要" + "MCP标签"

        drop(state);
        let _ = std::fs::remove_file(&tmp_path);
        let _ = std::fs::remove_file(format!("{}-wal", tmp_path.display()));
        let _ = std::fs::remove_file(format!("{}-shm", tmp_path.display()));
    }
}
