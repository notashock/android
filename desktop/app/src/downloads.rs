//! Downloads movies and episodes (HLS and DASH) as seekable MP4 files (port of `Downloads.java`).
//!
//! The Android app has its own HLS/DASH downloader and MP4 muxer (1,600 lines). On Windows the bundled ffmpeg does
//! the same job in one process: it reads the playlist with the page's headers, fetches every segment and remuxes
//! them without re-encoding (`-c copy`), with the index at the front (`+faststart`) so the file seeks at once.

use crate::state::AppState;
use crate::store::{now, read_json, write_atomic};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::PathBuf;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::io::{AsyncBufReadExt, BufReader};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Download {
    pub id: String,
    pub title: String,
    pub episode: String,
    pub image: String,
    pub url: String,
    pub headers: BTreeMap<String, String>,
    pub file: String,
    /// queued, running, done, failed, cancelled
    pub status: String,
    pub progress: f64,
    pub bytes: u64,
    pub error: String,
    pub time: u64,
    #[serde(skip)]
    pub pid: u32,
}

fn list_file(s: &AppState) -> PathBuf {
    s.store.dir.join("downloads.json")
}

pub fn load(s: &AppState) {
    let mut l: Vec<Download> = read_json(&list_file(s)).and_then(|v| serde_json::from_value(v).ok()).unwrap_or_default();
    for d in &mut l {
        if d.status == "running" || d.status == "queued" {
            d.status = "failed".into();
            d.error = "Stopped when Let's Play closed".into();
        }
    }
    *s.downloads.lock() = l;
}

fn save(app: &AppHandle) {
    let s = app.state::<AppState>();
    let l = s.downloads.lock().clone();
    write_atomic(&list_file(&s), serde_json::to_string(&l).unwrap_or_default().as_bytes());
    let _ = app.emit("downloads", &l);
}

fn folder(s: &AppState) -> PathBuf {
    let custom = s.store.str("downloadDir");
    let dir = if !custom.is_empty() { PathBuf::from(custom) } else { dirs::video_dir().unwrap_or_else(|| s.store.dir.clone()).join("LetsPlay") };
    let _ = std::fs::create_dir_all(&dir);
    dir
}

fn ffmpeg(app: &AppHandle) -> PathBuf {
    if let Ok(dir) = app.path().resource_dir() {
        let p = dir.join("ffmpeg").join("ffmpeg.exe");
        if p.exists() {
            return p;
        }
    }
    PathBuf::from(if cfg!(windows) { "ffmpeg.exe" } else { "ffmpeg" })
}

fn safe_name(s: &str) -> String {
    let n: String = s.chars().map(|c| if r#"<>:"/\|?*"#.contains(c) || c.is_control() { ' ' } else { c }).collect();
    let n = n.split_whitespace().collect::<Vec<_>>().join(" ");
    if n.is_empty() { "video".into() } else { n.chars().take(120).collect() }
}

fn update(app: &AppHandle, id: &str, f: impl FnOnce(&mut Download)) {
    let s = app.state::<AppState>();
    let mut l = s.downloads.lock();
    if let Some(d) = l.iter_mut().find(|d| d.id == id) {
        f(d);
    }
}

fn hms(t: &str) -> Option<f64> {
    let p: Vec<f64> = t.trim().split(':').filter_map(|x| x.parse().ok()).collect();
    (p.len() == 3).then(|| p[0] * 3600.0 + p[1] * 60.0 + p[2])
}

#[tauri::command]
pub async fn download_start(app: AppHandle, title: String, episode: String, image: String, url: String, audio: Option<Vec<String>>, headers: BTreeMap<String, String>) -> Result<String, String> {
    let s = app.state::<AppState>();
    let name = safe_name(&if episode.is_empty() { title.clone() } else { format!("{title} {episode}") });
    let dir = folder(&s);
    let mut file = dir.join(format!("{name}.mp4"));
    let mut n = 2;
    while file.exists() {
        file = dir.join(format!("{name} ({n}).mp4"));
        n += 1;
    }
    let id = format!("{}-{}", now(), s.downloads.lock().len());
    let d = Download { id: id.clone(), title, episode, image, url: url.clone(), headers: headers.clone(), file: file.to_string_lossy().into(), status: "running".into(), time: now(), ..Default::default() };
    s.downloads.lock().insert(0, d);
    save(&app);

    let mut cmd = tokio::process::Command::new(ffmpeg(&app));
    let mut hdr = String::new();
    let mut ua = crate::net::USER_AGENT.to_string();
    for (k, v) in &headers {
        if k.eq_ignore_ascii_case("user-agent") {
            ua = v.clone();
        } else {
            hdr.push_str(&format!("{k}: {v}\r\n"));
        }
    }
    cmd.args(["-hide_banner", "-nostdin", "-y", "-loglevel", "info", "-progress", "pipe:1", "-nostats"]);
    let port = s.warp();
    let audio = audio.unwrap_or_default();
    for input in std::iter::once(&url).chain(&audio) {
        cmd.args(["-user_agent", &ua]);
        if !hdr.is_empty() {
            cmd.args(["-headers", &hdr]);
        }
        if port > 0 {
            cmd.args(["-http_proxy", &format!("http://127.0.0.1:{port}")]);
        }
        cmd.args(["-i", input]);
    }
    cmd.args(["-map", "0:v:0?", "-map", "0:a?"]);
    for n in 1..=audio.len() {
        cmd.args(["-map", &format!("{n}:a?")]);
    }
    cmd.args(["-c", "copy", "-bsf:a", "aac_adtstoasc", "-movflags", "+faststart"]);
    cmd.arg(&file);
    cmd.stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(true);
    #[cfg(windows)]
    cmd.creation_flags(0x0800_0000);
    let mut child = cmd.spawn().map_err(|e| format!("Could not start ffmpeg: {e}"))?;
    let pid = child.id().unwrap_or(0);
    update(&app, &id, |d| d.pid = pid);
    let stdout = child.stdout.take().unwrap();
    let stderr = child.stderr.take().unwrap();
    let app2 = app.clone();
    let id2 = id.clone();
    tauri::async_runtime::spawn(async move {
        let dur = std::sync::Arc::new(parking_lot::Mutex::new(0.0f64));
        let last_err = std::sync::Arc::new(parking_lot::Mutex::new(String::new()));
        let (d2, e2) = (dur.clone(), last_err.clone());
        // stderr: "Duration: 01:42:10.04" once, and error lines
        let err_task = tauri::async_runtime::spawn(async move {
            let mut lines = BufReader::new(stderr).lines();
            while let Ok(Some(l)) = lines.next_line().await {
                if let Some(i) = l.find("Duration: ") {
                    if let Some(t) = l[i + 10..].split(',').next().and_then(hms) {
                        *d2.lock() = t;
                    }
                }
                if l.contains("rror") || l.contains("403") || l.contains("404") {
                    *e2.lock() = l.trim().to_string();
                }
            }
        });
        let mut lines = BufReader::new(stdout).lines();
        let mut last_emit = std::time::Instant::now();
        while let Ok(Some(l)) = lines.next_line().await {
            if let Some(v) = l.strip_prefix("out_time_us=").or_else(|| l.strip_prefix("out_time_ms=")) {
                let secs = v.trim().parse::<f64>().unwrap_or(0.0) / 1_000_000.0;
                let total = *dur.lock();
                update(&app2, &id2, |d| d.progress = if total > 0.0 { (secs / total).clamp(0.0, 0.999) } else { 0.0 });
            } else if let Some(v) = l.strip_prefix("total_size=") {
                update(&app2, &id2, |d| d.bytes = v.trim().parse().unwrap_or(d.bytes));
            }
            if last_emit.elapsed().as_millis() > 800 {
                last_emit = std::time::Instant::now();
                save(&app2);
            }
        }
        let status = child.wait().await;
        let _ = err_task.await;
        let ok = status.map(|s| s.success()).unwrap_or(false);
        let err = last_err.lock().clone();
        update(&app2, &id2, |d| {
            if d.status == "cancelled" {
                let _ = std::fs::remove_file(&d.file);
            } else if ok {
                d.status = "done".into();
                d.progress = 1.0;
            } else {
                d.status = "failed".into();
                d.error = if err.is_empty() { "The server stopped sending the video".into() } else { err };
                let _ = std::fs::remove_file(&d.file);
            }
        });
        save(&app2);
    });
    Ok(id)
}

#[tauri::command]
pub fn downloads_list(state: State<'_, AppState>) -> Vec<Download> {
    state.downloads.lock().clone()
}

#[tauri::command]
pub fn download_cancel(app: AppHandle, id: String) {
    let pid = {
        let s = app.state::<AppState>();
        let mut l = s.downloads.lock();
        l.iter_mut().find(|d| d.id == id).map(|d| {
            d.status = "cancelled".into();
            d.pid
        })
    };
    if let Some(pid) = pid.filter(|p| *p > 0) {
        kill(pid);
    }
    save(&app);
}

#[tauri::command]
pub fn download_remove(app: AppHandle, id: String, delete_file: bool) {
    {
        let s = app.state::<AppState>();
        let mut l = s.downloads.lock();
        if let Some(d) = l.iter().find(|d| d.id == id) {
            if delete_file {
                let _ = std::fs::remove_file(&d.file);
            }
        }
        l.retain(|d| d.id != id);
    }
    save(&app);
}

/// Plays a finished download in AnantPlayer, resuming like any other title.
#[tauri::command]
pub async fn download_play(app: AppHandle, id: String) -> Result<(), String> {
    let d = app.state::<AppState>().downloads.lock().iter().find(|d| d.id == id).cloned().ok_or("Gone")?;
    crate::player::play(&app, crate::player::PlayRequest { url: d.file, title: d.title, episode: d.episode, image: d.image, start: -1.0, ..Default::default() })
}

#[tauri::command]
pub fn downloads_folder(state: State<'_, AppState>) -> String {
    folder(&state).to_string_lossy().into()
}

/// Ends every running download (the app is closing for an update; the list shows them as stopped next time).
pub fn stop_all(s: &AppState) {
    let pids: Vec<u32> = s.downloads.lock().iter().filter(|d| d.status == "running" && d.pid > 0).map(|d| d.pid).collect();
    pids.into_iter().for_each(kill);
}

pub fn kill(pid: u32) {
    #[cfg(windows)]
    {
        let mut c = std::process::Command::new("taskkill");
        c.args(["/PID", &pid.to_string(), "/T", "/F"]);
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000);
        let _ = c.status();
    }
    #[cfg(not(windows))]
    {
        let _ = std::process::Command::new("kill").arg(pid.to_string()).status();
    }
}
