use std::env;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug)]
pub struct Config {
    pub host: String,
    pub port: u16,
    pub env_api_key: String,
    pub db_path: PathBuf,
}

impl Config {
    pub fn load() -> Self {
        load_dotenv();
        let host = env::var("HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
        let port = env::var("PORT")
            .ok()
            .and_then(|v| v.parse().ok())
            .unwrap_or(3721);
        let env_api_key = env::var("LAPLACE_API_KEY").unwrap_or_default().trim().to_string();
        let data_dir = PathBuf::from(env::var("DATA_DIR").unwrap_or_else(|_| "./data".to_string()));
        let uploads_dir = data_dir.join("uploads");
        let _ = fs::create_dir_all(&data_dir);
        let _ = fs::create_dir_all(&uploads_dir);
        let db_path = data_dir.join("laplace-list.sqlite");

        Self {
            host,
            port,
            env_api_key,
            db_path,
        }
    }
}

fn load_dotenv() {
    let p = Path::new(".env");
    let Ok(content) = fs::read_to_string(p) else { return };
    for raw in content.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim();
            let val = v.trim().trim_matches('"').trim_matches('\'');
            if env::var(key).is_err() {
                env::set_var(key, val);
            }
        }
    }
}
