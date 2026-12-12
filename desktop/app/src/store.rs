//! Everything AnantPlay keeps on disk, in `%LOCALAPPDATA%\AnantPlay` on Windows: settings (`prefs.json`, the
//! SharedPreferences of the Android app), history, downloaded source lists and caches.

use parking_lot::Mutex;
use serde_json::{Map, Value};
use std::fs;
use std::path::{Path, PathBuf};

pub struct Store {
    pub dir: PathBuf,
    prefs: Mutex<Map<String, Value>>,
}

impl Store {
    pub fn open(dir: PathBuf) -> Self {
        let _ = fs::create_dir_all(dir.join("cache"));
        let _ = fs::create_dir_all(dir.join("sources"));
        let prefs = read_json(&dir.join("prefs.json")).and_then(|v| v.as_object().cloned()).unwrap_or_default();
        Store { dir, prefs: Mutex::new(prefs) }
    }

    pub fn all(&self) -> Map<String, Value> {
        self.prefs.lock().clone()
    }

    pub fn get(&self, key: &str) -> Option<Value> {
        self.prefs.lock().get(key).cloned()
    }

    pub fn bool(&self, key: &str, default: bool) -> bool {
        self.get(key).and_then(|v| v.as_bool()).unwrap_or(default)
    }

    pub fn str(&self, key: &str) -> String {
        self.get(key).and_then(|v| v.as_str().map(str::to_string)).unwrap_or_default()
    }

    /// Typed read of a pref stored as JSON (lists, objects).
    pub fn typed<T: serde::de::DeserializeOwned + Default>(&self, key: &str) -> T {
        self.get(key).and_then(|v| serde_json::from_value(v).ok()).unwrap_or_default()
    }

    pub fn set(&self, key: &str, value: Value) {
        let snapshot = {
            let mut p = self.prefs.lock();
            if value.is_null() {
                p.remove(key);
            } else {
                p.insert(key.to_string(), value);
            }
            p.clone()
        };
        write_atomic(&self.dir.join("prefs.json"), serde_json::to_string_pretty(&snapshot).unwrap_or_default().as_bytes());
    }

    pub fn set_typed<T: serde::Serialize>(&self, key: &str, value: &T) {
        self.set(key, serde_json::to_value(value).unwrap_or(Value::Null));
    }

    /// A file in a sub-folder named by a hash of its address (like `src-<hash>` on Android).
    pub fn file_for(&self, folder: &str, url: &str, ext: &str) -> PathBuf {
        let h = sha1_smol::Sha1::from(url).digest().to_string();
        self.dir.join(folder).join(format!("{}{}", &h[..16], ext))
    }

    pub fn read(&self, path: &Path) -> String {
        fs::read_to_string(path).unwrap_or_default()
    }

    pub fn history(&self) -> Vec<anant_core::history::Entry> {
        read_json(&self.dir.join("history.json")).and_then(|v| serde_json::from_value(v).ok()).unwrap_or_default()
    }

    pub fn save_history(&self, list: &[anant_core::history::Entry]) {
        write_atomic(&self.dir.join("history.json"), serde_json::to_string(list).unwrap_or_default().as_bytes());
    }
}

pub fn read_json(path: &Path) -> Option<Value> {
    serde_json::from_str(&fs::read_to_string(path).ok()?).ok()
}

/// Writes to a temporary file and renames it over the old one, so a crash never leaves half a file.
pub fn write_atomic(path: &Path, bytes: &[u8]) {
    if let Some(dir) = path.parent() {
        let _ = fs::create_dir_all(dir);
    }
    let tmp = path.with_extension("tmp");
    if fs::write(&tmp, bytes).is_ok() {
        let _ = fs::rename(&tmp, path);
    }
}

/// Seconds since a file was last written; `u64::MAX` when it does not exist.
pub fn age_secs(path: &Path) -> u64 {
    fs::metadata(path)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.elapsed().ok())
        .map(|d| d.as_secs())
        .unwrap_or(u64::MAX)
}

pub fn now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}
