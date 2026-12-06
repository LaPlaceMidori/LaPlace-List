use chrono::{Datelike, Duration, Local, NaiveDate, Weekday};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::process::Command;
use std::sync::Arc;
use std::thread;

use crate::db::{gen_id, normalize_calendar_type, now_iso, parse_calendar_type, ApiError, Db};
use crate::http::AppState;
use crate::ws::WsHub;

#[derive(Clone, Debug)]
pub struct HolidayPreset {
    pub key: &'static str,
    pub flag: &'static str,
    pub region: &'static str,
    pub name: &'static str,
    pub default_color: &'static str,
    pub description: &'static str,
    pub primary_url: &'static str,
}

pub const BUILTIN_PRESETS: &[HolidayPreset] = &[
    HolidayPreset {
        key: "cn_full",
        flag: "🇨🇳",
        region: "中国大陆",
        name: "中国节假日·传统节日·二十四节气",
        default_color: "#EF4444",
        description: "融合 Apple 官方中文节庆节气与国务院法定放假（休）/ 调休补班（班）安排",
        primary_url: "preset://cn_full",
    },
    HolidayPreset {
        key: "jp_full",
        flag: "🇯🇵",
        region: "日本",
        name: "日本国民祝日·传统节日·振替休日",
        default_color: "#EC4899",
        description: "涵盖日本全部国民の祝日、振替休日（补休）、七夕/节分/雏祭/盂兰盆/七五三/大晦日及中文注释",
        primary_url: "preset://jp_full",
    },
    HolidayPreset {
        key: "hk_zh",
        flag: "🇭🇰",
        region: "中国香港",
        name: "中国香港公众假期与传统节日",
        default_color: "#8B5CF6",
        description: "香港公众假期、农历传统节庆与特殊纪念日",
        primary_url: "https://calendars.icloud.com/holidays/hk_zh.ics",
    },
    HolidayPreset {
        key: "tw_zh",
        flag: "🇹🇼",
        region: "中国台湾",
        name: "中国台湾国定假日与民俗节日",
        default_color: "#10B981",
        description: "台湾地区国定休假日、传统民俗节日与节气",
        primary_url: "https://calendars.icloud.com/holidays/tw_zh.ics",
    },
    HolidayPreset {
        key: "kr_ko",
        flag: "🇰🇷",
        region: "韩国",
        name: "韩国法定公休日与传统节日",
        default_color: "#3B82F6",
        description: "韩国法定公休日、替代公休日与传统节庆",
        primary_url: "https://calendars.icloud.com/holidays/kr_ko.ics",
    },
    HolidayPreset {
        key: "sg_zh",
        flag: "🇸🇬",
        region: "新加坡",
        name: "新加坡公共假期（中文）",
        default_color: "#14B8A6",
        description: "新加坡法定公共假日与多元传统节日",
        primary_url: "https://calendars.icloud.com/holidays/sg_zh.ics",
    },
    HolidayPreset {
        key: "us_en",
        flag: "🇺🇸",
        region: "美国",
        name: "美国联邦法定假日与特殊纪念日",
        default_color: "#2563EB",
        description: "US Federal Holidays & Cultural Observances",
        primary_url: "https://calendars.icloud.com/holidays/us_en.ics",
    },
    HolidayPreset {
        key: "gb_en",
        flag: "🇬🇧",
        region: "英国",
        name: "英国银行假日与传统节日",
        default_color: "#F59E0B",
        description: "UK Bank Holidays & Traditional Observances",
        primary_url: "https://calendars.icloud.com/holidays/gb_en.ics",
    },
];

pub fn presets_manifest_json() -> Vec<Value> {
    BUILTIN_PRESETS
        .iter()
        .map(|p| {
            json!({
                "key": p.key,
                "flag": p.flag,
                "region": p.region,
                "name": p.name,
                "defaultColor": p.default_color,
                "description": p.description,
                "url": p.primary_url
            })
        })
        .collect()
}

pub fn find_preset(key: &str) -> Option<&'static HolidayPreset> {
    BUILTIN_PRESETS.iter().find(|p| p.key == key)
}

#[derive(Clone, Debug)]
pub struct ImportedCalEvent {
    pub start_at: String,
    pub end_at: String,
    pub is_all_day: bool,
    pub title: String,
    pub location: String,
    pub notes: String,
}

#[derive(Clone, Debug)]
struct SubRecord {
    id: String,
    user_id: String,
    calendar_id: String,
    name: String,
    url: String,
    preset_key: String,
    enabled: bool,
    synced_years: String,
    last_synced_at: Option<String>,
    last_month_end_key: String,
    last_jan1_cleanup_year: i32,
}

// MARK: - Background Lifecycle Daemon
// Rules enforced automatically by server:
// 1. On creation: immediately fetch & import current year `Y` (and `Y + 1` if added on Dec 31).
// 2. End of each month (Jan..Nov last day): refresh current year `Y` to capture newly announced rest/workday updates.
// 3. Dec 31 (month-end): pre-fetch & update next year `Y + 1` (while keeping `Y` active on Dec 31).
// 4. Jan 1 of next year (plus startup catch-up): delete all events from previous years `< current_year`.

pub fn spawn_subscription_scheduler(state: Arc<AppState>) {
    let _ = thread::Builder::new()
        .name("laplace-sub-scheduler".into())
        .stack_size(512 * 1024)
        .spawn(move || {
            // Initial startup check after 2 seconds
            thread::sleep(std::time::Duration::from_secs(2));
            let today = Local::now().date_naive();
            let _ = run_lifecycle_maintenance_with_fetcher(&state.db, &state.ws, today, &fetch_remote_url);

            // Periodic check every 15 minutes
            loop {
                thread::sleep(std::time::Duration::from_secs(15 * 60));
                let now_day = Local::now().date_naive();
                let _ = run_lifecycle_maintenance_with_fetcher(&state.db, &state.ws, now_day, &fetch_remote_url);
            }
        });
}

pub fn is_last_day_of_month(d: NaiveDate) -> bool {
    (d + Duration::days(1)).month() != d.month()
}

fn parse_synced_years_set(raw: &str) -> HashSet<i32> {
    raw.split(',')
        .filter_map(|s| s.trim().parse::<i32>().ok())
        .collect()
}

fn format_synced_years(set: &HashSet<i32>) -> String {
    let mut v: Vec<i32> = set.iter().copied().collect();
    v.sort_unstable();
    v.into_iter().map(|y| y.to_string()).collect::<Vec<_>>().join(",")
}

pub fn load_subscriptions_json(conn: &Connection, user_id: &str) -> rusqlite::Result<Vec<Value>> {
    let mut stmt = conn.prepare(
        "SELECT s.id, COALESCE(s.calendar_id,''), s.name, s.url, s.preset_key, s.color, s.enabled,
                s.synced_years, s.event_count, s.last_synced_at, s.last_month_end_key, s.last_error, s.created_at,
                COALESCE(NULLIF(c.calendar_type, ''), 'holiday')
         FROM calendar_subscriptions s
         LEFT JOIN calendars c ON c.id = s.calendar_id AND c.user_id = s.user_id
         WHERE s.user_id = ?1
         ORDER BY s.created_at ASC",
    )?;
    let rows = stmt.query_map(params![user_id], |r| {
        let raw_type = r.get::<_, Option<String>>(13)?;
        let cal_type = normalize_calendar_type(raw_type.as_deref(), true);
        Ok(json!({
            "id": r.get::<_, String>(0)?,
            "calendar_id": r.get::<_, String>(1)?,
            "name": r.get::<_, String>(2)?,
            "url": r.get::<_, String>(3)?,
            "preset_key": r.get::<_, String>(4)?,
            "color": r.get::<_, String>(5)?,
            "calendar_type": cal_type,
            "enabled": r.get::<_, i64>(6)? != 0,
            "synced_years": r.get::<_, String>(7)?,
            "event_count": r.get::<_, i64>(8)?,
            "last_synced_at": r.get::<_, Option<String>>(9)?,
            "last_month_end_key": r.get::<_, String>(10)?,
            "last_error": r.get::<_, String>(11)?,
            "created_at": r.get::<_, String>(12)?
        }))
    })?;
    Ok(rows.flatten().collect())
}

fn load_active_sub_records(conn: &Connection) -> rusqlite::Result<Vec<SubRecord>> {
    let mut stmt = conn.prepare(
        "SELECT id, user_id, COALESCE(calendar_id,''), name, url, preset_key, enabled, synced_years, last_synced_at, last_month_end_key, last_jan1_cleanup_year
         FROM calendar_subscriptions
         WHERE enabled = 1 AND COALESCE(calendar_id, '') != ''",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(SubRecord {
            id: r.get(0)?,
            user_id: r.get(1)?,
            calendar_id: r.get(2)?,
            name: r.get(3)?,
            url: r.get(4)?,
            preset_key: r.get(5)?,
            enabled: r.get::<_, i64>(6)? != 0,
            synced_years: r.get(7)?,
            last_synced_at: r.get(8)?,
            last_month_end_key: r.get(9)?,
            last_jan1_cleanup_year: r.get(10)?,
        })
    })?;
    Ok(rows.flatten().collect())
}

#[allow(clippy::too_many_arguments)]
pub fn subscribe_third_party_calendar_with_fetcher(
    db: &Db,
    ws: &WsHub,
    user_id: &str,
    preset_key_opt: Option<&str>,
    custom_url_opt: Option<&str>,
    custom_name_opt: Option<&str>,
    custom_color_opt: Option<&str>,
    calendar_type_opt: Option<&str>,
    today: NaiveDate,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<(Value, u64), ApiError> {
    let pkey = preset_key_opt.unwrap_or("").trim();
    let preset = if !pkey.is_empty() { find_preset(pkey) } else { None };

    if !pkey.is_empty() && preset.is_none() {
        return Err(ApiError::BadRequest("INVALID_PRESET", format!("未知的内置日历预设: {}", pkey)));
    }

    let resolved_url = if let Some(p) = preset {
        p.primary_url.to_string()
    } else {
        let raw = custom_url_opt.unwrap_or("").trim();
        normalize_feed_url(raw).map_err(|msg| ApiError::BadRequest("INVALID_URL", msg))?
    };

    let resolved_name = custom_name_opt
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .or_else(|| preset.map(|p| p.name))
        .unwrap_or("第三方订阅日历")
        .to_string();

    let resolved_color = custom_color_opt
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .or_else(|| preset.map(|p| p.default_color))
        .unwrap_or("#EF4444")
        .to_string();

    let effective_preset_key = preset.map(|p| p.key).unwrap_or("").to_string();
    let resolved_calendar_type = normalize_calendar_type(calendar_type_opt, true);

    // Check if this user already subscribed to exact same preset or URL -> sync & return idempotently!
    let existing_sub_id: Option<String> = db
        .read(|tx| {
            let found = if !effective_preset_key.is_empty() {
                tx.query_row(
                    "SELECT id FROM calendar_subscriptions WHERE user_id = ?1 AND preset_key = ?2 LIMIT 1",
                    params![user_id, effective_preset_key],
                    |r| r.get(0),
                )
                .optional()?
            } else {
                tx.query_row(
                    "SELECT id FROM calendar_subscriptions WHERE user_id = ?1 AND url = ?2 LIMIT 1",
                    params![user_id, resolved_url],
                    |r| r.get(0),
                )
                .optional()?
            };
            Ok(found)
        })?
        .0;

    let cur_year = today.year();
    let target_years: Vec<i32> = if today.month() == 12 && today.day() == 31 {
        vec![cur_year, cur_year + 1]
    } else {
        vec![cur_year]
    };

    if let Some(sub_id) = existing_sub_id {
        if let Some(explicit_ct) = parse_calendar_type(calendar_type_opt) {
            let _ = db.write_internal(|tx| {
                tx.execute(
                    "UPDATE calendars SET calendar_type = ?1, updated_at = ?2 WHERE subscription_id = ?3 AND user_id = ?4",
                    params![explicit_ct, now_iso(), sub_id, user_id],
                )?;
                Ok(())
            });
        }
        return sync_single_subscription_with_fetcher(db, ws, user_id, &sub_id, &target_years, today, false, fetcher);
    }

    // Fetch & parse remote calendar OUTSIDE database lock!
    let mut events_by_year: Vec<(i32, Vec<ImportedCalEvent>)> = Vec::new();
    for &yr in &target_years {
        let evs = fetch_events_for_source(&effective_preset_key, &resolved_url, yr, fetcher)
            .map_err(|msg| ApiError::BadRequest("FETCH_FAILED", format!("拉取第三方日历失败: {}", msg)))?;
        events_by_year.push((yr, evs));
    }

    let sub_id = gen_id("sub");
    let cal_id = gen_id("cal");
    let ts = now_iso();
    let years_set: HashSet<i32> = target_years.iter().copied().collect();
    let years_str = format_synced_years(&years_set);
    let month_end_key = if is_last_day_of_month(today) {
        today.format("%Y-%m-%d").to_string()
    } else {
        String::new()
    };

    let (sub_json, seq) = db.mutate(|tx| {
        tx.execute(
            "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, is_subscribed, subscription_id, sort_order, created_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, 0, 1, 1, ?6, 50, ?7, ?8)",
            params![cal_id, user_id, resolved_name, resolved_color, resolved_calendar_type, sub_id, ts, ts],
        )?;

        let mut total_inserted = 0i64;
        for (yr, evs) in &events_by_year {
            total_inserted += replace_year_events_in_tx(tx, user_id, &sub_id, &cal_id, *yr, evs, &ts)?;
        }

        tx.execute(
            "INSERT INTO calendar_subscriptions (id, user_id, calendar_id, name, url, preset_key, color, enabled, synced_years, event_count, last_synced_at, last_month_end_key, last_jan1_cleanup_year, last_error, events_json, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8, ?9, ?10, ?11, ?12, '', '[]', ?13)",
            params![
                sub_id,
                user_id,
                cal_id,
                resolved_name,
                resolved_url,
                effective_preset_key,
                resolved_color,
                years_str,
                total_inserted,
                ts,
                month_end_key,
                cur_year,
                ts
            ],
        )?;

        Db::log_activity(
            tx,
            user_id,
            "calendar_subscription",
            &sub_id,
            "create",
            &format!("导入第三方日历「{}」（{} 年共 {} 项）", resolved_name, years_str, total_inserted),
        )?;

        let all = load_subscriptions_json(tx, user_id)?;
        let item = all.into_iter().find(|v| v["id"].as_str() == Some(&sub_id)).unwrap_or(json!({}));
        Ok(item)
    })?;

    ws.broadcast(user_id, "calendar", "subscribe", Some(&cal_id), seq);
    Ok((sub_json, seq))
}

#[allow(clippy::too_many_arguments)]
pub fn sync_single_subscription_with_fetcher(
    db: &Db,
    ws: &WsHub,
    user_id: &str,
    sub_id: &str,
    target_years: &[i32],
    today: NaiveDate,
    mark_month_end: bool,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<(Value, u64), ApiError> {
    let rec: SubRecord = db
        .read(|tx| {
            tx.query_row(
                "SELECT id, user_id, COALESCE(calendar_id,''), name, url, preset_key, enabled, synced_years, last_synced_at, last_month_end_key, last_jan1_cleanup_year
                 FROM calendar_subscriptions WHERE id = ?1 AND user_id = ?2",
                params![sub_id, user_id],
                |r| {
                    Ok(SubRecord {
                        id: r.get(0)?,
                        user_id: r.get(1)?,
                        calendar_id: r.get(2)?,
                        name: r.get(3)?,
                        url: r.get(4)?,
                        preset_key: r.get(5)?,
                        enabled: r.get::<_, i64>(6)? != 0,
                        synced_years: r.get(7)?,
                        last_synced_at: r.get(8)?,
                        last_month_end_key: r.get(9)?,
                        last_jan1_cleanup_year: r.get(10)?,
                    })
                },
            )
            .optional()?
            .ok_or(ApiError::NotFound("SUBSCRIPTION_NOT_FOUND"))
        })?
        .0;

    let mut fetched_batches: Vec<(i32, Vec<ImportedCalEvent>)> = Vec::new();
    for &yr in target_years {
        match fetch_events_for_source(&rec.preset_key, &rec.url, yr, fetcher) {
            Ok(evs) => fetched_batches.push((yr, evs)),
            Err(err_msg) => {
                let _ = db.write_internal(|tx| {
                    tx.execute(
                        "UPDATE calendar_subscriptions SET last_error = ?1 WHERE id = ?2 AND user_id = ?3",
                        params![err_msg, sub_id, user_id],
                    )?;
                    Ok(())
                });
                return Err(ApiError::BadRequest("SYNC_FAILED", format!("同步「{}」失败: {}", rec.name, err_msg)));
            }
        }
    }

    let ts = now_iso();
    let cur_year = today.year();
    let today_key = today.format("%Y-%m-%d").to_string();

    let (updated_sub, seq) = db.mutate(|tx| {
        let cal_exists: bool = tx
            .query_row(
                "SELECT 1 FROM calendars WHERE id = ?1 AND user_id = ?2",
                params![rec.calendar_id, user_id],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false);
        if !cal_exists {
            let sub_color: String = tx
                .query_row(
                    "SELECT color FROM calendar_subscriptions WHERE id = ?1 AND user_id = ?2",
                    params![sub_id, user_id],
                    |r| r.get(0),
                )
                .unwrap_or_else(|_| "#EF4444".to_string());
            tx.execute(
                "INSERT INTO calendars (id, user_id, name, color, calendar_type, is_default, is_visible, is_subscribed, subscription_id, sort_order, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, 'holiday', 0, 1, 1, ?5, 50, ?6, ?7)",
                params![rec.calendar_id, user_id, rec.name, sub_color, sub_id, ts, ts],
            )?;
        }

        let min_year_str = format!("{:04}", cur_year);
        tx.execute(
            "DELETE FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND substr(start_at, 1, 4) < ?3",
            params![rec.calendar_id, user_id, min_year_str],
        )?;

        let mut years_set = parse_synced_years_set(&rec.synced_years);
        years_set.retain(|&y| y >= cur_year);
        for (yr, evs) in &fetched_batches {
            replace_year_events_in_tx(tx, user_id, sub_id, &rec.calendar_id, *yr, evs, &ts)?;
            years_set.insert(*yr);
        }

        let total_cnt: i64 = tx.query_row(
            "SELECT COUNT(*) FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND is_deleted = 0",
            params![rec.calendar_id, user_id],
            |r| r.get(0),
        )?;

        let next_me_key = if mark_month_end || is_last_day_of_month(today) {
            today_key.clone()
        } else {
            rec.last_month_end_key.clone()
        };
        let years_str = format_synced_years(&years_set);

        tx.execute(
            "UPDATE calendar_subscriptions
             SET synced_years = ?1, event_count = ?2, last_synced_at = ?3, last_month_end_key = ?4, last_jan1_cleanup_year = ?5, last_error = ''
             WHERE id = ?6 AND user_id = ?7",
            params![years_str, total_cnt, ts, next_me_key, cur_year, sub_id, user_id],
        )?;
        tx.execute(
            "UPDATE calendars SET updated_at = ?1 WHERE id = ?2 AND user_id = ?3",
            params![ts, rec.calendar_id, user_id],
        )?;

        let all = load_subscriptions_json(tx, user_id)?;
        let item = all.into_iter().find(|v| v["id"].as_str() == Some(sub_id)).unwrap_or(json!({}));
        Ok(item)
    })?;

    ws.broadcast(user_id, "calendar_event", "sync_subscription", Some(&rec.calendar_id), seq);
    Ok((updated_sub, seq))
}

pub fn delete_subscription(db: &Db, ws: &WsHub, user_id: &str, sub_id: &str) -> Result<u64, ApiError> {
    let (cal_id_opt, seq) = db.mutate(|tx| {
        let cal_id: Option<String> = tx
            .query_row(
                "SELECT calendar_id FROM calendar_subscriptions WHERE id = ?1 AND user_id = ?2",
                params![sub_id, user_id],
                |r| r.get(0),
            )
            .optional()?
            .flatten();
        if cal_id.is_none() {
            let exists: bool = tx
                .query_row(
                    "SELECT 1 FROM calendar_subscriptions WHERE id = ?1 AND user_id = ?2",
                    params![sub_id, user_id],
                    |_| Ok(true),
                )
                .optional()?
                .unwrap_or(false);
            if !exists {
                return Err(ApiError::NotFound("SUBSCRIPTION_NOT_FOUND"));
            }
        }
        tx.execute(
            "DELETE FROM calendar_subscriptions WHERE id = ?1 AND user_id = ?2",
            params![sub_id, user_id],
        )?;
        if let Some(ref cid) = cal_id {
            if !cid.is_empty() {
                let is_def: i64 = tx
                    .query_row(
                        "SELECT is_default FROM calendars WHERE id = ?1 AND user_id = ?2",
                        params![cid, user_id],
                        |r| r.get(0),
                    )
                    .optional()?
                    .unwrap_or(0);
                if is_def == 0 {
                    tx.execute(
                        "DELETE FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2",
                        params![cid, user_id],
                    )?;
                    tx.execute(
                        "DELETE FROM calendars WHERE id = ?1 AND user_id = ?2",
                        params![cid, user_id],
                    )?;
                }
            }
        }
        Ok(cal_id)
    })?;

    ws.broadcast(user_id, "calendar", "unsubscribe", cal_id_opt.as_deref(), seq);
    Ok(seq)
}

pub fn run_lifecycle_maintenance_with_fetcher(
    db: &Db,
    ws: &WsHub,
    today: NaiveDate,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<usize, ApiError> {
    let subs = db.read(|tx| Ok(load_active_sub_records(tx)?))?.0;
    if subs.is_empty() {
        return Ok(0);
    }

    let cur_year = today.year();
    let min_year_str = format!("{:04}", cur_year);
    let is_month_end = is_last_day_of_month(today);
    let is_dec_31 = today.month() == 12 && today.day() == 31;
    let today_key = today.format("%Y-%m-%d").to_string();
    let mut touched = 0usize;

    for sub in subs {
        if !sub.enabled {
            continue;
        }
        let uid = sub.user_id.as_str();

        let has_old_events: bool = db
            .read(|tx| {
                let cnt: i64 = tx.query_row(
                    "SELECT COUNT(*) FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND substr(start_at, 1, 4) < ?3",
                    params![sub.calendar_id, uid, min_year_str],
                    |r| r.get(0),
                )?;
                Ok(cnt > 0)
            })?
            .0;

        if sub.last_jan1_cleanup_year < cur_year || has_old_events {
            let ts = now_iso();
            let (_, seq) = db.mutate(|tx| {
                let removed = tx.execute(
                    "DELETE FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND substr(start_at, 1, 4) < ?3",
                    params![sub.calendar_id, uid, min_year_str],
                )?;
                let mut years_set = parse_synced_years_set(&sub.synced_years);
                years_set.retain(|&y| y >= cur_year);
                let years_str = format_synced_years(&years_set);
                let rem_cnt: i64 = tx.query_row(
                    "SELECT COUNT(*) FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND is_deleted = 0",
                    params![sub.calendar_id, uid],
                    |r| r.get(0),
                )?;
                tx.execute(
                    "UPDATE calendar_subscriptions SET synced_years = ?1, event_count = ?2, last_jan1_cleanup_year = ?3 WHERE id = ?4 AND user_id = ?5",
                    params![years_str, rem_cnt, cur_year, sub.id, uid],
                )?;
                if removed > 0 {
                    Db::log_activity(
                        tx,
                        uid,
                        "calendar_subscription",
                        &sub.id,
                        "cleanup",
                        &format!("跨年自动清理「{}」去年历史日程 {} 项", sub.name, removed),
                    )?;
                    tx.execute(
                        "UPDATE calendars SET updated_at = ?1 WHERE id = ?2 AND user_id = ?3",
                        params![ts, sub.calendar_id, uid],
                    )?;
                }
                Ok(removed)
            })?;
            ws.broadcast(uid, "calendar_event", "cleanup_old_year", Some(&sub.calendar_id), seq);
            touched += 1;
        }

        let synced_set = parse_synced_years_set(&sub.synced_years);
        let missing_cur_year = sub.last_synced_at.is_none() || !synced_set.contains(&cur_year);
        let due_month_end = is_month_end && sub.last_month_end_key != today_key;

        if due_month_end {
            let years = if is_dec_31 {
                vec![cur_year, cur_year + 1]
            } else {
                vec![cur_year]
            };
            if sync_single_subscription_with_fetcher(db, ws, uid, &sub.id, &years, today, true, fetcher).is_ok() {
                touched += 1;
            }
        } else if missing_cur_year {
            let years = if is_dec_31 {
                vec![cur_year, cur_year + 1]
            } else {
                vec![cur_year]
            };
            if sync_single_subscription_with_fetcher(db, ws, uid, &sub.id, &years, today, false, fetcher).is_ok() {
                touched += 1;
            }
        }
    }

    Ok(touched)
}

fn replace_year_events_in_tx(
    tx: &Connection,
    user_id: &str,
    sub_id: &str,
    cal_id: &str,
    year: i32,
    events: &[ImportedCalEvent],
    ts: &str,
) -> rusqlite::Result<i64> {
    let yr_str = format!("{:04}", year);
    tx.execute(
        "DELETE FROM calendar_events WHERE calendar_id = ?1 AND user_id = ?2 AND substr(start_at, 1, 4) = ?3",
        params![cal_id, user_id, yr_str],
    )?;

    let mut inserted = 0i64;
    for ev in events {
        let eid = deterministic_sub_event_id(sub_id, &ev.start_at, &ev.title);
        tx.execute(
            "INSERT OR REPLACE INTO calendar_events (id, user_id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, is_deleted, created_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, NULL, '[-1]', 0, ?10, ?11)",
            params![
                eid,
                user_id,
                cal_id,
                ev.title,
                ev.location,
                ev.notes,
                ev.start_at,
                ev.end_at,
                if ev.is_all_day { 1 } else { 0 },
                ts,
                ts
            ],
        )?;
        inserted += 1;
    }
    Ok(inserted)
}

fn deterministic_sub_event_id(sub_id: &str, start_at: &str, title: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(format!("{}:{}:{}", sub_id, start_at, title).as_bytes());
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(16);
    for b in &digest[..8] {
        hex.push_str(&format!("{:02x}", b));
    }
    format!("subev_{}", hex)
}

// MARK: - Secure Remote Fetch & Multi-Source Preset Aggregation

pub fn normalize_feed_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("订阅链接不能为空".into());
    }
    if trimmed.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err("订阅链接包含非法空白或控制字符".into());
    }
    if let Some(rest) = trimmed.strip_prefix("webcal://") {
        return Ok(format!("https://{}", rest));
    }
    if let Some(rest) = trimmed.strip_prefix("webcals://") {
        return Ok(format!("https://{}", rest));
    }
    if trimmed.starts_with("https://") || trimmed.starts_with("http://") {
        return Ok(trimmed.to_string());
    }
    Err("订阅链接必须以 https://、http:// 或 webcal:// 开头".into())
}

pub fn fetch_remote_url(url: &str) -> Result<String, String> {
    let safe_url = normalize_feed_url(url)?;
    let out = Command::new("curl")
        .args([
            "-fsSL",
            "--compressed",
            "--proto",
            "=http,https",
            "--max-time",
            "20",
            "--max-filesize",
            "5242880",
            "-A",
            "LaPlaceList-Server/2.0",
            &safe_url,
        ])
        .output()
        .map_err(|e| format!("无法调用系统网络拉取器: {}", e))?;

    if !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        return Err(format!("HTTP 拉取失败: {}", stderr.trim()));
    }
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

fn fetch_events_for_source(
    preset_key: &str,
    url: &str,
    year: i32,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<Vec<ImportedCalEvent>, String> {
    if preset_key == "cn_full" || url == "preset://cn_full" {
        return fetch_china_combined(year, fetcher);
    }
    if preset_key == "jp_full" || url == "preset://jp_full" {
        return fetch_japan_combined(year, fetcher);
    }

    let raw_ics = fetcher(url)?;
    if !raw_ics.contains("BEGIN:VCALENDAR") {
        return Err("目标地址返回的不是有效的 iCalendar (.ics) 内容".into());
    }
    Ok(parse_ics_for_year(&raw_ics, year))
}

fn fetch_china_combined(
    year: i32,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<Vec<ImportedCalEvent>, String> {
    let mut merged: Vec<ImportedCalEvent> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();

    // 1. Apple iCloud Official CN Holidays + Lunar Festivals + 24 Solar Terms
    if let Ok(ics) = fetcher("https://calendars.icloud.com/holidays/cn_zh.ics") {
        for ev in parse_ics_for_year(&ics, year) {
            let key = (ev.start_at.clone(), normalize_cn_holiday_key(&ev.title));
            if seen.insert(key) {
                merged.push(ev);
            }
        }
    }

    // 2. State Council Statutory Off-Days & Makeup Workdays (`holiday-cn` JSON)
    let json_urls = [
        format!("https://fastly.jsdelivr.net/gh/NateScarlet/holiday-cn@master/{}.json", year),
        format!("https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/{}.json", year),
    ];
    for jurl in &json_urls {
        if let Ok(raw_json) = fetcher(jurl) {
            if let Ok(val) = serde_json::from_str::<Value>(&raw_json) {
                if let Some(days) = val.get("days").and_then(|v| v.as_array()) {
                    for d in days {
                        let Some(date_str) = d.get("date").and_then(|v| v.as_str()).filter(|s| s.len() == 10) else {
                            continue;
                        };
                        if !date_str.starts_with(&format!("{:04}-", year)) {
                            continue;
                        }
                        let name = d.get("name").and_then(|v| v.as_str()).unwrap_or("节假日");
                        let is_off = d.get("isOffDay").and_then(|v| v.as_bool()).unwrap_or(true);
                        let title = if is_off {
                            format!("{}（休）", name)
                        } else {
                            format!("{}（班）", name)
                        };
                        let notes = if is_off {
                            format!("中国法定节假日放假休息 · {}", name)
                        } else {
                            format!("中国法定节假日调休补班 · {}", name)
                        };
                        let key = (date_str.to_string(), normalize_cn_holiday_key(&title));
                        if seen.insert(key) {
                            merged.push(ImportedCalEvent {
                                start_at: date_str.to_string(),
                                end_at: date_str.to_string(),
                                is_all_day: true,
                                title,
                                location: "中国".into(),
                                notes,
                            });
                        }
                    }
                    break;
                }
            }
        }
    }

    if merged.is_empty() {
        return Err("无法从上游获取中国节假日数据，请检查网络连接".into());
    }
    merged.sort_by(|a, b| a.start_at.cmp(&b.start_at).then_with(|| a.title.cmp(&b.title)));
    Ok(merged)
}

fn normalize_cn_holiday_key(title: &str) -> String {
    title.replace('(', "（").replace(')', "）").trim().to_string()
}

fn fetch_japan_combined(
    year: i32,
    fetcher: &dyn Fn(&str) -> Result<String, String>,
) -> Result<Vec<ImportedCalEvent>, String> {
    let mut merged: Vec<ImportedCalEvent> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();

    // 1. Google Calendar Official Japanese Holidays + Traditional Observances (七夕/節分/ひな祭り/七五三/大晦日)
    let google_jp = "https://calendar.google.com/calendar/ical/ja.japanese%23holiday%40group.v.calendar.google.com/public/basic.ics";
    if let Ok(ics) = fetcher(google_jp) {
        for mut ev in parse_ics_for_year(&ics, year) {
            ev.location = "日本".into();
            ev.notes = annotate_japanese_holiday(&ev.title, &ev.notes);
            let key = (ev.start_at.clone(), ev.title.clone());
            if seen.insert(key) {
                merged.push(ev);
            }
        }
    }

    // 2. Apple iCloud Official Japan Holidays (`国民の祝日` / `振替休日`)
    if let Ok(ics) = fetcher("https://calendars.icloud.com/holidays/jp_ja.ics") {
        for mut ev in parse_ics_for_year(&ics, year) {
            ev.location = "日本".into();
            ev.notes = annotate_japanese_holiday(&ev.title, &ev.notes);
            // Avoid duplicating e.g. "こどもの日 振替休日" vs "振替休日" on same day
            let already_has_furikae = ev.title == "振替休日"
                && merged
                    .iter()
                    .any(|m| m.start_at == ev.start_at && m.title.contains("振替休日"));
            if !already_has_furikae {
                let key = (ev.start_at.clone(), ev.title.clone());
                if seen.insert(key) {
                    merged.push(ev);
                }
            }
        }
    }

    if merged.is_empty() {
        return Err("无法从上游获取日本节假日数据，请检查网络连接".into());
    }

    // Supplement traditional Obon festival (`お盆` 8/13 - 8/15) if not already in feed
    let obon_start = format!("{:04}-08-13", year);
    let obon_end = format!("{:04}-08-15", year);
    if !merged.iter().any(|e| e.title.contains("お盆")) {
        merged.push(ImportedCalEvent {
            start_at: obon_start,
            end_at: obon_end,
            is_all_day: true,
            title: "お盆（盂兰盆休）".into(),
            location: "日本".into(),
            notes: "日本传统年中行事与夏季连休期 · 盂兰盆节（8月13日–8月15日）".into(),
        });
    }

    merged.sort_by(|a, b| a.start_at.cmp(&b.start_at).then_with(|| a.title.cmp(&b.title)));
    Ok(merged)
}

fn annotate_japanese_holiday(title: &str, existing_notes: &str) -> String {
    let zh_desc = if title.contains("振替休日") {
        "日本法定补假休息日（振替休日）"
    } else if title.contains("国民の休日") {
        "日本法定公休休息日（国民之休日）"
    } else if title.contains("銀行休業日") {
        "日本年初年末银行法定休息日"
    } else {
        match title {
            "元日" => "日本法定国民祝日（休息日）· 元旦新年",
            "成人の日" => "日本法定国民祝日（休息日）· 成人之日（1月第2个周一）",
            "建国記念の日" => "日本法定国民祝日（休息日）· 建国纪念日",
            "天皇誕生日" => "日本法定国民祝日（休息日）· 天皇诞辰",
            "春分の日" => "日本法定国民祝日（休息日）· 春分之日",
            "昭和の日" => "日本法定国民祝日（休息日）· 昭和之日（黄金周）",
            "憲法記念日" => "日本法定国民祝日（休息日）· 宪法纪念日（黄金周）",
            "みどりの日" => "日本法定国民祝日（休息日）· 绿之日（黄金周）",
            "こどもの日" => "日本法定国民祝日（休息日）· 儿童节 / 端午节（黄金周）",
            "海の日" => "日本法定国民祝日（休息日）· 海之日（7月第3个周一）",
            "山の日" => "日本法定国民祝日（休息日）· 山之日",
            "敬老の日" => "日本法定国民祝日（休息日）· 敬老之日（9月第3个周一）",
            "秋分の日" => "日本法定国民祝日（休息日）· 秋分之日",
            "スポーツの日" | "体育の日" => "日本法定国民祝日（休息日）· 运动之日（10月第2个周一）",
            "文化の日" => "日本法定国民祝日（休息日）· 文化之日",
            "勤労感謝の日" => "日本法定国民祝日（休息日）· 勤劳感谢之日",
            "節分" => "日本传统年中行事 · 节分（立春前日撒豆驱邪）",
            "ひな祭り" | "桃の節句" => "日本传统年中行事 · 雏祭 / 女儿节（3月3日）",
            "母の日" => "日本特殊纪念日 · 母亲节",
            "父の日" => "日本特殊纪念日 · 父亲节",
            "七夕" => "日本传统年中行事 · 七夕节（7月7日）",
            "七五三" => "日本传统年中行事 · 七五三儿童祈福节（11月15日）",
            "クリスマス" => "日本岁时节日 · 圣诞节",
            "大晦日" => "日本传统除夕 · 大晦日（12月31日）",
            _ => "",
        }
    };

    if zh_desc.is_empty() {
        existing_notes.to_string()
    } else if existing_notes.trim().is_empty() {
        zh_desc.to_string()
    } else {
        format!("{} · {}", zh_desc, existing_notes.trim())
    }
}

// MARK: - Full RFC 5545 VEVENT + Yearly RRULE + EXDATE Parser for Target Year

pub fn parse_ics_for_year(ics_raw: &str, target_year: i32) -> Vec<ImportedCalEvent> {
    let unfolded = unfold_ics_lines(ics_raw);
    let mut out: Vec<ImportedCalEvent> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();

    let mut in_vevent = false;
    let mut summary = String::new();
    let mut location = String::new();
    let mut description = String::new();
    let mut special_day = String::new();
    let mut dtstart: Option<(String, String)> = None;
    let mut dtend: Option<(String, String)> = None;
    let mut rrule: Option<String> = None;
    let mut exdates: HashSet<NaiveDate> = HashSet::new();

    for raw_line in unfolded.lines() {
        let line = raw_line.trim();
        if line.eq_ignore_ascii_case("BEGIN:VEVENT") {
            in_vevent = true;
            summary.clear();
            location.clear();
            description.clear();
            special_day.clear();
            dtstart = None;
            dtend = None;
            rrule = None;
            exdates.clear();
            continue;
        }
        if line.eq_ignore_ascii_case("END:VEVENT") {
            if in_vevent {
                in_vevent = false;
                if let Some(ev) = materialize_vevent_for_year(
                    &summary,
                    &location,
                    &description,
                    &special_day,
                    dtstart.as_ref(),
                    dtend.as_ref(),
                    rrule.as_deref(),
                    &exdates,
                    target_year,
                ) {
                    let k = (ev.start_at.clone(), ev.title.clone());
                    if seen.insert(k) {
                        out.push(ev);
                    }
                }
            }
            continue;
        }
        if !in_vevent {
            continue;
        }

        let Some((left, val)) = line.split_once(':') else {
            continue;
        };
        let prop = left.split(';').next().unwrap_or("").to_ascii_uppercase();
        let params_upper = left.to_ascii_uppercase();

        match prop.as_str() {
            "SUMMARY" => summary = unescape_ics_text(val).trim().to_string(),
            "LOCATION" => location = unescape_ics_text(val).trim().to_string(),
            "DESCRIPTION" => description = unescape_ics_text(val).trim().to_string(),
            "X-APPLE-SPECIAL-DAY" => special_day = val.trim().to_ascii_uppercase(),
            "DTSTART" => dtstart = Some((params_upper, val.trim().to_string())),
            "DTEND" => dtend = Some((params_upper, val.trim().to_string())),
            "RRULE" => rrule = Some(val.trim().to_ascii_uppercase()),
            "EXDATE" => {
                for part in val.split(',') {
                    if let Some(d) = parse_ics_ymd(part.trim()) {
                        exdates.insert(d);
                    }
                }
            }
            _ => {}
        }
    }

    out.sort_by(|a, b| a.start_at.cmp(&b.start_at).then_with(|| a.title.cmp(&b.title)));
    out
}

#[allow(clippy::too_many_arguments)]
fn materialize_vevent_for_year(
    summary: &str,
    location: &str,
    description: &str,
    special_day: &str,
    dtstart_opt: Option<&(String, String)>,
    dtend_opt: Option<&(String, String)>,
    rrule_opt: Option<&str>,
    exdates: &HashSet<NaiveDate>,
    target_year: i32,
) -> Option<ImportedCalEvent> {
    if summary.is_empty() {
        return None;
    }
    let (s_params, s_val) = dtstart_opt?;
    let base_start_date = parse_ics_ymd(s_val)?;

    let is_all_day = s_params.contains("VALUE=DATE") || (!s_val.contains('T') && s_val.len() >= 8);
    let time_suffix_start = if !is_all_day {
        extract_time_hms(s_val)
    } else {
        None
    };
    let time_suffix_end = if !is_all_day {
        dtend_opt.and_then(|(_, ev)| extract_time_hms(ev))
    } else {
        None
    };

    let duration_days: i64 = if let Some((_, eval)) = dtend_opt {
        if let Some(end_d) = parse_ics_ymd(eval) {
            let raw_diff = (end_d - base_start_date).num_days();
            if is_all_day {
                (raw_diff - 1).max(0)
            } else {
                raw_diff.max(0)
            }
        } else {
            0
        }
    } else {
        0
    };

    let mut notes = description.to_string();
    if special_day == "WORK-HOLIDAY" && notes.is_empty() {
        notes = "法定节假日放假（休）".to_string();
    } else if special_day == "ALTERNATE-WORKDAY" && notes.is_empty() {
        notes = "法定调休补班日（班）".to_string();
    }

    let matched_start_date: NaiveDate = if let Some(rr) = rrule_opt {
        expand_yearly_rrule_for_year(base_start_date, rr, target_year)?
    } else {
        let end_d = base_start_date + Duration::days(duration_days);
        if base_start_date.year() != target_year && end_d.year() != target_year {
            return None;
        }
        base_start_date
    };

    if exdates.contains(&matched_start_date) {
        return None;
    }

    let matched_end_date = matched_start_date + Duration::days(duration_days);
    let (start_at, end_at) = if is_all_day {
        (
            matched_start_date.format("%Y-%m-%d").to_string(),
            matched_end_date.format("%Y-%m-%d").to_string(),
        )
    } else {
        let st = time_suffix_start.unwrap_or_else(|| "09:00:00".to_string());
        let et = time_suffix_end.unwrap_or_else(|| st.clone());
        (
            format!("{}T{}", matched_start_date.format("%Y-%m-%d"), st),
            format!("{}T{}", matched_end_date.format("%Y-%m-%d"), et),
        )
    };

    Some(ImportedCalEvent {
        start_at,
        end_at,
        is_all_day,
        title: summary.to_string(),
        location: location.to_string(),
        notes,
    })
}

fn expand_yearly_rrule_for_year(base_start: NaiveDate, rrule: &str, target_year: i32) -> Option<NaiveDate> {
    if target_year < base_start.year() {
        return None;
    }

    let mut kv: HashMap<&str, &str> = HashMap::new();
    for part in rrule.split(';') {
        if let Some((k, v)) = part.split_once('=') {
            kv.insert(k.trim(), v.trim());
        }
    }

    if kv.get("FREQ").copied() != Some("YEARLY") {
        return (base_start.year() == target_year).then_some(base_start);
    }

    let interval: i32 = kv
        .get("INTERVAL")
        .and_then(|v| v.parse::<i32>().ok())
        .unwrap_or(1)
        .max(1);
    let year_diff = target_year - base_start.year();
    if year_diff % interval != 0 {
        return None;
    }

    if let Some(count_val) = kv.get("COUNT").and_then(|v| v.parse::<i32>().ok()) {
        let step_index = year_diff / interval;
        if step_index >= count_val {
            return None;
        }
    }

    let month: u32 = kv
        .get("BYMONTH")
        .and_then(|v| v.split(',').next())
        .and_then(|v| v.parse::<u32>().ok())
        .unwrap_or_else(|| base_start.month());

    let candidate: NaiveDate = if let Some(byday_raw) = kv.get("BYDAY").and_then(|v| v.split(',').next()) {
        parse_nth_weekday_in_month(target_year, month, byday_raw)?
    } else {
        let dom: u32 = kv
            .get("BYMONTHDAY")
            .and_then(|v| v.split(',').next())
            .and_then(|v| v.parse::<u32>().ok())
            .unwrap_or_else(|| base_start.day());
        NaiveDate::from_ymd_opt(target_year, month, dom)?
    };

    if let Some(until_raw) = kv.get("UNTIL") {
        if let Some(until_d) = parse_ics_ymd(until_raw) {
            if candidate > until_d {
                return None;
            }
        }
    }

    Some(candidate)
}

fn parse_nth_weekday_in_month(year: i32, month: u32, spec: &str) -> Option<NaiveDate> {
    if spec.len() < 2 {
        return None;
    }
    let (ord_part, wd_part) = spec.split_at(spec.len() - 2);
    let weekday = match wd_part {
        "MO" => Weekday::Mon,
        "TU" => Weekday::Tue,
        "WE" => Weekday::Wed,
        "TH" => Weekday::Thu,
        "FR" => Weekday::Fri,
        "SA" => Weekday::Sat,
        "SU" => Weekday::Sun,
        _ => return None,
    };
    let nth: i32 = if ord_part.is_empty() {
        1
    } else {
        ord_part.parse::<i32>().ok()?
    };

    if nth > 0 {
        let first = NaiveDate::from_ymd_opt(year, month, 1)?;
        let offset = (weekday.num_days_from_monday() as i32 - first.weekday().num_days_from_monday() as i32 + 7) % 7;
        let day = 1 + offset as u32 + ((nth as u32 - 1) * 7);
        NaiveDate::from_ymd_opt(year, month, day)
    } else if nth < 0 {
        let next_month_first = if month == 12 {
            NaiveDate::from_ymd_opt(year + 1, 1, 1)?
        } else {
            NaiveDate::from_ymd_opt(year, month + 1, 1)?
        };
        let last_day = next_month_first - Duration::days(1);
        let back_offset =
            (last_day.weekday().num_days_from_monday() as i32 - weekday.num_days_from_monday() as i32 + 7) % 7;
        let weeks_back = (-nth - 1) * 7;
        let target = last_day - Duration::days((back_offset + weeks_back) as i64);
        (target.month() == month).then_some(target)
    } else {
        None
    }
}

fn parse_ics_ymd(raw: &str) -> Option<NaiveDate> {
    let digits: String = raw.chars().filter(|c| c.is_ascii_digit()).take(8).collect();
    if digits.len() == 8 {
        NaiveDate::parse_from_str(&digits, "%Y%m%d").ok()
    } else {
        None
    }
}

fn extract_time_hms(raw: &str) -> Option<String> {
    let (_, after_t) = raw.split_once('T')?;
    let digits: String = after_t.chars().filter(|c| c.is_ascii_digit()).take(6).collect();
    if digits.len() >= 4 {
        let hh = &digits[0..2];
        let mm = &digits[2..4];
        let ss = if digits.len() >= 6 { &digits[4..6] } else { "00" };
        Some(format!("{}:{}:{}", hh, mm, ss))
    } else {
        None
    }
}

fn unfold_ics_lines(raw: &str) -> String {
    let normalized = raw.replace("\r\n", "\n");
    let mut out = String::with_capacity(normalized.len());
    for (idx, line) in normalized.lines().enumerate() {
        if let Some(cont) = line.strip_prefix(' ').or_else(|| line.strip_prefix('\t')) {
            out.push_str(cont);
        } else {
            if idx > 0 {
                out.push('\n');
            }
            out.push_str(line);
        }
    }
    out
}

fn unescape_ics_text(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let chars: Vec<char> = s.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '\\' && i + 1 < chars.len() {
            match chars[i + 1] {
                'n' | 'N' => out.push('\n'),
                ',' => out.push(','),
                ';' => out.push(';'),
                '\\' => out.push('\\'),
                other => out.push(other),
            }
            i += 2;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}
