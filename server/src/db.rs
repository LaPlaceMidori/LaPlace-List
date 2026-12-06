use chrono::Utc;
use rusqlite::{params, Connection, OpenFlags, OptionalExtension, Transaction, TransactionBehavior};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};

use crate::config::Config;

const MAX_READER_POOL: usize = 4;

pub const ADMIN_USER_ID: &str = "usr_admin";
pub const ROLE_ADMIN: &str = "admin";
pub const ROLE_USER: &str = "user";

#[derive(Debug)]
pub enum ApiError {
    BadRequest(&'static str, String),
    NotFound(&'static str),
    Forbidden(&'static str),
    Conflict(&'static str, String),
    PreconditionFailed,
    Db(rusqlite::Error),
}

impl ApiError {
    pub fn message(&self) -> String {
        match self {
            ApiError::BadRequest(_, msg) => msg.clone(),
            ApiError::NotFound(code) => (*code).to_string(),
            ApiError::Forbidden(code) => (*code).to_string(),
            ApiError::Conflict(_, msg) => msg.clone(),
            ApiError::PreconditionFailed => "ETag precondition failed".to_string(),
            ApiError::Db(e) => format!("数据库操作异常: {}", e),
        }
    }
}

impl From<rusqlite::Error> for ApiError {
    fn from(e: rusqlite::Error) -> Self {
        ApiError::Db(e)
    }
}

pub struct Db {
    db_path: Option<PathBuf>,
    writer: Mutex<Connection>,
    readers: Mutex<Vec<Connection>>,
    key_touch_cache: Mutex<HashMap<String, i64>>,
}

#[derive(Clone, Debug, serde::Serialize)]
pub struct ApiKeyInfo {
    pub id: String,
    pub user_id: String,
    pub name: String,
    pub key_prefix: String,
    pub role: String,
    pub is_master: i64,
}

impl ApiKeyInfo {
    pub fn is_admin(&self) -> bool {
        self.is_master == 1 || self.role == ROLE_ADMIN
    }
}

fn lock_unpoisoned<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

static LAST_ISO_MS: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(0);

pub fn now_iso() -> String {
    let now_ms = Utc::now().timestamp_millis();
    let mut prev = LAST_ISO_MS.load(std::sync::atomic::Ordering::Relaxed);
    let next_ms = loop {
        let candidate = if now_ms > prev { now_ms } else { prev + 1 };
        match LAST_ISO_MS.compare_exchange_weak(
            prev,
            candidate,
            std::sync::atomic::Ordering::SeqCst,
            std::sync::atomic::Ordering::Relaxed,
        ) {
            Ok(_) => break candidate,
            Err(actual) => prev = actual,
        }
    };
    chrono::DateTime::<Utc>::from_timestamp_millis(next_ms)
        .unwrap_or_else(Utc::now)
        .to_rfc3339_opts(chrono::SecondsFormat::Millis, true)
}

pub fn gen_id(prefix: &str) -> String {
    let mut bytes = [0u8; 8];
    let _ = getrandom::getrandom(&mut bytes);
    let hex: String = bytes.iter().map(|b| format!("{:02x}", b)).collect();
    if prefix.is_empty() {
        hex
    } else {
        format!("{}_{}", prefix, hex)
    }
}

pub fn gen_api_key() -> String {
    let mut bytes = [0u8; 24];
    let _ = getrandom::getrandom(&mut bytes);
    let hex: String = bytes.iter().map(|b| format!("{:02x}", b)).collect();
    format!("lp_live_{}", hex)
}

pub fn normalize_quadrant(raw: Option<&str>) -> Option<&'static str> {
    let s = raw?.trim();
    if s.is_empty() {
        return None;
    }
    match s.to_lowercase().as_str() {
        "q1" | "1" | "重要且紧急" | "紧急且重要" | "第一象限" => Some("q1"),
        "q2" | "2" | "重要不紧急" | "重要但不紧急" | "第二象限" => Some("q2"),
        "q3" | "3" | "紧急不重要" | "紧急但不重要" | "第三象限" => Some("q3"),
        "q4" | "4" | "不重要不紧急" | "不紧急不重要" | "第四象限" => Some("q4"),
        _ => None,
    }
}

pub fn priority_for_quadrant(q: &str) -> i64 {
    match q {
        "q1" => 5,
        "q2" => 3,
        "q3" => 1,
        _ => 0,
    }
}

pub fn quadrant_for_priority(p: i64) -> &'static str {
    match p {
        5 => "q1",
        3 => "q2",
        1 => "q3",
        _ => "q4",
    }
}

pub fn parse_calendar_type(raw: Option<&str>) -> Option<&'static str> {
    let s = raw?.trim();
    if s.is_empty() {
        return None;
    }
    match s.to_lowercase().as_str() {
        "normal" | "普通" | "普通日历" => Some("normal"),
        "holiday" | "节假日" | "节日" | "节假日日历" => Some("holiday"),
        "special" | "特殊" | "特殊日期" | "特殊日期日历" | "生日" | "纪念日" => Some("special"),
        _ => None,
    }
}

pub fn normalize_calendar_type(raw: Option<&str>, is_subscribed: bool) -> &'static str {
    parse_calendar_type(raw).unwrap_or(if is_subscribed { "holiday" } else { "normal" })
}

pub fn hash_key(raw: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(raw.as_bytes());
    let digest = hasher.finalize();
    digest.iter().map(|b| format!("{:02x}", b)).collect()
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

impl Db {
    pub fn open(path: &Path) -> rusqlite::Result<Self> {
        let writer = Connection::open(path)?;
        Self::init_writer_connection(&writer)?;

        let mut pool = Vec::with_capacity(MAX_READER_POOL);
        for _ in 0..2 {
            if let Ok(r) = Self::open_reader_connection(path) {
                pool.push(r);
            }
        }

        Ok(Self {
            db_path: Some(path.to_path_buf()),
            writer: Mutex::new(writer),
            readers: Mutex::new(pool),
            key_touch_cache: Mutex::new(HashMap::new()),
        })
    }

    #[cfg(test)]
    pub fn open_memory() -> rusqlite::Result<Self> {
        let writer = Connection::open_in_memory()?;
        Self::init_writer_connection(&writer)?;
        Ok(Self {
            db_path: None,
            writer: Mutex::new(writer),
            readers: Mutex::new(Vec::new()),
            key_touch_cache: Mutex::new(HashMap::new()),
        })
    }

    fn open_reader_connection(path: &Path) -> rusqlite::Result<Connection> {
        let flags = OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX;
        let conn = Connection::open_with_flags(path, flags)?;
        conn.execute_batch(
            "
            PRAGMA query_only = ON;
            PRAGMA cache_size = -500;
            PRAGMA temp_store = MEMORY;
            PRAGMA busy_timeout = 5000;
            ",
        )?;
        Ok(conn)
    }

    fn init_writer_connection(conn: &Connection) -> rusqlite::Result<()> {
        // Ultra-low-footprint SQLite WAL tuning (~1MB writer cache, 5s busy timeout, strict FK)
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA synchronous = NORMAL;
            PRAGMA foreign_keys = ON;
            PRAGMA cache_size = -1000;
            PRAGMA temp_store = MEMORY;
            PRAGMA busy_timeout = 5000;

            CREATE TABLE IF NOT EXISTS sync_meta (
              id INTEGER PRIMARY KEY CHECK (id = 1),
              seq INTEGER NOT NULL DEFAULT 1,
              updated_at TEXT NOT NULL
            );
            INSERT OR IGNORE INTO sync_meta (id, seq, updated_at) VALUES (1, 1, '1970-01-01T00:00:00.000Z');

            CREATE TABLE IF NOT EXISTS settings (
              key TEXT PRIMARY KEY,
              value TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS user_settings (
              user_id TEXT NOT NULL,
              key TEXT NOT NULL,
              value TEXT NOT NULL,
              updated_at TEXT NOT NULL,
              PRIMARY KEY (user_id, key)
            );
            CREATE TABLE IF NOT EXISTS api_keys (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              key_hash TEXT NOT NULL UNIQUE,
              key_prefix TEXT NOT NULL,
              raw_key TEXT,
              role TEXT NOT NULL DEFAULT 'user',
              is_master INTEGER NOT NULL DEFAULT 0,
              last_used_at TEXT,
              created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS folders (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              icon TEXT DEFAULT 'folder.fill',
              color TEXT DEFAULT '#36A185',
              sort_order INTEGER NOT NULL DEFAULT 0,
              is_collapsed INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS lists (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              folder_id TEXT REFERENCES folders(id) ON DELETE SET NULL,
              name TEXT NOT NULL,
              icon TEXT DEFAULT 'list.bullet',
              color TEXT DEFAULT '#36A185',
              kind TEXT NOT NULL DEFAULT 'task',
              view_mode TEXT NOT NULL DEFAULT 'list',
              sort_order INTEGER NOT NULL DEFAULT 0,
              is_archived INTEGER NOT NULL DEFAULT 0,
              is_inbox INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sections (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              list_id TEXT REFERENCES lists(id) ON DELETE CASCADE,
              name TEXT NOT NULL,
              sort_order INTEGER NOT NULL DEFAULT 0,
              is_collapsed INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS tags (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              parent_id TEXT REFERENCES tags(id) ON DELETE SET NULL,
              color TEXT DEFAULT '#4772FA',
              sort_order INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL,
              UNIQUE(user_id, name)
            );
            CREATE TABLE IF NOT EXISTS tasks (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              list_id TEXT REFERENCES lists(id) ON DELETE SET NULL,
              section_id TEXT REFERENCES sections(id) ON DELETE SET NULL,
              parent_id TEXT REFERENCES tasks(id) ON DELETE CASCADE,
              title TEXT NOT NULL,
              content TEXT NOT NULL DEFAULT '',
              kind TEXT NOT NULL DEFAULT 'task',
              status TEXT NOT NULL DEFAULT 'todo',
              priority INTEGER NOT NULL DEFAULT 0,
              quadrant TEXT,
              is_pinned INTEGER NOT NULL DEFAULT 0,
              start_date TEXT,
              due_date TEXT,
              is_all_day INTEGER NOT NULL DEFAULT 1,
              time_zone TEXT DEFAULT 'Asia/Shanghai',
              reminders_json TEXT NOT NULL DEFAULT '[]',
              repeat_rule_json TEXT,
              checklist_json TEXT NOT NULL DEFAULT '[]',
              tags_json TEXT NOT NULL DEFAULT '[]',
              attachments_json TEXT NOT NULL DEFAULT '[]',
              sort_order INTEGER NOT NULL DEFAULT 0,
              completed_at TEXT,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_tasks_list ON tasks(list_id);
            CREATE INDEX IF NOT EXISTS idx_tasks_status ON tasks(status);
            CREATE INDEX IF NOT EXISTS idx_tasks_due ON tasks(due_date);

            CREATE TABLE IF NOT EXISTS filters (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              icon TEXT DEFAULT 'line.3.horizontal.decrease',
              color TEXT DEFAULT '#4772FA',
              rules_json TEXT NOT NULL,
              sort_order INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS matrix_views (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              quadrants_json TEXT NOT NULL,
              sort_order INTEGER NOT NULL DEFAULT 0,
              is_default INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS countdowns (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              title TEXT NOT NULL,
              target_date TEXT NOT NULL,
              mode TEXT NOT NULL DEFAULT 'countdown',
              include_start_day INTEGER NOT NULL DEFAULT 0,
              is_birthday INTEGER NOT NULL DEFAULT 0,
              birth_year INTEGER,
              is_lunar INTEGER NOT NULL DEFAULT 0,
              repeat_type TEXT NOT NULL DEFAULT 'none',
              cover_gradient TEXT NOT NULL DEFAULT 'emerald',
              cover_image TEXT DEFAULT '',
              tape_color TEXT NOT NULL DEFAULT '#FDE047',
              note TEXT NOT NULL DEFAULT '',
              show_in_calendar INTEGER NOT NULL DEFAULT 1,
              sort_order INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sticky_notes (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              title TEXT NOT NULL DEFAULT '桌面便签',
              content TEXT NOT NULL DEFAULT '',
              paper_color TEXT NOT NULL DEFAULT 'yellow',
              checklist_json TEXT NOT NULL DEFAULT '[]',
              x INTEGER NOT NULL DEFAULT 120,
              y INTEGER NOT NULL DEFAULT 120,
              width INTEGER NOT NULL DEFAULT 300,
              height INTEGER NOT NULL DEFAULT 320,
              is_pinned INTEGER NOT NULL DEFAULT 1,
              list_id TEXT,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS calendars (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              name TEXT NOT NULL,
              color TEXT NOT NULL DEFAULT '#3B82F6',
              calendar_type TEXT NOT NULL DEFAULT 'normal',
              is_default INTEGER NOT NULL DEFAULT 0,
              is_visible INTEGER NOT NULL DEFAULT 1,
              is_subscribed INTEGER NOT NULL DEFAULT 0,
              subscription_id TEXT,
              sort_order INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS calendar_events (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              calendar_id TEXT NOT NULL REFERENCES calendars(id) ON DELETE CASCADE,
              title TEXT NOT NULL,
              location TEXT NOT NULL DEFAULT '',
              notes TEXT NOT NULL DEFAULT '',
              start_at TEXT NOT NULL,
              end_at TEXT NOT NULL,
              is_all_day INTEGER NOT NULL DEFAULT 0,
              repeat_rule_json TEXT,
              reminders_json TEXT NOT NULL DEFAULT '[]',
              is_deleted INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_cal_events_cal ON calendar_events(calendar_id);
            CREATE INDEX IF NOT EXISTS idx_cal_events_start ON calendar_events(start_at);
            CREATE INDEX IF NOT EXISTS idx_cal_events_del ON calendar_events(is_deleted);

            CREATE TABLE IF NOT EXISTS calendar_subscriptions (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              calendar_id TEXT REFERENCES calendars(id) ON DELETE CASCADE,
              name TEXT NOT NULL,
              url TEXT NOT NULL,
              preset_key TEXT NOT NULL DEFAULT '',
              color TEXT NOT NULL DEFAULT '#4772FA',
              enabled INTEGER NOT NULL DEFAULT 1,
              synced_years TEXT NOT NULL DEFAULT '',
              event_count INTEGER NOT NULL DEFAULT 0,
              last_synced_at TEXT,
              last_month_end_key TEXT NOT NULL DEFAULT '',
              last_jan1_cleanup_year INTEGER NOT NULL DEFAULT 0,
              last_error TEXT NOT NULL DEFAULT '',
              events_json TEXT NOT NULL DEFAULT '[]',
              created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS activity_logs (
              id TEXT PRIMARY KEY,
              user_id TEXT NOT NULL DEFAULT 'usr_admin',
              entity_type TEXT NOT NULL,
              entity_id TEXT NOT NULL,
              action TEXT NOT NULL,
              summary TEXT NOT NULL,
              created_at TEXT NOT NULL
            );
            ",
        )
    }

    pub fn get_sync_seq(conn: &Connection) -> u64 {
        conn.query_row("SELECT seq FROM sync_meta WHERE id = 1", [], |r| r.get::<_, i64>(0))
            .ok()
            .map(|v| v.max(1) as u64)
            .unwrap_or(1)
    }

    /// Executes a read-only closure inside an MVCC WAL snapshot transaction.
    /// Multiple clients can run concurrent `read` snapshots simultaneously without blocking writes.
    pub fn read<T, F>(&self, f: F) -> Result<(T, u64), ApiError>
    where
        F: FnOnce(&Transaction<'_>) -> Result<T, ApiError>,
    {
        if let Some(ref path) = self.db_path {
            let conn = {
                let mut pool = lock_unpoisoned(&self.readers);
                pool.pop()
            };
            let conn = match conn {
                Some(c) => c,
                None => Self::open_reader_connection(path)?,
            };

            let result = (|| {
                let tx = conn.unchecked_transaction()?;
                // Pin WAL snapshot immediately by reading sync_meta first
                let seq = Self::get_sync_seq(&tx);
                let out = f(&tx)?;
                let _ = tx.commit();
                Ok((out, seq))
            })();

            let mut pool = lock_unpoisoned(&self.readers);
            if pool.len() < MAX_READER_POOL {
                pool.push(conn);
            }
            result
        } else {
            let mut conn = lock_unpoisoned(&self.writer);
            let tx = conn.transaction_with_behavior(TransactionBehavior::Deferred)?;
            let seq = Self::get_sync_seq(&tx);
            let out = f(&tx)?;
            let _ = tx.commit();
            Ok((out, seq))
        }
    }

    /// Executes an atomic write transaction (`BEGIN IMMEDIATE ... COMMIT`) and increments `sync_seq`.
    /// Any error returned inside `f` automatically rolls back all changes with zero partial state.
    pub fn mutate<T, F>(&self, f: F) -> Result<(T, u64), ApiError>
    where
        F: FnOnce(&Transaction<'_>) -> Result<T, ApiError>,
    {
        let mut conn = lock_unpoisoned(&self.writer);
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let out = f(&tx)?;
        let ts = now_iso();
        tx.execute(
            "UPDATE sync_meta SET seq = seq + 1, updated_at = ?1 WHERE id = 1",
            params![ts],
        )?;
        let seq = Self::get_sync_seq(&tx);
        tx.commit()?;
        Ok((out, seq))
    }

    /// Executes an atomic internal write transaction without incrementing user data `sync_seq` (e.g. API key management).
    pub fn write_internal<T, F>(&self, f: F) -> Result<T, ApiError>
    where
        F: FnOnce(&Transaction<'_>) -> Result<T, ApiError>,
    {
        let mut conn = lock_unpoisoned(&self.writer);
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let out = f(&tx)?;
        tx.commit()?;
        Ok(out)
    }

    pub fn default_calendar_id(user_id: &str) -> String {
        if user_id == ADMIN_USER_ID {
            "cal_default".to_string()
        } else {
            format!("cal_def_{}", user_id)
        }
    }

    pub fn default_matrix_id(user_id: &str) -> String {
        if user_id == ADMIN_USER_ID {
            "mtx_default".to_string()
        } else {
            format!("mtx_def_{}", user_id)
        }
    }

    pub fn ensure_user_workspace(conn: &Connection, user_id: &str) -> rusqlite::Result<()> {
        let ts = now_iso();
        if Self::get_setting_val(conn, user_id, "app_preferences", Value::Null).is_null() {
            let _ = Self::set_setting_val(
                conn,
                user_id,
                "app_preferences",
                &json!({
                    "theme": "system",
                    "accent": "emerald",
                    "weekStart": 1,
                    "showLunar": true
                }),
            );
        }

        let has_default_cal: bool = conn
            .query_row(
                "SELECT 1 FROM calendars WHERE user_id = ?1 AND is_default = 1 LIMIT 1",
                params![user_id],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false);
        if !has_default_cal {
            let def_cal_id = Self::default_calendar_id(user_id);
            conn.execute(
                "INSERT OR IGNORE INTO calendars (id, user_id, name, color, is_default, is_visible, sort_order, created_at, updated_at)
                 VALUES (?1, ?2, '默认日历', '#3B82F6', 1, 1, 0, ?3, ?4)",
                params![def_cal_id, user_id, ts, ts],
            )?;
        }

        let has_default_mtx: bool = conn
            .query_row(
                "SELECT 1 FROM matrix_views WHERE user_id = ?1 AND is_default = 1 LIMIT 1",
                params![user_id],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false);
        if !has_default_mtx {
            let def_mtx_id = Self::default_matrix_id(user_id);
            conn.execute(
                "INSERT OR IGNORE INTO matrix_views (id, user_id, name, quadrants_json, sort_order, is_default, created_at, updated_at)
                 VALUES (?1, ?2, '默认四象限', ?3, 1, 1, ?4, ?5)",
                params![
                    def_mtx_id,
                    user_id,
                    json!({"q1":"重要且紧急","q2":"重要不紧急","q3":"紧急不重要","q4":"不重要不紧急"}).to_string(),
                    ts,
                    ts
                ],
            )?;
        }
        Ok(())
    }

    /// Gracefully validates `list_id` and `section_id` inside an active write transaction for `user_id`.
    /// If another device concurrently deleted the target list or section (or it belongs to another user),
    /// falls back safely to NULL (unassigned) instead of leaking across users or failing FK constraints.
    pub fn resolve_valid_list_and_section(
        conn: &Connection,
        user_id: &str,
        raw_list_id: Option<&str>,
        raw_section_id: Option<&str>,
    ) -> rusqlite::Result<(Option<String>, Option<String>)> {
        let valid_list_id = match raw_list_id.map(|s| s.trim()).filter(|s| !s.is_empty() && *s != "inbox") {
            Some(lid) => conn
                .query_row(
                    "SELECT id FROM lists WHERE id = ?1 AND user_id = ?2",
                    params![lid, user_id],
                    |r| r.get::<_, String>(0),
                )
                .optional()?,
            None => None,
        };

        let valid_section_id = match raw_section_id.map(|s| s.trim()).filter(|s| !s.is_empty()) {
            Some(sid) => {
                let sec_row: Option<(String, Option<String>)> = conn
                    .query_row(
                        "SELECT id, list_id FROM sections WHERE id = ?1 AND user_id = ?2",
                        params![sid, user_id],
                        |r| Ok((r.get(0)?, r.get(1)?)),
                    )
                    .optional()?;
                match sec_row {
                    Some((found_sid, sec_list_id)) => {
                        if sec_list_id == valid_list_id {
                            Some(found_sid)
                        } else {
                            None
                        }
                    }
                    None => None,
                }
            }
            None => None,
        };

        Ok((valid_list_id, valid_section_id))
    }

    /// Gracefully validates `folder_id` inside an active write transaction for `user_id`.
    pub fn resolve_valid_folder(
        conn: &Connection,
        user_id: &str,
        raw_folder_id: Option<&str>,
    ) -> rusqlite::Result<Option<String>> {
        match raw_folder_id.map(|s| s.trim()).filter(|s| !s.is_empty()) {
            Some(fid) => conn
                .query_row(
                    "SELECT id FROM folders WHERE id = ?1 AND user_id = ?2",
                    params![fid, user_id],
                    |r| r.get::<_, String>(0),
                )
                .optional(),
            None => Ok(None),
        }
    }

    /// Gracefully validates `calendar_id` inside an active write transaction for `user_id`,
    /// falling back to `user_id`'s own default calendar (and recreating it if missing).
    pub fn resolve_valid_calendar(
        conn: &Connection,
        user_id: &str,
        raw_cal_id: Option<&str>,
    ) -> rusqlite::Result<String> {
        if let Some(cid) = raw_cal_id.map(|s| s.trim()).filter(|s| !s.is_empty()) {
            if let Some(found) = conn
                .query_row(
                    "SELECT id FROM calendars WHERE id = ?1 AND user_id = ?2",
                    params![cid, user_id],
                    |r| r.get::<_, String>(0),
                )
                .optional()?
            {
                return Ok(found);
            }
        }
        if let Some(def_found) = conn
            .query_row(
                "SELECT id FROM calendars WHERE user_id = ?1 AND is_default = 1 ORDER BY created_at ASC LIMIT 1",
                params![user_id],
                |r| r.get::<_, String>(0),
            )
            .optional()?
        {
            return Ok(def_found);
        }
        let def_id = Self::default_calendar_id(user_id);
        let ts = now_iso();
        conn.execute(
            "INSERT OR IGNORE INTO calendars (id, user_id, name, color, is_default, is_visible, sort_order, created_at, updated_at)
             VALUES (?1, ?2, '默认日历', '#3B82F6', 1, 1, 0, ?3, ?4)",
            params![def_id, user_id, ts, ts],
        )?;
        Ok(def_id)
    }

    pub fn ensure_master_key(&self, cfg: &Config) -> String {
        let mut conn = lock_unpoisoned(&self.writer);
        // Ensure multi-user columns exist on api_keys even before seed_initial_data runs on existing DBs
        let _ = conn.execute("ALTER TABLE api_keys ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'", []);
        let _ = conn.execute("ALTER TABLE api_keys ADD COLUMN role TEXT NOT NULL DEFAULT 'user'", []);

        let Ok(tx) = conn.transaction_with_behavior(TransactionBehavior::Immediate) else {
            return cfg.env_api_key.clone();
        };

        let existing: Option<(String, Option<String>)> = tx
            .query_row(
                "SELECT id, raw_key FROM api_keys WHERE is_master = 1 LIMIT 1",
                [],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .unwrap_or(None);

        if !cfg.env_api_key.is_empty() {
            let h = hash_key(&cfg.env_api_key);
            let prefix = format!("{}...", &cfg.env_api_key.chars().take(12).collect::<String>());
            if let Some((id, _)) = existing {
                let _ = tx.execute(
                    "UPDATE api_keys SET user_id = ?1, role = ?2, key_hash = ?3, key_prefix = ?4, raw_key = ?5 WHERE id = ?6",
                    params![ADMIN_USER_ID, ROLE_ADMIN, h, prefix, cfg.env_api_key, id],
                );
            } else {
                let _ = tx.execute(
                    "INSERT INTO api_keys (id, user_id, name, key_hash, key_prefix, raw_key, role, is_master, created_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8)",
                    params![
                        gen_id("key"),
                        ADMIN_USER_ID,
                        "管理员账户 (ENV)",
                        h,
                        prefix,
                        cfg.env_api_key,
                        ROLE_ADMIN,
                        now_iso()
                    ],
                );
            }
            let _ = tx.commit();
            return cfg.env_api_key.clone();
        }

        if let Some((id, Some(raw))) = existing {
            let _ = tx.execute(
                "UPDATE api_keys SET user_id = ?1, role = ?2 WHERE id = ?3",
                params![ADMIN_USER_ID, ROLE_ADMIN, id],
            );
            let _ = tx.commit();
            return raw;
        }

        let raw = gen_api_key();
        let prefix = format!("{}...", &raw[..14]);
        let _ = tx.execute(
            "INSERT INTO api_keys (id, user_id, name, key_hash, key_prefix, raw_key, role, is_master, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8)",
            params![
                gen_id("key"),
                ADMIN_USER_ID,
                "管理员账户",
                hash_key(&raw),
                prefix,
                raw,
                ROLE_ADMIN,
                now_iso()
            ],
        );
        let _ = tx.commit();
        raw
    }

    pub fn create_user_account(&self, name: &str, custom_key: Option<&str>) -> Result<Value, ApiError> {
        let clean_name = name.trim();
        if clean_name.is_empty() {
            return Err(ApiError::BadRequest("EMPTY_NAME", "用户名不能为空".into()));
        }
        let raw_key = match custom_key.map(|s| s.trim()).filter(|s| !s.is_empty()) {
            Some(k) => {
                if k.chars().count() < 12 {
                    return Err(ApiError::BadRequest("WEAK_KEY", "用户密钥长度不能少于 12 位".into()));
                }
                k.to_string()
            }
            None => gen_api_key(),
        };
        let key_hash = hash_key(&raw_key);
        let key_id = gen_id("key");
        let user_id = gen_id("usr");
        let prefix = format!("{}...", raw_key.chars().take(14).collect::<String>());
        let ts = now_iso();

        self.write_internal(|tx| {
            let dup: bool = tx
                .query_row("SELECT 1 FROM api_keys WHERE key_hash = ?1", params![key_hash], |_| Ok(true))
                .optional()?
                .unwrap_or(false);
            if dup {
                return Err(ApiError::Conflict("KEY_EXISTS", "该密钥已被其他用户占用".into()));
            }
            tx.execute(
                "INSERT INTO api_keys (id, user_id, name, key_hash, key_prefix, raw_key, role, is_master, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, NULL, ?6, 0, ?7)",
                params![key_id, user_id, clean_name, key_hash, prefix, ROLE_USER, ts],
            )?;
            Self::ensure_user_workspace(tx, &user_id)?;
            Self::log_activity(
                tx,
                ADMIN_USER_ID,
                "user",
                &user_id,
                "create",
                &format!("创建普通用户账户：{}", clean_name),
            )?;
            Ok(())
        })?;

        Ok(json!({
            "id": key_id,
            "user_id": user_id,
            "name": clean_name,
            "role": ROLE_USER,
            "is_master": 0,
            "apiKey": raw_key,
            "keyPrefix": prefix,
            "created_at": ts
        }))
    }

    pub fn list_user_accounts(&self) -> Result<Vec<Value>, ApiError> {
        let (users, _) = self.read(|tx| {
            let mut stmt = tx.prepare(
                "SELECT id, user_id, name, key_prefix, role, is_master, last_used_at, created_at
                 FROM api_keys
                 ORDER BY is_master DESC, created_at ASC",
            )?;
            let rows: Vec<Value> = stmt
                .query_map([], |r| {
                    Ok(json!({
                        "id": r.get::<_, String>(0)?,
                        "user_id": r.get::<_, String>(1)?,
                        "name": r.get::<_, String>(2)?,
                        "key_prefix": r.get::<_, String>(3)?,
                        "role": r.get::<_, String>(4)?,
                        "is_master": r.get::<_, i64>(5)?,
                        "last_used_at": r.get::<_, Option<String>>(6)?,
                        "created_at": r.get::<_, String>(7)?
                    }))
                })?
                .flatten()
                .collect();
            Ok(rows)
        })?;
        Ok(users)
    }

    pub fn delete_user_account(&self, id_or_user_id: &str) -> Result<(), ApiError> {
        self.write_internal(|tx| {
            let found: Option<(String, String, i64)> = tx
                .query_row(
                    "SELECT id, user_id, is_master FROM api_keys WHERE id = ?1 OR user_id = ?1 LIMIT 1",
                    params![id_or_user_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            let Some((key_id, target_uid, is_master)) = found else {
                return Err(ApiError::NotFound("USER_NOT_FOUND"));
            };
            if is_master == 1 || target_uid == ADMIN_USER_ID {
                return Err(ApiError::Forbidden("CANNOT_DELETE_ADMIN"));
            }

            tx.execute("DELETE FROM calendar_subscriptions WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM calendar_events WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM calendars WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM sticky_notes WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM countdowns WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM matrix_views WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM filters WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM tasks WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM sections WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM lists WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM folders WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM tags WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM user_settings WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM activity_logs WHERE user_id = ?1", params![target_uid])?;
            tx.execute("DELETE FROM api_keys WHERE id = ?1", params![key_id])?;
            Ok(())
        })
    }

    pub fn verify_api_key(&self, raw: &str) -> Option<ApiKeyInfo> {
        if raw.trim().is_empty() {
            return None;
        }
        let cand = hash_key(raw.trim());
        let matched = self
            .read(|tx| {
                let mut stmt = tx.prepare(
                    "SELECT id, user_id, name, key_hash, key_prefix, role, is_master FROM api_keys",
                )?;
                let rows = stmt.query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, String>(5)?,
                        r.get::<_, i64>(6)?,
                    ))
                })?;
                for item in rows.flatten() {
                    if ct_eq(cand.as_bytes(), item.3.as_bytes()) {
                        let role = if item.6 == 1 {
                            ROLE_ADMIN.to_string()
                        } else if item.5.is_empty() {
                            ROLE_USER.to_string()
                        } else {
                            item.5
                        };
                        return Ok(Some(ApiKeyInfo {
                            id: item.0,
                            user_id: item.1,
                            name: item.2,
                            key_prefix: item.4,
                            role,
                            is_master: item.6,
                        }));
                    }
                }
                Ok(None)
            })
            .ok()
            .and_then(|(info, _)| info)?;

        // Throttle last_used_at writes to at most once per 60s via non-blocking try_lock
        let now_sec = Utc::now().timestamp();
        let should_touch = {
            let mut cache = lock_unpoisoned(&self.key_touch_cache);
            match cache.get(&matched.id) {
                Some(&prev) if now_sec - prev < 60 => false,
                _ => {
                    cache.insert(matched.id.clone(), now_sec);
                    true
                }
            }
        };
        if should_touch {
            if let Ok(conn) = self.writer.try_lock() {
                let _ = conn.execute(
                    "UPDATE api_keys SET last_used_at = ?1 WHERE id = ?2",
                    params![now_iso(), matched.id],
                );
            }
        }

        Some(matched)
    }

    pub fn get_setting_val(conn: &Connection, user_id: &str, key: &str, fallback: Value) -> Value {
        let raw: Option<String> = conn
            .query_row(
                "SELECT value FROM user_settings WHERE user_id = ?1 AND key = ?2",
                params![user_id, key],
                |r| r.get(0),
            )
            .optional()
            .unwrap_or(None);
        raw.and_then(|s| serde_json::from_str(&s).ok()).unwrap_or(fallback)
    }

    pub fn set_setting_val(conn: &Connection, user_id: &str, key: &str, val: &Value) -> rusqlite::Result<()> {
        conn.execute(
            "INSERT INTO user_settings (user_id, key, value, updated_at) VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(user_id, key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
            params![user_id, key, val.to_string(), now_iso()],
        )?;
        Ok(())
    }

    pub fn log_activity(
        conn: &Connection,
        user_id: &str,
        entity_type: &str,
        entity_id: &str,
        action: &str,
        summary: &str,
    ) -> rusqlite::Result<()> {
        conn.execute(
            "INSERT INTO activity_logs (id, user_id, entity_type, entity_id, action, summary, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![gen_id("act"), user_id, entity_type, entity_id, action, summary, now_iso()],
        )?;
        Ok(())
    }

    pub fn seed_initial_data(&self) {
        let conn = lock_unpoisoned(&self.writer);

        // Ensure no legacy ai_config or deprecated modules remain on the server
        let _ = conn.execute_batch(
            "
            DELETE FROM settings WHERE key = 'ai_config';
            DELETE FROM user_settings WHERE key = 'ai_config';
            DROP TABLE IF EXISTS habit_logs;
            DROP TABLE IF EXISTS habits;
            DROP TABLE IF EXISTS focus_sessions;
            DELETE FROM tasks WHERE kind = 'note';
            DELETE FROM lists WHERE kind = 'note';
            ",
        );

        // Migrate legacy NOT NULL list_id on tasks/sections if needed, and purge legacy 'inbox' list completely
        let tasks_notnull: i64 = conn
            .query_row(
                "SELECT \"notnull\" FROM pragma_table_info('tasks') WHERE name='list_id'",
                [],
                |r| r.get(0),
            )
            .unwrap_or(0);
        if tasks_notnull == 1 {
            let _ = conn.execute_batch(
                "
                PRAGMA foreign_keys = OFF;
                BEGIN TRANSACTION;
                CREATE TABLE sections_new (
                  id TEXT PRIMARY KEY,
                  user_id TEXT NOT NULL DEFAULT 'usr_admin',
                  list_id TEXT REFERENCES lists(id) ON DELETE CASCADE,
                  name TEXT NOT NULL,
                  sort_order INTEGER NOT NULL DEFAULT 0,
                  is_collapsed INTEGER NOT NULL DEFAULT 0,
                  created_at TEXT NOT NULL,
                  updated_at TEXT NOT NULL
                );
                INSERT INTO sections_new (id, list_id, name, sort_order, is_collapsed, created_at, updated_at)
                  SELECT id, CASE WHEN list_id='inbox' THEN NULL ELSE list_id END, name, sort_order, is_collapsed, created_at, updated_at FROM sections;
                DROP TABLE sections;
                ALTER TABLE sections_new RENAME TO sections;

                CREATE TABLE tasks_new (
                  id TEXT PRIMARY KEY,
                  user_id TEXT NOT NULL DEFAULT 'usr_admin',
                  list_id TEXT REFERENCES lists(id) ON DELETE SET NULL,
                  section_id TEXT REFERENCES sections(id) ON DELETE SET NULL,
                  parent_id TEXT REFERENCES tasks_new(id) ON DELETE CASCADE,
                  title TEXT NOT NULL,
                  content TEXT NOT NULL DEFAULT '',
                  kind TEXT NOT NULL DEFAULT 'task',
                  status TEXT NOT NULL DEFAULT 'todo',
                  priority INTEGER NOT NULL DEFAULT 0,
                  quadrant TEXT,
                  is_pinned INTEGER NOT NULL DEFAULT 0,
                  start_date TEXT,
                  due_date TEXT,
                  is_all_day INTEGER NOT NULL DEFAULT 1,
                  time_zone TEXT DEFAULT 'Asia/Shanghai',
                  reminders_json TEXT NOT NULL DEFAULT '[]',
                  repeat_rule_json TEXT,
                  checklist_json TEXT NOT NULL DEFAULT '[]',
                  tags_json TEXT NOT NULL DEFAULT '[]',
                  attachments_json TEXT NOT NULL DEFAULT '[]',
                  sort_order INTEGER NOT NULL DEFAULT 0,
                  completed_at TEXT,
                  created_at TEXT NOT NULL,
                  updated_at TEXT NOT NULL
                );
                INSERT INTO tasks_new (id, list_id, section_id, parent_id, title, content, kind, status, priority, is_pinned, start_date, due_date, is_all_day, time_zone, reminders_json, repeat_rule_json, checklist_json, tags_json, attachments_json, sort_order, completed_at, created_at, updated_at)
                  SELECT id, CASE WHEN list_id='inbox' THEN NULL ELSE list_id END, section_id, parent_id, title, content, kind, status, priority, is_pinned, start_date, due_date, is_all_day, time_zone, reminders_json, repeat_rule_json, checklist_json, tags_json, attachments_json, sort_order, completed_at, created_at, updated_at FROM tasks;
                DROP TABLE tasks;
                ALTER TABLE tasks_new RENAME TO tasks;
                CREATE INDEX IF NOT EXISTS idx_tasks_list ON tasks(list_id);
                CREATE INDEX IF NOT EXISTS idx_tasks_status ON tasks(status);
                CREATE INDEX IF NOT EXISTS idx_tasks_due ON tasks(due_date);
                COMMIT;
                PRAGMA foreign_keys = ON;
                ",
            );
        }
        let _ = conn.execute("UPDATE tasks SET list_id = NULL WHERE list_id = 'inbox'", []);
        let _ = conn.execute("UPDATE sections SET list_id = NULL WHERE list_id = 'inbox'", []);
        let _ = conn.execute("DELETE FROM lists WHERE id = 'inbox' OR is_inbox = 1", []);

        // Idempotent column migrations on existing SQLite DBs (zero-loss upgrade to multi-user isolation!)
        for alter_sql in [
            "ALTER TABLE api_keys ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE api_keys ADD COLUMN role TEXT NOT NULL DEFAULT 'user'",
            "ALTER TABLE folders ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE lists ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE sections ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE tags ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE tasks ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE tasks ADD COLUMN quadrant TEXT",
            "ALTER TABLE filters ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE matrix_views ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE countdowns ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE sticky_notes ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE calendars ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE calendars ADD COLUMN calendar_type TEXT NOT NULL DEFAULT 'normal'",
            "ALTER TABLE calendars ADD COLUMN is_subscribed INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE calendars ADD COLUMN subscription_id TEXT",
            "ALTER TABLE calendar_events ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE calendar_subscriptions ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
            "ALTER TABLE calendar_subscriptions ADD COLUMN calendar_id TEXT REFERENCES calendars(id) ON DELETE CASCADE",
            "ALTER TABLE calendar_subscriptions ADD COLUMN preset_key TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE calendar_subscriptions ADD COLUMN synced_years TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE calendar_subscriptions ADD COLUMN event_count INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE calendar_subscriptions ADD COLUMN last_month_end_key TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE calendar_subscriptions ADD COLUMN last_jan1_cleanup_year INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE calendar_subscriptions ADD COLUMN last_error TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN user_id TEXT NOT NULL DEFAULT 'usr_admin'",
        ] {
            let _ = conn.execute(alter_sql, []);
        }

        // Backfill subscribed calendars to 'holiday' if calendar_type is empty or default 'normal'
        let _ = conn.execute(
            "UPDATE calendars SET calendar_type = 'holiday' WHERE is_subscribed = 1 AND (calendar_type IS NULL OR calendar_type = '' OR calendar_type = 'normal')",
            [],
        );

        // Normalize api_keys ownership: fixed unique admin has user_id='usr_admin' & role='admin';
        // any legacy non-master key gets its own distinct user_id so each key maps 1:1 to a user account.
        let _ = conn.execute(
            "UPDATE api_keys SET user_id = ?1, role = ?2 WHERE is_master = 1",
            params![ADMIN_USER_ID, ROLE_ADMIN],
        );
        let _ = conn.execute(
            "UPDATE api_keys SET user_id = 'usr_' || id, role = ?1 WHERE is_master = 0 AND user_id = ?2",
            params![ROLE_USER, ADMIN_USER_ID],
        );

        // Migrate legacy global settings table rows into user_settings under usr_admin (zero-loss)
        let _ = conn.execute(
            "INSERT OR IGNORE INTO user_settings (user_id, key, value, updated_at)
             SELECT ?1, key, value, updated_at FROM settings WHERE key != 'ai_config'",
            params![ADMIN_USER_ID],
        );

        // Migrate legacy tags table from global UNIQUE(name) to per-user UNIQUE(user_id, name)
        let tags_sql: String = conn
            .query_row(
                "SELECT COALESCE(sql, '') FROM sqlite_master WHERE type='table' AND name='tags'",
                [],
                |r| r.get(0),
            )
            .unwrap_or_default();
        if !tags_sql.is_empty() && !tags_sql.contains("UNIQUE(user_id, name)") {
            let _ = conn.execute_batch(
                "
                PRAGMA foreign_keys = OFF;
                BEGIN TRANSACTION;
                CREATE TABLE tags_new (
                  id TEXT PRIMARY KEY,
                  user_id TEXT NOT NULL DEFAULT 'usr_admin',
                  name TEXT NOT NULL,
                  parent_id TEXT REFERENCES tags_new(id) ON DELETE SET NULL,
                  color TEXT DEFAULT '#4772FA',
                  sort_order INTEGER NOT NULL DEFAULT 0,
                  created_at TEXT NOT NULL,
                  updated_at TEXT NOT NULL,
                  UNIQUE(user_id, name)
                );
                INSERT INTO tags_new (id, user_id, name, parent_id, color, sort_order, created_at, updated_at)
                  SELECT id, COALESCE(user_id, 'usr_admin'), name, parent_id, color, sort_order, created_at, updated_at FROM tags;
                DROP TABLE tags;
                ALTER TABLE tags_new RENAME TO tags;
                COMMIT;
                PRAGMA foreign_keys = ON;
                ",
            );
        }

        // Per-user indexes for snappy multi-user isolation queries
        let _ = conn.execute_batch(
            "
            CREATE UNIQUE INDEX IF NOT EXISTS idx_api_keys_user_id ON api_keys(user_id);
            CREATE INDEX IF NOT EXISTS idx_folders_user ON folders(user_id);
            CREATE INDEX IF NOT EXISTS idx_lists_user ON lists(user_id);
            CREATE INDEX IF NOT EXISTS idx_sections_user ON sections(user_id);
            CREATE INDEX IF NOT EXISTS idx_tags_user ON tags(user_id);
            CREATE INDEX IF NOT EXISTS idx_tasks_user ON tasks(user_id);
            CREATE INDEX IF NOT EXISTS idx_filters_user ON filters(user_id);
            CREATE INDEX IF NOT EXISTS idx_matrix_views_user ON matrix_views(user_id);
            CREATE INDEX IF NOT EXISTS idx_countdowns_user ON countdowns(user_id);
            CREATE INDEX IF NOT EXISTS idx_sticky_notes_user ON sticky_notes(user_id);
            CREATE INDEX IF NOT EXISTS idx_calendars_user ON calendars(user_id);
            CREATE INDEX IF NOT EXISTS idx_cal_events_user ON calendar_events(user_id);
            CREATE INDEX IF NOT EXISTS idx_cal_subs_user ON calendar_subscriptions(user_id);
            CREATE INDEX IF NOT EXISTS idx_activity_logs_user ON activity_logs(user_id);
            ",
        );

        // Ensure admin and every existing user account have their own default calendar, matrix view & preferences
        let _ = Self::ensure_user_workspace(&conn, ADMIN_USER_ID);
        let all_uids: Vec<String> = conn
            .prepare("SELECT user_id FROM api_keys")
            .and_then(|mut stmt| Ok(stmt.query_map([], |r| r.get::<_, String>(0))?.flatten().collect()))
            .unwrap_or_default();
        for uid in all_uids {
            let _ = Self::ensure_user_workspace(&conn, &uid);
        }
    }
}
