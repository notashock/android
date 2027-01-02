//! The race for a catalog title. Every site is tried out of sight (`finder.rs`), and the first stream that delivers
//! video plays. The best site starts alone; when it is slower than usual the next best one joins in, and when one
//! fails the next takes its place at once. Meanwhile the app's own window says which sites are being tried and has the
//! buttons Next site and Cancel (`ui/js/loading.js`): no site is ever shown for this. Part of `WebActivity.java` on
//! Android; the timing is `anant_core::engine::joins`.
//!
//! With an audio language set, the race is for a stream in it. The first good stream in another one is kept, the next
//! sites join at once, and when none has the language within [`GRACE`] the kept one plays; the player then goes on
//! looking behind the film (`player.rs`, `hunt`).
//!
//! The sites that were not needed stay in line: when the film stops half-way, the player goes on from one of them.
//! With LetsPlayer off there is no race (the page itself is the player then): the site opens in its window, and sites
//! are switched one by one by `ui/js/watch.js`, after `ranking.rs` has given up on one.

use crate::finder::{self, Entry, Found, Want};
use crate::player::PlayRequest;
use crate::state::{AppState, SiteContext};
use crate::{browser, ranking};
use anant_core::engine::{joins, MAX_SITES, SPARE_FRESH};
use anant_core::ranking::Outcome;
use serde::Serialize;
use std::collections::VecDeque;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager};
use tokio::sync::Notify;
use tokio::task::{AbortHandle, JoinSet};

/// How long a film that is there waits for one in your language.
const GRACE: Duration = Duration::from_secs(6);

/// How far a site is, for the loading screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Stage {
    /// Its page loads.
    Opening,
    /// The page is there, its video is not yet.
    Waiting,
    /// A stream came and is being tested.
    Testing,
    /// It has the film; now it is asked for the language.
    Language,
    /// It asks whether a person is there.
    Check,
    /// It says that it cannot play.
    Trouble,
}

/// A site being tried.
struct Open {
    entry: Entry,
    since: Instant,
    stage: Stage,
    /// Ends the try and closes its page. None for the player's own searches, which try one site at a time.
    end: Option<AbortHandle>,
}

#[derive(Default)]
pub struct Race {
    /// The site the race began with.
    first: Option<Entry>,
    /// The sites not tried yet, best first.
    line: VecDeque<Entry>,
    open: Vec<Open>,
    /// The names of the sites that are out.
    out: Vec<String>,
    tried: usize,
    /// The title and episode the line is for.
    what: (String, u32, u32),
    /// A stream found on another site and not needed (yet).
    warm: Option<Found>,
    /// The audio language wanted, and the first good stream in another one.
    want: Option<Want>,
    other: Option<Found>,
    /// That one plays now, by your word.
    enough: bool,
    /// The app waits for the first stream.
    running: bool,
    /// Sites are switched without being asked (Settings).
    auto: bool,
    /// The next site joins now, however long the others have been at it.
    hurry: bool,
    nudge: Arc<Notify>,
    task: Option<tauri::async_runtime::JoinHandle<()>>,
}

fn what(req: &PlayRequest) -> (String, u32, u32) {
    (req.id.clone(), req.season, req.episode_number)
}

/// LetsPlayer takes the streams (else the sites' own players do).
pub fn on(state: &AppState) -> bool {
    state.store.bool("anantPlayer", true)
}

/// Opens a title: `line` holds it on every site worth trying, best first.
pub fn start(app: &AppHandle, line: Vec<Entry>, want: Option<Want>) -> Result<(), String> {
    stop(app);
    let state = app.state::<AppState>();
    let mut line: VecDeque<Entry> = line.into();
    let first = line.front().cloned().ok_or("No site for this title")?;
    let c = &first.ctx;
    log::info!("open title {:?} on {} of {} sites", c.title, c.site, line.len());
    if !on(&state) {
        line.pop_front();
        *state.race.lock() = Race { tried: 1, what: (c.id.clone(), c.season, c.episode), ..Default::default() };
        return browser::open(app, &first.url, first.ctx.clone());
    }
    ranking::end_early(app);
    // a site that was open to be browsed would play on behind the film
    if let Some(w) = app.get_webview_window(browser::LABEL) {
        let _ = w.destroy();
    }
    crate::player::focus_main(app);
    let mut r = state.race.lock();
    *r = Race { what: (c.id.clone(), c.season, c.episode), first: Some(first), line, want, running: true, auto: state.store.bool("autoSwitch", true), ..Default::default() };
    r.task = Some(tauri::async_runtime::spawn(run(app.clone(), r.nudge.clone())));
    Ok(())
}

async fn run(app: AppHandle, nudge: Arc<Notify>) {
    let state = app.state::<AppState>();
    let mut pages = JoinSet::new();
    loop {
        // who joins, and when
        let mut grace = None;
        let wait = {
            let mut r = state.race.lock();
            if let Some(f) = &r.other {
                let left = GRACE.saturating_sub(f.at.elapsed());
                if left.is_zero() || r.enough { break; }
                grace = Some(left);
            }
            let may = r.auto || r.hurry || r.tried == 0;
            if r.line.is_empty() || r.tried >= MAX_SITES || !may {
                r.hurry = false;
                if r.open.is_empty() { break; }
                None
            } else {
                let newest = r.open.last().map(|o| (o.since.elapsed(), state.ranker.lock().usual_ms(&o.entry.ctx.key)));
                if !r.open.is_empty() && r.open.len() >= finder::room() {
                    Some(Duration::from_secs(2)) // until one is out, or there is room again
                } else {
                    joins(r.open.len(), newest, r.hurry || r.other.is_some())
                }
            }
        };
        if wait == Some(Duration::ZERO) {
            if let Some(next) = take_next(&state) {
                let (handle, entry) = (app.clone(), next.clone());
                let want = state.race.lock().want.clone();
                let end = pages.spawn(async move {
                    let found = finder::search(&handle, &entry, want).await;
                    (entry, found)
                });
                let mut r = state.race.lock();
                r.hurry = false;
                if let Some(o) = r.open.last_mut() { o.end = Some(end); }
            }
            tell(&app);
            continue;
        }
        tokio::select! {
            Some(ended) = pages.join_next() => {
                let Ok((entry, found)) = ended else { continue }; // Next site closed it
                if !state.race.lock().open.iter().any(|o| o.entry.ctx.key == entry.ctx.key) { continue } // the same, just too late
                match found {
                    Ok(f) => return win(&app, f),
                    Err(e) if e == finder::NOT_IN_IT => {
                        state.race.lock().open.retain(|o| o.entry.ctx.key != entry.ctx.key);
                        tell(&app);
                    }
                    Err(e) => {
                        // without a network every site fails alike: none of them is used up, or blamed
                        if !crate::probe::online(&state).await {
                            log::info!("race: offline");
                            drop(pages);
                            return lost(&app, true);
                        }
                        {
                            let mut r = state.race.lock();
                            r.open.retain(|o| o.entry.ctx.key != entry.ctx.key);
                            r.out.push(entry.ctx.site.clone());
                            r.hurry = r.auto;
                        }
                        log::info!("race: {} is out, {e}", entry.ctx.site);
                        ranking::record(&app, &entry.ctx.key, Outcome::Failed);
                        tell(&app);
                    }
                }
            }
            _ = nudge.notified() => {}
            _ = tokio::time::sleep(wait.into_iter().chain(grace).min().unwrap_or(Duration::from_secs(3600))) => {}
        }
    }
    let other = state.race.lock().other.take();
    match other {
        Some(f) => win(&app, f),
        None => lost(&app, false),
    }
}

fn take_next(state: &AppState) -> Option<Entry> {
    let mut r = state.race.lock();
    if r.tried >= MAX_SITES {
        return None;
    }
    let entry = r.line.pop_front()?;
    r.tried += 1;
    r.open.push(Open { entry: entry.clone(), since: Instant::now(), stage: Stage::Opening, end: None });
    Some(entry)
}

/// A site was first: its stream goes to the player. The pages of the others close when `run` ends, and they are next in
/// line should that stream break off.
fn win(app: &AppHandle, f: Found) {
    let state = app.state::<AppState>();
    let slower = {
        let mut r = state.race.lock();
        if !r.running { return; }
        // a stream that waited for one in your language may come from a site that is out by now
        let at = r.open.iter().position(|o| o.entry.ctx.key == f.ctx.key);
        if let Some(at) = at { r.open.remove(at); }
        let at = at.unwrap_or(0);
        let slower: Vec<_> = r.open.iter().take(at).filter(|o| o.stage != Stage::Language).map(|o| (o.entry.ctx.key.clone(), o.since.elapsed().as_millis() as u64)).collect();
        back_in_line(&mut r);
        r.running = false;
        (r.warm, r.other) = (None, None);
        r.task = None;
        slower
    };
    for (key, ms) in slower {
        ranking::record(app, &key, Outcome::Outrun(ms));
    }
    log::info!("race: {} wins", f.ctx.site);
    let _ = app.emit("loading", serde_json::json!({"found": f.ctx.site}));
    browser::play_found(app, f);
}

/// No site had it. The app says so, and offers to try again or to open the site it began with.
fn lost(app: &AppHandle, offline: bool) {
    let state = app.state::<AppState>();
    let first = {
        let mut r = state.race.lock();
        if !r.running { return; }
        r.running = false;
        r.task = None;
        r.open.clear();
        r.first.take()
    };
    let Some(first) = first else { return };
    if offline {
        let _ = app.emit("loading", ());
        let _ = app.emit("error", "No internet connection");
        return;
    }
    browser::nothing_worked(app, SiteContext { page_url: first.url, ..first.ctx });
}

/// The loading screen's news.
fn tell(app: &AppHandle) {
    let state = app.state::<AppState>();
    let news = {
        let r = state.race.lock();
        let Some(first) = r.first.as_ref().filter(|_| r.running) else { return };
        serde_json::json!({
            "title": first.ctx.title, "season": first.ctx.season, "episode": first.ctx.episode, "image": first.ctx.image,
            "open": r.open.iter().map(|o| serde_json::json!({"site": o.entry.ctx.site, "stage": o.stage})).collect::<Vec<_>>(),
            "out": r.out,
            "other": r.other.as_ref().map(|f| f.ctx.site.as_str()), "language": r.want.as_ref().map(|w| w.name.as_str()),
            "left": r.line.len().min(MAX_SITES - r.tried.min(MAX_SITES)),
        })
    };
    let _ = app.emit("loading", news);
}

/// How far the site is (`finder.rs`). One that cannot play, or wants to see a person first, is not waited for.
pub fn stage(app: &AppHandle, key: &str, now: Stage) {
    {
        let state = app.state::<AppState>();
        let mut r = state.race.lock();
        if !r.running {
            drop(r);
            return crate::player::hunt_stage(app, key, now);
        }
        let Some(o) = r.open.iter_mut().find(|o| o.entry.ctx.key == key).filter(|o| o.stage != now) else { return };
        let newly = !matches!(o.stage, Stage::Check | Stage::Trouble);
        o.stage = now;
        if newly && r.auto && matches!(now, Stage::Check | Stage::Trouble) {
            r.hurry = true;
            r.nudge.notify_one();
        }
    }
    tell(app);
}

/// A site has the film, and not in the language wanted. The first such stream is kept, and the other sites hurry.
pub fn offer(app: &AppHandle, f: Found) {
    {
        let state = app.state::<AppState>();
        let mut r = state.race.lock();
        if !r.running || r.other.is_some() || !r.open.iter().any(|o| o.entry.ctx.key == f.ctx.key) { return; }
        log::info!("race: {} has it in another language", f.ctx.site);
        r.other = Some(f);
        r.nudge.notify_one();
    }
    tell(app);
}

/// The loading screen's "Play it now": no more waiting for the language.
#[tauri::command]
pub fn play_other(app: AppHandle) {
    let state = app.state::<AppState>();
    let mut r = state.race.lock();
    r.enough = r.running && r.other.is_some();
    r.nudge.notify_one();
}

/// The loading screen's "Next site": the site tried longest is dropped, and the next one starts at once.
#[tauri::command]
pub fn next_site(app: AppHandle) {
    let state = app.state::<AppState>();
    let dropped = {
        let mut r = state.race.lock();
        if !r.running || r.open.is_empty() || (r.open.len() == 1 && (r.line.is_empty() || r.tried >= MAX_SITES)) { return; }
        let o = r.open.remove(0);
        if let Some(end) = &o.end { end.abort(); }
        r.out.push(o.entry.ctx.site.clone());
        r.hurry = true;
        r.nudge.notify_one();
        o
    };
    log::info!("next site asked for, {} is out", dropped.entry.ctx.site);
    // gone within a few seconds: that says nothing about the site
    if dropped.since.elapsed() >= Duration::from_secs(8) {
        ranking::record(&app, &dropped.entry.ctx.key, Outcome::Abandoned);
    }
    tell(&app);
}

/// The sites still being tried were not tried to the end: first in line again.
fn back_in_line(r: &mut Race) {
    for o in std::mem::take(&mut r.open).into_iter().rev() {
        r.line.push_front(o.entry);
        r.tried -= 1;
    }
}

/// The race ends here, and its pages close. A stream already found stays ready for the player.
pub fn stop(app: &AppHandle) {
    let state = app.state::<AppState>();
    let was = {
        let mut r = state.race.lock();
        if let Some(t) = r.task.take() {
            t.abort();
        }
        back_in_line(&mut r);
        r.other = None;
        std::mem::take(&mut r.running)
    };
    if was {
        let _ = app.emit("loading", ());
    }
}

// ---- for the player ----

/// Another site is left for what is playing.
pub fn has_spare(state: &AppState, req: &PlayRequest) -> bool {
    let r = state.race.lock();
    !req.id.is_empty() && r.what == what(req) && (r.warm.is_some() || !r.open.is_empty() || (r.auto && r.tried < MAX_SITES && !r.line.is_empty()))
}

/// The film stands still: a stream on another site is looked for while this one may still come back.
pub fn get_ready(app: &AppHandle, req: &PlayRequest) {
    let state = app.state::<AppState>();
    if !has_spare(&state, req) { return; }
    let mut r = state.race.lock();
    if r.warm.is_some() || !r.open.is_empty() { return; }
    let app = app.clone();
    r.task = Some(tauri::async_runtime::spawn(async move {
        let state = app.state::<AppState>();
        while let Some(next) = take_next(&state) {
            let found = finder::find(&app, &next).await;
            let mut r = state.race.lock();
            r.open.clear();
            match found {
                Ok(f) => {
                    r.warm = Some(f);
                    return;
                }
                Err(_) => {
                    drop(r);
                    ranking::record(&app, &next.ctx.key, Outcome::Abandoned);
                }
            }
        }
    }));
}

/// A stream from another site is at hand.
pub fn ready(state: &AppState, req: &PlayRequest) -> bool {
    let r = state.race.lock();
    r.what == what(req) && r.warm.as_ref().is_some_and(|f| f.at.elapsed() < SPARE_FRESH && f.ctx.key != req.key)
}

/// The site [`get_ready`] is trying right now, if any.
pub fn looking(state: &AppState) -> Option<String> {
    state.race.lock().open.last().map(|o| o.entry.ctx.site.clone())
}

/// How many sites were tried for the title.
pub fn tried(state: &AppState) -> usize {
    state.race.lock().tried.max(1)
}

/// The stream the race found and did not need, when it is recent enough and from another site.
pub fn take_warm(state: &AppState, req: &PlayRequest) -> Option<Found> {
    let mut r = state.race.lock();
    if r.what != what(req) { return None; }
    r.warm.take().filter(|f| f.at.elapsed() < SPARE_FRESH && f.ctx.key != req.key)
}

/// The title on the next best site, stream and all; None when no site is left.
pub async fn next_spare(app: &AppHandle, req: &PlayRequest) -> Option<Found> {
    let state = app.state::<AppState>();
    while has_spare(&state, req) {
        let next = take_next(&state)?;
        crate::player::say(&state, &format!("Trying {}", next.ctx.site), 8000);
        let found = finder::find(app, &next).await;
        state.race.lock().open.clear();
        match found {
            Ok(f) => return Some(f),
            Err(_) => ranking::record(app, &next.ctx.key, Outcome::Abandoned),
        }
    }
    None
}
