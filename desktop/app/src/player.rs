//! AnantPlayer on Windows: mpv in its own process, driven over its JSON IPC (port of `PlayerActivity.java`).
//!
//! Why a separate mpv process instead of a decoder inside the app? mpv already is a hardware-accelerated player
//! (D3D11 decoding, HLS/DASH, every subtitle format) with years of fixes; running it as a child process keeps a
//! crash in a decoder from taking the app down, and the IPC pipe (`\\.\pipe\…`, one JSON object per line) lets
//! Rust read the position for "Continue watching" and send commands (subtitles, seeking) like the Android player.
//! The on-screen controls are uosc, a modern mpv UI; its extra buttons (next episode, cast, download, servers)
//! send `script-message anantplay …`, which arrives here as a `client-message` event.

use crate::state::AppState;
use crate::store::now;
use anant_core::history;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::path::PathBuf;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::sync::mpsc;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Sub {
    pub url: String,
    pub label: String,
}

/// A part of the video to offer skipping (intro, recap, credits), in seconds; from TheIntroDB / AniSkip (skips.js).
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Skip {
    pub kind: String,
    pub start: f64,
    pub end: f64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PlayRequest {
    pub url: String,
    pub headers: BTreeMap<String, String>,
    pub title: String,
    /// "S1 E2" for an episode.
    pub episode: String,
    pub season: u32,
    pub episode_number: u32,
    pub site: String,
    pub site_url: String,
    /// The page the stream came from (reopened by "Servers" and for the next episode).
    pub page_url: String,
    pub image: String,
    /// Catalog id ("tt…", "kitsu:…") and type, for history, sync and skips.
    pub id: String,
    pub kind: String,
    pub subs: Vec<Sub>,
    pub skips: Vec<Skip>,
    /// Seconds to start at; negative = resume from history.
    pub start: f64,
    /// Live TV and sports: no resume, no history position.
    pub live: bool,
    /// From the IPTV tab: a failed start marks the channel dead.
    pub iptv: bool,
}

pub struct PlayerSession {
    pub req: PlayRequest,
    pub tx: mpsc::UnboundedSender<String>,
    pub pid: u32,
    pub pos: f64,
    pub dur: f64,
    pub started: bool,
}

/// The mpv we ship (`resources/mpv/mpv.exe`, with uosc in `portable_config`), else one on PATH.
fn mpv_path(app: &AppHandle) -> PathBuf {
    if let Ok(dir) = app.path().resource_dir() {
        for p in [dir.join("mpv").join("mpv.exe"), dir.join("mpv").join("mpv")] {
            if p.exists() {
                return p;
            }
        }
    }
    PathBuf::from(if cfg!(windows) { "mpv.exe" } else { "mpv" })
}

fn pipe_name() -> String {
    let id = std::process::id();
    if cfg!(windows) {
        format!(r"\\.\pipe\anantplay-mpv-{id}")
    } else {
        std::env::temp_dir().join(format!("anantplay-mpv-{id}.sock")).to_string_lossy().into_owned()
    }
}

fn args(state: &AppState, req: &PlayRequest, start: f64, pipe: &str) -> Vec<String> {
    let mut a = vec![
        format!("--input-ipc-server={pipe}"),
        "--force-window=immediate".into(),
        "--idle=no".into(),
        "--keep-open=no".into(),
        "--hwdec=auto-safe".into(),
        "--profile=fast".into(),
        "--cache=yes".into(),
        "--demuxer-max-bytes=150MiB".into(),
        "--save-position-on-quit=no".into(),
        format!("--title=LetsPlayer · {}", if req.title.is_empty() { "Let's Play" } else { &req.title }),
        format!("--force-media-title={}{}", req.title, if req.episode.is_empty() { String::new() } else { format!(" · {}", req.episode) }),
        format!("--speed={}", state.store.get("speed").and_then(|v| v.as_f64()).unwrap_or(1.0)),
    ];
    a.push(format!("--log-file={}", state.store.dir.join("mpv.log").display()));
    if state.store.bool("fullscreen", true) {
        a.push("--fs".into());
    }
    if start > 0.0 {
        a.push(format!("--start={start:.0}"));
    }
    if let Some(lang) = state.store.get("subLang").and_then(|v| v.as_str().map(str::to_string)) {
        a.push(format!("--slang={lang}"));
    }
    // the page's headers: many stream servers refuse a request without the page's Referer / Origin
    let mut extra = Vec::new();
    for (k, v) in &req.headers {
        match k.to_ascii_lowercase().as_str() {
            "referer" => a.push(format!("--referrer={v}")),
            "user-agent" => a.push(format!("--user-agent={v}")),
            "origin" | "cookie" | "authorization" => extra.push(format!("{k}: {}", v.replace(',', "\\,"))),
            _ => {}
        }
    }
    if !req.headers.keys().any(|k| k.eq_ignore_ascii_case("user-agent")) {
        a.push(format!("--user-agent={}", crate::net::USER_AGENT));
    }
    if !extra.is_empty() {
        a.push(format!("--http-header-fields={}", extra.join(",")));
    }
    let port = state.warp();
    if port > 0 {
        a.push(format!("--http-proxy=http://127.0.0.1:{port}"));
    }
    for s in &req.subs {
        a.push(format!("--sub-file={}", s.url));
    }
    a.push("--".into());
    a.push(req.url.clone());
    a
}

/// Plays a stream in AnantPlayer; a player already open is replaced.
pub fn play(app: &AppHandle, mut req: PlayRequest) -> Result<(), String> {
    let state = app.state::<AppState>();
    stop(&state);
    let mut hist = state.store.history();
    let start = if req.start >= 0.0 { req.start } else if req.live { 0.0 } else { history::resume_at(&hist, &req.title, &req.episode) };
    if !req.live && !req.title.is_empty() {
        history::upsert(
            &mut hist,
            history::Entry {
                title: req.title.clone(),
                site: req.site.clone(),
                site_url: req.site_url.clone(),
                url: req.page_url.clone(),
                image: req.image.clone(),
                episode: req.episode.clone(),
                time: now(),
                id: req.id.clone(),
                kind: req.kind.clone(),
                stream: if req.page_url.is_empty() { req.url.clone() } else { String::new() },
                ..Default::default()
            },
        );
        state.store.save_history(&hist);
    }
    if req.title.is_empty() {
        req.title = anant_core::util::host_of(&req.url);
    }
    let pipe = pipe_name();
    let mpv = mpv_path(app);
    log::info!("play {} with {} (start {start:.0}s)", req.url, mpv.display());
    let mut cmd = tokio::process::Command::new(&mpv);
    cmd.args(args(&state, &req, start, &pipe)).kill_on_drop(true);
    #[cfg(windows)]
    {
        // no console window behind mpv
        cmd.creation_flags(0x0800_0000);
    }
    let mut child = cmd.spawn().map_err(|e| format!("Could not start the player (mpv): {e}"))?;
    let pid = child.id().unwrap_or(0);
    let (tx, rx) = mpsc::unbounded_channel::<String>();
    *state.player.lock() = Some(PlayerSession { req: req.clone(), tx, pid, pos: start, dur: 0.0, started: false });
    let _ = app.emit("player", json!({"state": "open", "title": req.title, "episode": req.episode}));
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let ipc = ipc_loop(handle.clone(), pipe, rx);
        tokio::select! {
            _ = child.wait() => {}
            _ = ipc => { let _ = child.wait().await; }
        }
        closed(&handle, pid);
    });
    Ok(())
}

/// Stops the player that is open, if any (its process ends; `closed` saves the position).
pub fn stop(state: &AppState) {
    if let Some(p) = state.player.lock().as_ref() {
        let _ = p.tx.send(json!({"command": ["quit"]}).to_string());
    }
}

/// Sends a raw mpv command (`["sub-add", url]`, `["seek", 10]` …) to the open player.
pub fn command(state: &AppState, args: Value) -> bool {
    match state.player.lock().as_ref() {
        Some(p) => p.tx.send(json!({ "command": args }).to_string()).is_ok(),
        None => false,
    }
}

#[cfg(windows)]
async fn connect(pipe: &str) -> Option<(Box<dyn tokio::io::AsyncRead + Unpin + Send>, Box<dyn tokio::io::AsyncWrite + Unpin + Send>)> {
    use tokio::net::windows::named_pipe::ClientOptions;
    for _ in 0..100 {
        if let Ok(c) = ClientOptions::new().open(pipe) {
            let (r, w) = tokio::io::split(c);
            return Some((Box::new(r), Box::new(w)));
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    None
}

#[cfg(not(windows))]
async fn connect(pipe: &str) -> Option<(Box<dyn tokio::io::AsyncRead + Unpin + Send>, Box<dyn tokio::io::AsyncWrite + Unpin + Send>)> {
    for _ in 0..100 {
        if let Ok(c) = tokio::net::UnixStream::connect(pipe).await {
            let (r, w) = c.into_split();
            return Some((Box::new(r), Box::new(w)));
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    None
}

async fn ipc_loop(app: AppHandle, pipe: String, mut rx: mpsc::UnboundedReceiver<String>) {
    let Some((r, mut w)) = connect(&pipe).await else {
        log::warn!("mpv IPC did not come up on {pipe}");
        return;
    };
    for (i, p) in ["time-pos", "duration", "pause", "eof-reached"].iter().enumerate() {
        let _ = w.write_all(format!("{}\n", json!({"command": ["observe_property", i + 1, p]})).as_bytes()).await;
    }
    let mut lines = BufReader::new(r).lines();
    let mut last_save = std::time::Instant::now();
    let mut offered: Option<usize> = None;
    loop {
        tokio::select! {
            out = rx.recv() => match out {
                Some(line) => { if w.write_all(format!("{line}\n").as_bytes()).await.is_err() { break; } }
                None => break,
            },
            line = lines.next_line() => {
                let Ok(Some(line)) = line else { break };
                let Ok(ev) = serde_json::from_str::<Value>(&line) else { continue };
                let state = app.state::<AppState>();
                match ev["event"].as_str() {
                    Some("property-change") => {
                        let mut skip_cmd = None;
                        if let Some(p) = state.player.lock().as_mut() {
                            match ev["name"].as_str() {
                                Some("time-pos") => if let Some(t) = ev["data"].as_f64() {
                                    p.pos = t;
                                    p.started = true;
                                    // offer to skip an intro / recap / credits while inside it
                                    let inside = p.req.skips.iter().position(|s| t >= s.start && t < s.end - 1.0);
                                    if inside != offered {
                                        offered = inside;
                                        if let Some(i) = inside {
                                            let s = &p.req.skips[i];
                                            skip_cmd = Some((s.kind.clone(), s.end));
                                        }
                                    }
                                },
                                Some("duration") => if let Some(d) = ev["data"].as_f64() { p.dur = d; },
                                _ => {}
                            }
                        }
                        if let Some((kind, end)) = skip_cmd {
                            if state.store.bool("autoSkip", false) {
                                let _ = w.write_all(format!("{}\n", json!({"command": ["seek", end, "absolute"]})).as_bytes()).await;
                            } else {
                                let _ = w.write_all(format!("{}\n", json!({"command": ["keybind", "s", format!("seek {end} absolute")]})).as_bytes()).await;
                                let _ = w.write_all(format!("{}\n", json!({"command": ["show-text", format!("Skip {kind}: press S"), 5000]})).as_bytes()).await;
                            }
                        }
                        if last_save.elapsed().as_secs() >= 10 { save_position(&state); last_save = std::time::Instant::now(); }
                    }
                    Some("client-message") => {
                        // uosc buttons: script-message anantplay <action>
                        let args: Vec<String> = ev["args"].as_array().map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect()).unwrap_or_default();
                        if args.first().map(String::as_str) == Some("anantplay") {
                            if let Some(action) = args.get(1) { player_action(&app, action); }
                        }
                    }
                    _ => {}
                }
            }
        }
    }
}

/// A button on the player: what the Android player's row of buttons does.
fn player_action(app: &AppHandle, action: &str) {
    let state = app.state::<AppState>();
    let req = state.player.lock().as_ref().map(|p| (p.req.clone(), p.pos));
    let Some((req, pos)) = req else { return };
    match action {
        // back to the site's page to pick another server, quality or episode there
        "servers" | "back" => {
            stop(&state);
            crate::browser::restore(app);
        }
        "next" | "prev" => {
            stop(&state);
            let _ = app.emit("player-episode", json!({"dir": action, "req": req}));
            if req.id.is_empty() {
                crate::browser::restore(app);
                crate::browser::click_episode(app, action == "next");
            }
        }
        "cast" => {
            let _ = app.emit("player-cast", json!({"req": req, "pos": pos}));
            focus_main(app);
        }
        "download" => {
            let _ = app.emit("player-download", json!({"req": req}));
            let _ = command(&state, json!(["show-text", "Download started: see Downloads in Let's Play", 4000]));
        }
        "subtitles" => {
            let _ = app.emit("player-subtitles", json!({"req": req}));
        }
        _ => {}
    }
}

pub fn focus_main(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn save_position(state: &AppState) {
    let Some((title, pos, dur, live)) = state.player.lock().as_ref().map(|p| (p.req.title.clone(), p.pos, p.dur, p.req.live)) else { return };
    if live || title.is_empty() || dur <= 0.0 {
        return;
    }
    let mut hist = state.store.history();
    history::record_position(&mut hist, &title, pos, dur, now());
    state.store.save_history(&hist);
}

fn closed(app: &AppHandle, pid: u32) {
    let state = app.state::<AppState>();
    save_position(&state);
    let session = {
        let mut p = state.player.lock();
        if p.as_ref().map(|s| s.pid) != Some(pid) {
            return; // a newer player replaced this one
        }
        p.take()
    };
    let Some(s) = session else { return };
    if s.req.iptv {
        crate::sources::iptv_mark(state.clone(), s.req.url.clone(), s.started);
    }
    let progress = if s.dur > 0.0 { s.pos / s.dur } else { 0.0 };
    let _ = app.emit(
        "player",
        json!({"state": "closed", "started": s.started, "progress": progress, "pos": s.pos, "dur": s.dur, "req": s.req}),
    );
    if !s.started && !s.req.page_url.is_empty() {
        // the stream did not open (expired address, refused): forget it so the page's next one is tried
        state.sniffer.lock().drop_stream(&s.req.url);
    }
    crate::browser::restore(app);
}

// ---- commands for the UI ----

#[tauri::command]
pub async fn play_stream(app: AppHandle, req: PlayRequest) -> Result<(), String> {
    play(&app, req)
}

#[tauri::command]
pub fn player_command(state: State<'_, AppState>, args: Value) -> bool {
    command(&state, args)
}

#[tauri::command]
pub fn player_stop(state: State<'_, AppState>) {
    stop(&state);
}

#[tauri::command]
pub fn history_list(state: State<'_, AppState>) -> Vec<history::Entry> {
    state.store.history()
}

#[tauri::command]
pub fn history_remove(state: State<'_, AppState>, title: String) {
    let key = history::same(&title);
    let mut h = state.store.history();
    h.retain(|e| history::same(&e.title) != key);
    state.store.save_history(&h);
}

#[tauri::command]
pub fn history_clear(state: State<'_, AppState>) {
    state.store.save_history(&[]);
}
