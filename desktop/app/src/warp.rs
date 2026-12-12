//! Optional in-app Cloudflare WARP for blocked sites (port of `Warp.java`).
//!
//! The Go helper in `warp/` runs a userspace WireGuard tunnel and serves it as a local HTTP proxy; it already builds
//! for Windows (`warp/goversion_windows.go`). We start `warp.exe <stateDir>`, wait for `READY <port>`, and point the
//! site window, mpv, ffmpeg and our own HTTP client at `127.0.0.1:<port>`. No VPN driver, no admin rights.

use crate::state::AppState;
use serde_json::json;
use std::path::PathBuf;
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::{AsyncBufReadExt, BufReader};

fn helper(app: &AppHandle) -> PathBuf {
    if let Ok(dir) = app.path().resource_dir() {
        let p = dir.join("warp").join("warp.exe");
        if p.exists() {
            return p;
        }
    }
    PathBuf::from(if cfg!(windows) { "warp.exe" } else { "warp" })
}

pub async fn start(app: &AppHandle) -> Result<u16, String> {
    let state = app.state::<AppState>();
    stop(&state);
    let dir = state.store.dir.join("warp");
    let _ = std::fs::create_dir_all(&dir);
    let mut cmd = tokio::process::Command::new(helper(app));
    cmd.arg(&dir).env("WARP_DNS", state.store.str("warpDns")).stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::null()).kill_on_drop(true);
    #[cfg(windows)]
    cmd.creation_flags(0x0800_0000);
    let mut child = cmd.spawn().map_err(|e| format!("Could not start WARP: {e}"))?;
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    let line = tokio::time::timeout(std::time::Duration::from_secs(45), lines.next_line()).await.map_err(|_| "WARP did not connect in time".to_string())?.map_err(|e| e.to_string())?.unwrap_or_default();
    if let Some(p) = line.strip_prefix("READY ") {
        let port: u16 = p.trim().parse().map_err(|_| "WARP gave no port")?;
        // stdin stays open: the helper ends when it closes, i.e. when AnantPlay ends
        *state.warp_child.lock() = Some(child);
        state.set_warp(port);
        let _ = app.emit("warp", json!({"on": true, "port": port}));
        Ok(port)
    } else {
        Err(line.strip_prefix("FAIL ").unwrap_or("WARP could not connect").to_string())
    }
}

pub fn stop(state: &AppState) {
    if let Some(mut c) = state.warp_child.lock().take() {
        let _ = c.start_kill();
    }
    state.set_warp(0);
}

#[tauri::command]
pub async fn warp_set(app: AppHandle, on: bool) -> Result<u16, String> {
    let state = app.state::<AppState>();
    state.store.set("warp", json!(on));
    if on {
        start(&app).await
    } else {
        stop(&state);
        let _ = app.emit("warp", json!({"on": false}));
        Ok(0)
    }
}

#[tauri::command]
pub fn warp_status(app: AppHandle) -> u16 {
    app.state::<AppState>().warp()
}
