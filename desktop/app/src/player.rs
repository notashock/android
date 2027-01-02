//! AnantPlayer on Windows: mpv in its own process, driven over its JSON IPC (port of `PlayerActivity.java`).
//!
//! Why a separate mpv process instead of a decoder inside the app? mpv already is a hardware-accelerated player
//! (D3D11 decoding, HLS/DASH, every subtitle format) with years of fixes; running it as a child process keeps a
//! crash in a decoder from taking the app down, and the IPC pipe (`\\.\pipe\…`, one JSON object per line) lets
//! Rust read the position for "Continue watching" and send commands (subtitles, seeking) like the Android player.
//! The on-screen controls are our own (`player/anantplayer.lua`); their extra buttons (next episode, cast, download, servers)
//! send `script-message anantplay …`, which arrives here as a `client-message` event.
//!
//! mpv is kept open when a stream breaks: [`climb`] then goes up the ladder of `anant_core::engine::Recovery` (the same
//! address, a fresh one from the page, another site) and loads the result into the same window at the same second.

use crate::finder::{self, Entry, Found};
use std::collections::VecDeque;
use crate::state::{AppState, SiteContext};
use crate::store::{now, Store};
use crate::{browser, race, ranking};
use anant_core::engine::{dead, Recovery, Step, Trouble, Verdict, PROVEN, SPARE_AFTER};
use anant_core::history;
use anant_core::ranking::Outcome;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::path::PathBuf;
use std::time::{Duration, Instant};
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
    pub dash: bool,
    /// The sound, when it is a stream of its own (`probe::whole`).
    pub audio: Vec<String>,
    /// The site's key in the ranking ("" = not a catalog title on a site), and how long it took to bring this stream.
    pub key: String,
    pub found_ms: u64,
    /// The audio language it was looked for in and counts as in, also when its tracks do not say so.
    pub spoken: String,
}

impl PlayRequest {
    /// The site's page this came from, as the site window opens it.
    pub fn context(&self) -> SiteContext {
        SiteContext {
            site: self.site.clone(),
            site_url: self.site_url.clone(),
            title: self.title.clone(),
            id: self.id.clone(),
            kind: self.kind.clone(),
            image: self.image.clone(),
            season: self.season,
            episode: self.episode_number,
            key: self.key.clone(),
            ..Default::default()
        }
    }
}

pub struct PlayerSession {
    pub req: PlayRequest,
    pub tx: mpsc::UnboundedSender<String>,
    pub pid: u32,
    pub pos: f64,
    pub dur: f64,
    pub started: bool,
    pub paused: bool,
    /// What to try next when it stops, and whether that is going on right now.
    ladder: Recovery,
    recovering: bool,
    /// Seconds played: from this site, and without trouble; seconds without a picture.
    played: u64,
    calm: u64,
    stuck: u64,
    /// Bytes that came in since the picture stands still, and how many come in a second.
    came: u64,
    speed: u64,
    last_pos: f64,
    proven: bool,
    /// The audio languages of this stream were counted for its site.
    counted: bool,
    /// What happens to the site's page when the player closes.
    after: After,
    hunt: Hunt,
}

/// Looking for the title in another audio language, on other sites, while it plays on.
#[derive(Default)]
struct Hunt {
    /// The language looked for right now.
    code: String,
    task: Option<tauri::async_runtime::JoinHandle<()>>,
    /// What the pill over the film says: the language's name, how many sites were begun and how many there are, and the
    /// sites being looked at, each with how far it is.
    name: String,
    began: usize,
    all: usize,
    open: Vec<(String, String, race::Stage)>,
    /// Looked for once already: not again by itself.
    done: bool,
    /// What played before the film moved for its language.
    before: Option<Box<PlayRequest>>,
}

impl Hunt {
    fn stop(&mut self) {
        self.code.clear();
        self.open.clear();
        if let Some(t) = self.task.take() {
            t.abort();
        }
    }
}

impl Drop for Hunt {
    fn drop(&mut self) {
        self.stop();
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum After {
    /// Back to AnantPlay, and the site's page closes.
    Normal,
    /// The site's page was asked for.
    Page,
    /// No site could play the title: the app says so and offers what is left.
    Failed,
    /// Nothing could play a stream of a page you opened yourself: that page's own player may.
    OwnPlayer,
    /// Something else opens already (the next episode).
    Nothing,
}

/// The mpv we ship (`resources/mpv/mpv.exe`, with our bar in `portable_config`), else one on PATH.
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
        "--idle=yes".into(), // stays open while another stream is looked for
        "--keep-open=no".into(),
        "--hwdec=auto-safe".into(),
        "--profile=fast".into(),
        "--cache=yes".into(),
        format!("--cache-secs={AHEAD_SECS}"),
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
    for name in ["sub-scale", "sub-pos"] {
        if let Some(v) = state.store.get(name).and_then(|v| v.as_f64()) {
            a.push(format!("--{name}={v:.2}"));
        }
    }
    let audio = state.store.str("audioLang");
    if !audio.is_empty() {
        a.push(format!("--alang={}", anant_core::lang::tags(&audio).join(",")));
    }
    a.extend(cache_args(&state.store));
    let h = Headers::of(req);
    a.push(format!("--user-agent={}", h.agent));
    if !h.referrer.is_empty() {
        a.push(format!("--referrer={}", h.referrer));
    }
    if !h.others.is_empty() {
        a.push(format!("--http-header-fields={}", h.others.iter().map(|f| f.replace(',', "\\,")).collect::<Vec<_>>().join(",")));
    }
    let port = state.warp();
    if port > 0 {
        a.push(format!("--http-proxy=http://127.0.0.1:{port}"));
    }
    for s in &req.subs {
        a.push(format!("--sub-file={}", s.url));
    }
    if !req.audio.is_empty() {
        a.push(format!("--demuxer-lavf-o=protocol_whitelist=[{JOINED_MAY}]"));
    }
    a.push("--".into());
    a.push(source(state, req));
    a
}

/// What a playlist on this PC may lead to: ffmpeg lets a local one open nothing from the internet by itself.
const JOINED_MAY: &str = "file,http,https,tcp,tls,crypto,data,httpproxy";

/// What mpv opens. A picture and its sound that come apart are named in one playlist of our own: given to mpv as two
/// files they run out of step after every jump, by up to a piece of the stream.
fn source(state: &AppState, req: &PlayRequest) -> String {
    if req.audio.is_empty() {
        return req.url.clone();
    }
    let file = state.store.dir.join("joined.m3u8");
    crate::store::write_atomic(&file, anant_core::engine::joined(&req.url, &req.audio).as_bytes());
    file.display().to_string()
}

/// The page's headers as mpv takes them: many stream servers refuse a request without the page's Referer / Origin.
struct Headers {
    agent: String,
    referrer: String,
    others: Vec<String>,
}

impl Headers {
    fn of(req: &PlayRequest) -> Headers {
        let mut h = Headers { agent: crate::net::USER_AGENT.into(), referrer: String::new(), others: Vec::new() };
        for (k, v) in &req.headers {
            match k.to_ascii_lowercase().as_str() {
                "referer" => h.referrer = v.clone(),
                "user-agent" => h.agent = v.clone(),
                "origin" | "cookie" | "authorization" => h.others.push(format!("{k}: {v}")),
                _ => {}
            }
        }
        h
    }
}

/// This much of the film is fetched ahead, so a short drop of the line or the server goes by unnoticed.
const AHEAD_SECS: u32 = 600;
/// With less free space than this the cache stays in memory (a whole film in high quality can take 10 GB).
const ROOM_FOR_CACHE: u64 = 15 << 30;

fn cache_dir(store: &Store) -> PathBuf {
    store.dir.join("cache").join("stream")
}

fn cache_args(store: &Store) -> Vec<String> {
    let dir = cache_dir(store);
    if free_space(&store.dir).is_some_and(|b| b > ROOM_FOR_CACHE) && std::fs::create_dir_all(&dir).is_ok() {
        // mpv's file only grows, so what was watched is still there for a jump back; it is deleted when the film closes
        vec!["--cache-on-disk=yes".into(), format!("--demuxer-cache-dir={}", dir.display()), "--demuxer-max-bytes=150MiB".into(), "--demuxer-max-back-bytes=150MiB".into()]
    } else {
        vec!["--demuxer-max-bytes=150MiB".into(), "--demuxer-max-back-bytes=50MiB".into()]
    }
}

/// Files a crashed player left behind.
pub fn empty_cache(store: &Store) {
    let _ = std::fs::remove_dir_all(cache_dir(store));
}

#[cfg(windows)]
fn free_space(dir: &std::path::Path) -> Option<u64> {
    let mut free = 0u64;
    let dir = windows::core::HSTRING::from(dir.as_os_str());
    // SAFETY: the path is a valid string and `free` outlives the call
    unsafe { windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW(&dir, Some(&mut free), None, None) }.ok()?;
    Some(free)
}

#[cfg(not(windows))]
fn free_space(_: &std::path::Path) -> Option<u64> {
    None
}

/// Puts what plays, and the site it plays from, in Continue watching.
fn remember(state: &AppState, req: &PlayRequest) {
    if req.live || req.title.is_empty() {
        return;
    }
    let mut hist = state.store.history();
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

/// Plays a stream in AnantPlayer; a player already open is replaced.
pub fn play(app: &AppHandle, mut req: PlayRequest) -> Result<(), String> {
    let state = app.state::<AppState>();
    stop(&state);
    let start = if req.start >= 0.0 { req.start } else if req.live { 0.0 } else { history::resume_at(&state.store.history(), &req.title, &req.episode) };
    remember(&state, &req);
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
    *state.player.lock() = Some(PlayerSession {
        req: req.clone(),
        tx,
        pid,
        pos: start,
        dur: 0.0,
        started: false,
        paused: false,
        ladder: Recovery::default(),
        recovering: false,
        played: 0,
        calm: 0,
        stuck: 0,
        came: 0,
        speed: 0,
        last_pos: start,
        proven: false,
        counted: false,
        after: After::Normal,
        hunt: Hunt::default(),
    });
    let _ = app.emit("player", json!({"state": "open", "title": req.title, "episode": req.episode}));
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let ipc = ipc_loop(handle.clone(), pid, pipe, rx);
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
        tokio::time::sleep(Duration::from_millis(100)).await;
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
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    None
}

async fn ipc_loop(app: AppHandle, pid: u32, pipe: String, mut rx: mpsc::UnboundedReceiver<String>) {
    let Some((r, mut w)) = connect(&pipe).await else {
        log::warn!("mpv IPC did not come up on {pipe}");
        return;
    };
    for (i, p) in ["time-pos", "duration", "pause", "cache-speed", "track-list"].iter().enumerate() {
        let _ = w.write_all(format!("{}\n", json!({"command": ["observe_property", i + 1, p]})).as_bytes()).await;
    }
    introduce(&app.state::<AppState>(), pid);
    let mut lines = BufReader::new(r).lines();
    let mut last_save = Instant::now();
    let mut offered: Option<usize> = None;
    let mut second = tokio::time::interval(Duration::from_secs(1));
    second.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    loop {
        tokio::select! {
            _ = second.tick() => watch_health(&app, pid),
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
                        if ev["name"] == "track-list" {
                            if let Some(all) = languages(&ev["data"]) {
                                let key = session(&state, pid, |p| if std::mem::replace(&mut p.counted, true) { String::new() } else { p.req.key.clone() }).unwrap_or_default();
                                if !key.is_empty() {
                                    ranking::speaks(&app, &key, all.len().max(1));
                                    ranking::heard(&app, &key, &all);
                                }
                            }
                            continue;
                        }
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
                                        skip_cmd = Some(inside.map(|i| (p.req.skips[i].kind.clone(), p.req.skips[i].end)));
                                    }
                                },
                                Some("pause") => p.paused = ev["data"].as_bool().unwrap_or(false),
                                Some("cache-speed") => p.speed = ev["data"].as_u64().unwrap_or(0),
                                Some("duration") => if let Some(d) = ev["data"].as_f64() { p.dur = d; },
                                _ => {}
                            }
                        }
                        if let Some(offer) = skip_cmd {
                            let cmd = match offer {
                                Some((_, end)) if state.store.bool("autoSkip", false) => json!(["seek", end, "absolute"]),
                                Some((kind, end)) => json!(["script-message", "ap-skip", kind, end.to_string()]),
                                None => json!(["script-message", "ap-skip"]),
                            };
                            let _ = w.write_all(format!("{}\n", json!({ "command": cmd })).as_bytes()).await;
                        }
                        if last_save.elapsed().as_secs() >= 10 { save_position(&state); last_save = Instant::now(); }
                    }
                    Some("end-file") => ended(&app, pid, ev["reason"].as_str().unwrap_or(""), ev["file_error"].as_str().unwrap_or("")),
                    Some("client-message") => {
                        // the bar's buttons (player/anantplayer.lua): script-message anantplay <action>
                        let args: Vec<String> = ev["args"].as_array().map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect()).unwrap_or_default();
                        if args.first().map(String::as_str) == Some("anantplay") {
                            match args.get(1).map(String::as_str) {
                                Some("language") => language_action(&app, pid, args.get(2).map(String::as_str).unwrap_or(""), args.get(3).map(String::as_str).unwrap_or("")),
                                // how the subtitles look stays for the next film
                                Some("keep") => if let (Some(name @ ("sub-scale" | "sub-pos")), Some(v)) = (args.get(2).map(String::as_str), args.get(3).and_then(|v| v.parse::<f64>().ok())) {
                                    state.store.set(name, json!(v));
                                },
                                Some(action) => player_action(&app, action),
                                None => {}
                            }
                        }
                    }
                    _ => {}
                }
            }
        }
    }
}

/// The languages the film can be heard in, as far as mpv's list of tracks says; None while it has no sound.
fn languages(list: &Value) -> Option<Vec<String>> {
    let sound: Vec<&Value> = list.as_array()?.iter().filter(|t| t["type"] == "audio").collect();
    if sound.is_empty() {
        return None;
    }
    let mut all: Vec<String> = sound.iter().filter_map(|t| anant_core::lang::of_track(t["lang"].as_str().unwrap_or(""), t["title"].as_str().unwrap_or(""))).collect();
    all.sort();
    all.dedup();
    Some(all)
}

/// Tells the player's bar (player/anantplayer.lua) what plays and which of the app's buttons fit it.
fn introduce(state: &AppState, pid: u32) {
    let Some(req) = session(state, pid, |p| p.req.clone()) else { return };
    let line = [req.episode.as_str(), req.site.as_str()].into_iter().filter(|s| !s.is_empty()).collect::<Vec<_>>().join("  ·  ");
    command(state, json!(["script-message", "ap-info", req.title, line]));
    command(state, json!(["script-message", "ap-can", bar_buttons(&req)]));
    command(state, json!(["script-message", "ap-subs", bar_subs(state, &req).to_string()]));
    tell_language(state, pid);
}

/// The names of the site's subtitle files (mpv knows only their addresses), and the language set for subtitles.
fn bar_subs(state: &AppState, req: &PlayRequest) -> Value {
    let files: serde_json::Map<String, Value> = req.subs.iter().map(|s| (s.url.clone(), json!(s.label))).collect();
    let set = state.store.str("subLang");
    let mine = anant_core::lang::name(if set.is_empty() { "eng" } else { &set });
    json!({"files": files, "mine": mine})
}

fn bar_buttons(req: &PlayRequest) -> String {
    let mut can = vec!["cast"];
    if !req.live {
        can.push("download");
    }
    if !req.id.is_empty() && !req.live {
        can.extend(["language", "subs"]);
    }
    if !req.page_url.is_empty() {
        can.push("servers");
    }
    if !req.episode.is_empty() {
        can.extend(["prev", "next"]);
    }
    can.join(" ")
}

/// A button on the player: what the Android player's row of buttons does.
fn player_action(app: &AppHandle, action: &str) {
    let state = app.state::<AppState>();
    let req = state.player.lock().as_ref().map(|p| (p.req.clone(), p.pos));
    let Some((req, pos)) = req else { return };
    match action {
        // back to the site's page to pick another server, quality or episode there
        "servers" => leave(&state, After::Page),
        "next" | "prev" => {
            leave(&state, if req.id.is_empty() { After::Page } else { After::Nothing });
            let _ = app.emit("player-episode", json!({"dir": action, "req": req}));
            if req.id.is_empty() {
                browser::click_episode(app, action == "next");
            }
        }
        "cast" => {
            let _ = app.emit("player-cast", json!({"req": req, "pos": pos}));
            focus_main(app);
        }
        "download" => {
            let _ = app.emit("player-download", json!({"req": req}));
            let _ = command(&state, json!(["script-message", "ap-say", "Download started: see Downloads in Let's Play", "4000"]));
        }
        "subtitles" => {
            let _ = app.emit("player-subtitles", json!({"req": req}));
        }
        _ => {}
    }
}

// ---- another audio language ----

/// The bar's audio list: the language set, the one looked for right now, and the site the film came from before.
/// The pill over the film: which sites are asked for the language right now, and how far each one is.
fn tell_hunt(state: &AppState, pid: u32) {
    let Some(news) = session(state, pid, |p| {
        let h = &p.hunt;
        if h.code.is_empty() {
            return String::new();
        }
        let sites: Vec<_> = h.open.iter().map(|(_, site, stage)| json!([site, stage_words(*stage, &h.name)])).collect();
        json!({"name": h.name, "at": h.began, "of": h.all, "sites": sites}).to_string()
    }) else {
        return;
    };
    command(state, json!(["script-message", "ap-search", news]));
}

fn stage_words(stage: race::Stage, language: &str) -> String {
    match stage {
        race::Stage::Opening => "opening".into(),
        race::Stage::Waiting => "looking for the video".into(),
        race::Stage::Testing => "checking the video".into(),
        race::Stage::Language => format!("asking for {language}"),
        race::Stage::Check => "human check".into(),
        race::Stage::Trouble => "cannot play it".into(),
    }
}

/// How far a site is that is looked at for the language (`finder.rs`).
pub fn hunt_stage(app: &AppHandle, key: &str, now: race::Stage) {
    let state = app.state::<AppState>();
    let pid = state.player.lock().as_mut().and_then(|p| {
        let o = p.hunt.open.iter_mut().find(|o| o.0 == key && o.2 != now)?;
        o.2 = now;
        Some(p.pid)
    });
    if let Some(pid) = pid {
        tell_hunt(&state, pid);
    }
}

fn tell_language(state: &AppState, pid: u32) {
    tell_hunt(state, pid);
    let Some((code, before)) = session(state, pid, |p| (p.hunt.code.clone(), p.hunt.before.as_ref().map(|r| r.site.clone()).unwrap_or_default())) else { return };
    command(state, json!(["script-message", "ap-language", state.store.str("audioLang"), code, before]));
}

/// From the bar: `here` the stream has the language and plays it, `want` it has not, `missing` a stream began without the
/// language that is set, `stop` and `back` are the rows of the audio list.
fn language_action(app: &AppHandle, pid: u32, what: &str, code: &str) {
    let state = app.state::<AppState>();
    let Some(req) = session(&state, pid, |p| p.req.clone()) else { return };
    let title = format!("{} {code}", req.id);
    match what {
        "here" | "want" => {
            session(&state, pid, |p| p.hunt.stop());
            // asked for by hand: what a site said earlier is checked again
            state.asked.lock().clear();
            state.store.set("audioLang", json!(code));
            state.store.set("huntNot", json!(""));
            let _ = app.emit("player-language", json!({"code": code, "hunt": what == "want", "auto": false, "req": req}));
            if what == "want" && req.id.is_empty() {
                say(&state, "This server has no other audio. Open the title from Home to look on other sites too", 6000);
            }
        }
        // every film is looked for in the language set, unless you said no for this one
        "missing" => {
            let first = session(&state, pid, |p| !std::mem::replace(&mut p.hunt.done, true)).unwrap_or(false);
            if first && !req.id.is_empty() && req.spoken != code && state.store.bool("autoSwitch", true) && state.store.str("huntNot") != title {
                let _ = app.emit("player-language", json!({"code": code, "hunt": true, "auto": true, "req": req}));
            }
        }
        "stop" => {
            session(&state, pid, |p| p.hunt.stop());
            state.store.set("huntNot", json!(format!("{} {}", req.id, state.store.str("audioLang"))));
        }
        "back" => {
            state.store.set("huntNot", json!(format!("{} {}", req.id, state.store.str("audioLang"))));
            let before = session(&state, pid, |p| {
                p.hunt.stop();
                p.hunt.before.take()
            })
            .flatten();
            if let Some(req) = before {
                change(app, pid, *req);
            }
        }
        _ => {}
    }
    tell_language(&state, pid);
}

/// Looks through `line` for the title in this audio language, out of sight, while the film plays on; it moves over at the
/// same second when one has it, and says so when none has.
#[tauri::command]
pub fn player_language(app: AppHandle, want: finder::Want, line: Vec<Entry>) {
    let state = app.state::<AppState>();
    let Some(pid) = state.player.lock().as_ref().filter(|p| !p.recovering).map(|p| p.pid) else { return };
    race::stop(&app); // its pages would only be in the way
    let handle = app.clone();
    session(&state, pid, |p| {
        p.hunt.stop();
        p.hunt.done = true;
        p.hunt.code = want.code.clone();
        p.hunt.task = Some(tauri::async_runtime::spawn(async move { hunt(handle, pid, want, line).await }));
    });
    tell_language(&state, pid);
}

async fn hunt(app: AppHandle, pid: u32, want: finder::Want, line: Vec<Entry>) {
    let state = app.state::<AppState>();
    let name = want.name.clone();
    // those that have just said no are not asked again
    let mut line: VecDeque<Entry> = line.into_iter().filter(|e| !finder::lacks(&state, &e.ctx, &want.code)).collect();
    let all = line.len();
    session(&state, pid, |p| (p.hunt.name, p.hunt.began, p.hunt.all) = (name.clone(), 0, all));
    let (mut again, mut person) = (VecDeque::new(), Vec::<String>::new());
    // in the language, but on a slow line: only when no other site has it
    let mut slow: Option<finder::Found> = None;
    let mut pages = tokio::task::JoinSet::new();
    let mut second = false;
    loop {
        // the film comes first: while it waits for more, and when memory is short, no page is opened beside it
        let Some(calm) = session(&state, pid, |p| p.stuck == 0) else { return };
        while calm && pages.len() < finder::room() {
            let Some(e) = line.pop_front() else { break };
            session(&state, pid, |p| {
                p.hunt.began += 1;
                p.hunt.open.push((e.ctx.key.clone(), e.ctx.site.clone(), race::Stage::Opening));
            });
            let (app, want) = (app.clone(), want.clone());
            pages.spawn(async move {
                let found = finder::search(&app, &e, Some(want)).await;
                (e, found)
            });
        }
        if pages.is_empty() && calm {
            // the slow ones and those that failed get one more chance, now that nothing else loads beside them
            if second || again.is_empty() || slow.is_some() { break; }
            second = true;
            line = std::mem::take(&mut again);
            session(&state, pid, |p| p.hunt.began -= line.len().min(p.hunt.began));
            continue;
        }
        tell_hunt(&state, pid);
        let ended = tokio::select! {
            Some(ended) = pages.join_next() => ended,
            _ = tokio::time::sleep(Duration::from_secs(2)) => continue, // there may be room for one more now
        };
        let Ok((e, found)) = ended else { continue };
        session(&state, pid, |p| p.hunt.open.retain(|o| o.0 != e.ctx.key));
        let f = match found {
            Ok(f) if f.slow => {
                slow.get_or_insert(f);
                continue;
            }
            Ok(f) => f,
            // a site without it is not a bad site: this says nothing for its ranking
            Err(why) => {
                if why == finder::PERSON {
                    person.push(e.ctx.site.clone());
                } else if why != finder::NOT_IN_IT && !second {
                    again.push_back(e);
                }
                continue;
            }
        };
        drop(pages); // the other pages close
        return switch(&app, pid, f, &name);
    }
    if let Some(f) = slow {
        return switch(&app, pid, f, &name);
    }
    session(&state, pid, |p| {
        p.hunt.code.clear();
        p.hunt.open.clear();
        p.hunt.task = None;
    });
    tell_language(&state, pid);
    log::info!("no {name} audio on {all} sites; behind a human check: {person:?}");
    let unseen = if person.is_empty() { String::new() } else { format!(". {} could not be checked: they ask if you are a person", person.join(", ")) };
    say(&state, &format!("No site has {name} audio for this title{unseen}"), if person.is_empty() { 6000 } else { 9000 });
}

/// The film moves to the site that has it in the language.
fn switch(app: &AppHandle, pid: u32, f: Found, name: &str) {
    let state = app.state::<AppState>();
    let Some(old) = session(&state, pid, |p| {
        p.hunt.code.clear();
        p.hunt.open.clear();
        p.hunt.task = None; // this very task: it must not be stopped half-way through the move
        p.req.clone()
    }) else {
        return;
    };
    let site = f.ctx.site.clone();
    tell_hunt(&state, pid);
    let new = move_to(&state, &old, f);
    session(&state, pid, |p| p.hunt.before.get_or_insert_with(|| Box::new(old)).id.clone());
    change(app, pid, new);
    say(&state, &format!("{name} audio, from {site}"), 5000);
}

/// The film goes on from another site's stream, in the open player.
fn change(app: &AppHandle, pid: u32, new: PlayRequest) {
    let state = app.state::<AppState>();
    session(&state, pid, |p| {
        (p.played, p.proven) = (0, false);
        p.ladder.reset();
    });
    *state.site.lock() = SiteContext { page_url: new.page_url.clone(), ..new.context() };
    save_position(&state);
    remember(&state, &new);
    load(&state, pid, Some(new));
    // the site window holds a page of the site before
    if let Some(w) = app.get_webview_window(browser::LABEL) {
        let _ = w.destroy();
    }
}

fn leave(state: &AppState, after: After) {
    if let Some(p) = state.player.lock().as_mut() {
        p.after = after;
    }
    stop(state);
}

// ---- when a film stops ----

/// Runs `f` on the session of this mpv process, if it is still the one that plays.
fn session<T>(state: &AppState, pid: u32, f: impl FnOnce(&mut PlayerSession) -> T) -> Option<T> {
    state.player.lock().as_mut().filter(|p| p.pid == pid).map(f)
}

/// A line of text in the player.
pub fn say(state: &AppState, text: &str, ms: u32) {
    command(state, json!(["script-message", "ap-say", text, ms.to_string()]));
}

/// Every second: what has played counts for the site, and a picture that stands still is trouble as much as an error is.
fn watch_health(app: &AppHandle, pid: u32) {
    let state = app.state::<AppState>();
    let Some(req) = session(&state, pid, |p| p.req.clone()) else { return };
    let ready = race::ready(&state, &req);
    let (proven, stalled, waits) = session(&state, pid, |p| {
        if p.recovering || p.paused {
            (p.stuck, p.came) = (0, 0);
            return (None, false, false);
        }
        if p.pos != p.last_pos {
            p.last_pos = p.pos;
            (p.stuck, p.came) = (0, 0);
            p.played += 1;
            p.calm += 1;
            p.ladder.calm(Duration::from_secs(p.calm));
            let now = !p.proven && p.played >= PROVEN.as_secs();
            p.proven |= now;
            return (now.then(|| (p.req.key.clone(), p.req.found_ms)), false, false);
        }
        p.stuck += 1;
        p.came += p.speed;
        p.calm = 0;
        let wait = Duration::from_secs(p.stuck);
        (None, dead(wait, p.came, ready, p.started), wait >= SPARE_AFTER)
    })
    .unwrap_or_default();
    if let Some((key, ms)) = proven.filter(|(key, _)| !key.is_empty()) {
        let ms = if ms > 0 { ms } else { state.ranker.lock().usual_ms(&key) as u64 };
        ranking::record(app, &key, Outcome::Worked(ms));
    }
    if waits {
        race::get_ready(app, &req);
    }
    if stalled {
        trouble(app, pid, Some(Trouble::Stalled));
    }
}

/// mpv is done with the file: the film is over, or it broke off.
fn ended(app: &AppHandle, pid: u32, reason: &str, error: &str) {
    let state = app.state::<AppState>();
    let Some(over) = session(&state, pid, |p| {
        // a stream whose pieces stop coming ends like a film does, only too early
        if p.dur > 0.0 { p.started && p.pos >= (p.dur - 45.0).min(p.dur * 0.98) } else { p.started && !p.req.live && reason == "eof" }
    }) else {
        return;
    };
    match reason {
        "eof" | "error" if over => stop(&state),
        "eof" | "error" => {
            log::info!("the stream broke off: {reason} {error}");
            let bad = error.contains("unrecognized") || error.contains("no audio or video");
            trouble(app, pid, bad.then_some(Trouble::BadData));
        }
        _ => {} // "stop": another stream was loaded over it; "quit"
    }
}

fn trouble(app: &AppHandle, pid: u32, known: Option<Trouble>) {
    let state = app.state::<AppState>();
    let first = session(&state, pid, |p| {
        (p.stuck, p.came) = (0, 0);
        p.calm = 0;
        p.hunt.stop(); // first a film that plays at all
        !std::mem::replace(&mut p.recovering, true)
    });
    if first == Some(true) {
        tauri::async_runtime::spawn(climb(app.clone(), pid, known));
    }
}

/// Up the ladder until the film goes on, from the cheapest thing that can work (`anant_core::engine::Recovery`).
async fn climb(app: AppHandle, pid: u32, mut known: Option<Trouble>) {
    let state = app.state::<AppState>();
    let mut waited = 0;
    loop {
        let Some((req, started, pos)) = session(&state, pid, |p| (p.req.clone(), p.started, p.pos)) else { return };
        // a TV channel that never started: the list marks it, there is nothing else to try
        if req.iptv && !started {
            return stop(&state);
        }
        let ready = race::ready(&state, &req);
        let t = match known.take() {
            Some(t) if t != Trouble::Stalled || ready => t,
            stalled => {
                let r = crate::probe::test(&state, &req.url, &req.headers, req.dash).await;
                if r.verdict == Verdict::Dead { r.trouble() } else { stalled.unwrap_or(Trouble::Network) }
            }
        };
        let online = !matches!(t, Trouble::Network | Trouble::Stalled) || crate::probe::online(&state).await;
        // a stream that never started was found on its page a moment ago: asking the page again brings the same one
        let can_refresh = started && !req.page_url.is_empty();
        let can_spare = race::has_spare(&state, &req);
        let Some(step) = session(&state, pid, |p| p.ladder.next(t, online, can_refresh, can_spare, ready)) else { return };
        log::info!("recovery: {t:?}, {step:?} at {pos:.0} s");
        // moved here for the language, and it does not last: the film goes on where it played before, and looks further
        if !matches!(step, Step::WaitForNetwork) && (!started || matches!(step, Step::Spare | Step::GiveUp)) {
            let back = session(&state, pid, |p| if p.proven || p.req.spoken.is_empty() { None } else { p.hunt.before.take() }).flatten();
            if let Some(before) = back {
                score_failure(&app, pid);
                finder::remember(&app, &req.context(), &req.spoken);
                let (from, to) = (req.site.clone(), before.site.clone());
                session(&state, pid, |p| p.hunt.done = false);
                change(&app, pid, *before);
                return say(&state, &format!("{from} broke off. Back to {to}"), 5000);
            }
        }
        match step {
            Step::WaitForNetwork => {
                if waited == 0 {
                    say(&state, "No internet connection. The film goes on when it is back", 600_000);
                }
                waited += 1;
                if waited > 200 {
                    return give_up(&app, pid); // ten minutes and more
                }
                tokio::time::sleep(Duration::from_secs(3)).await;
            }
            Step::Retry => {
                say(&state, "Connection lost, picking it up again", 4000);
                tokio::time::sleep(Duration::from_millis(1500)).await;
                return load(&state, pid, None);
            }
            Step::Refresh => {
                say(&state, "Getting a fresh link", 30_000);
                race::stop(&app); // one page at a time
                let page = Entry { url: req.page_url.clone(), ctx: req.context(), trusted: false };
                match finder::find(&app, &page).await {
                    Ok(f) => return load(&state, pid, Some(move_to(&state, &req, f))),
                    Err(_) => known = Some(Trouble::Gone),
                }
            }
            Step::Spare => {
                // a search that began when the film stood still goes on
                while let Some(site) = race::looking(&state).filter(|_| !race::ready(&state, &req)) {
                    say(&state, &format!("Trying {site}"), 2000);
                    tokio::time::sleep(Duration::from_millis(400)).await;
                    if session(&state, pid, |_| ()).is_none() {
                        return;
                    }
                }
                let warm = match race::take_warm(&state, &req) {
                    // found minutes ago: it may have died since
                    Some(f) if crate::probe::test(&state, &f.hit.url, &f.hit.headers, f.hit.dash).await.verdict != Verdict::Dead => Some(f),
                    _ => None,
                };
                let found = match warm {
                    Some(f) => Some(f),
                    None => race::next_spare(&app, &req).await,
                };
                let Some(f) = found else {
                    known = Some(Trouble::Gone);
                    continue;
                };
                score_failure(&app, pid); // the site that let it down
                let site = f.ctx.site.clone();
                let new = move_to(&state, &req, f);
                change(&app, pid, new);
                return say(&state, &format!("Playing from {site}"), 4000);
            }
            Step::GiveUp => return give_up(&app, pid),
        }
    }
}

/// The same film from another stream: what belongs to the title stays, what belongs to the site changes.
fn move_to(state: &AppState, old: &PlayRequest, f: Found) -> PlayRequest {
    let new = browser::request(state, &f.ctx, &f.hit, f.subs.clone());
    PlayRequest {
        found_ms: f.took.as_millis() as u64,
        spoken: f.speaks.clone(),
        title: old.title.clone(),
        episode: old.episode.clone(),
        season: old.season,
        episode_number: old.episode_number,
        image: old.image.clone(),
        skips: old.skips.clone(),
        ..new
    }
}

/// Loads a stream (None: the same one again) into the open player at the second where the film stopped.
fn load(state: &AppState, pid: u32, new: Option<PlayRequest>) {
    let Some((req, pos)) = session(state, pid, |p| {
        if let Some(new) = new {
            p.req = new;
        }
        p.recovering = false;
        p.counted = false;
        (p.stuck, p.came) = (0, 0);
        (p.req.clone(), p.pos)
    }) else {
        return;
    };
    let h = Headers::of(&req);
    let set = |name: &str, value: Value| command(state, json!(["set_property", name, value]));
    set("user-agent", json!(h.agent));
    set("referrer", json!(h.referrer));
    set("http-header-fields", json!(h.others));
    set("sub-files", json!(req.subs.iter().map(|s| s.url.as_str()).collect::<Vec<_>>()));
    set("demuxer-lavf-o", if req.audio.is_empty() { json!({}) } else { json!({"protocol_whitelist": JOINED_MAY}) });
    set("start", json!(if req.live || pos <= 0.0 { "none".to_string() } else { format!("{pos:.1}") }));
    command(state, json!(["loadfile", source(state, &req), "replace"]));
    introduce(state, pid);
}

/// Half a failure for a site whose stream had played for a while, a whole one for a stream that never really did.
fn score_failure(app: &AppHandle, pid: u32) {
    let state = app.state::<AppState>();
    if let Some((key, proven)) = session(&state, pid, |p| (p.req.key.clone(), p.proven)).filter(|(k, _)| !k.is_empty()) {
        ranking::record(app, &key, if proven { Outcome::Abandoned } else { Outcome::Failed });
    }
}

/// Nothing is left to try. A title goes back to the app; a page you opened yourself has its own player.
fn give_up(app: &AppHandle, pid: u32) {
    let state = app.state::<AppState>();
    score_failure(app, pid);
    let Some(req) = session(&state, pid, |p| p.req.clone()) else { return };
    if req.id.is_empty() {
        let _ = app.emit("error", format!("LetsPlayer could not play {}", req.title));
    }
    // browsing a site: its page is still there and plays the film itself
    let browsing = req.id.is_empty() && app.get_webview_window(browser::LABEL).is_some();
    leave(&state, if browsing { After::OwnPlayer } else { After::Failed });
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
    empty_cache(&state.store);
    match s.after {
        After::Nothing => {}
        After::OwnPlayer if !s.req.page_url.is_empty() => browser::own_player(app, &s.req),
        After::Failed => browser::nothing_worked(app, SiteContext { page_url: s.req.page_url.clone(), ..s.req.context() }),
        After::Page if !s.req.page_url.is_empty() => browser::show_page(app, &s.req),
        // Back, or the film's end: to AnantPlay. The site's page was only the way to the stream
        After::Normal => browser::close(app),
        _ => browser::restore(app),
    }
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
