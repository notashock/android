//! The race for a catalog title. The best site opens in the site window; when it is slower than usual, or fails, the
//! next best one is opened out of sight behind it (`finder.rs`), and the first stream that delivers video plays. Part
//! of `WebActivity.java` on Android; the timing is `anant_core::engine::race_delay`.
//!
//! The sites that were not needed stay in line: when the film stops half-way, the player goes on from one of them.
//! With AnantPlayer off there is no race (the page itself is the player then): sites are switched one by one by
//! `ui/js/watch.js`, after `ranking.rs` has given up on one.

use crate::finder::{self, Entry, Found};
use crate::player::PlayRequest;
use crate::state::AppState;
use crate::{browser, ranking};
use anant_core::engine::{race_delay, MAX_SITES, SPARE_FRESH};
use anant_core::ranking::Outcome;
use std::collections::VecDeque;
use std::sync::Arc;
use std::time::Duration;
use tauri::{AppHandle, Manager};
use tokio::sync::Notify;

#[derive(Default)]
pub struct Race {
    /// The site the race began with.
    first: Option<Entry>,
    /// The sites not tried yet, best first.
    line: VecDeque<Entry>,
    tried: usize,
    /// The title and episode the line is for.
    what: (String, u32, u32),
    /// A stream found on another site and not needed (yet).
    warm: Option<Found>,
    trying: Option<Entry>,
    running: bool,
    /// Another site's stream plays.
    won: bool,
    /// The first site had its chance: the first other site with a stream plays.
    gone: bool,
    /// The user is busy on the page: another site's stream waits until this one has failed.
    touched: bool,
    nudge: Arc<Notify>,
    task: Option<tauri::async_runtime::JoinHandle<()>>,
}

fn what(req: &PlayRequest) -> (String, u32, u32) {
    (req.id.clone(), req.season, req.episode_number)
}

/// AnantPlayer takes the streams (else the sites' own players do).
pub fn on(state: &AppState) -> bool {
    state.store.bool("anantPlayer", true)
}

/// Opens a title: `line` holds it on every site worth trying, best first.
pub fn start(app: &AppHandle, line: Vec<Entry>) -> Result<(), String> {
    stop(app);
    let state = app.state::<AppState>();
    let mut line: VecDeque<Entry> = line.into();
    let first = line.pop_front().ok_or("No site for this title")?;
    let races = on(&state) && state.store.bool("autoSwitch", true);
    let c = &first.ctx;
    {
        let mut r = state.race.lock();
        *r = Race { first: Some(first.clone()), line: if races { line } else { VecDeque::new() }, tried: 1, what: (c.id.clone(), c.season, c.episode), running: races, ..Default::default() };
        if races {
            let delay = race_delay(state.ranker.lock().usual_ms(&c.key));
            r.task = Some(tauri::async_runtime::spawn(run(app.clone(), delay, r.nudge.clone(), c.site.clone())));
        }
    }
    browser::open(app, &first.url, first.ctx.clone())
}

async fn run(app: AppHandle, delay: Duration, nudge: Arc<Notify>, first: String) {
    let state = app.state::<AppState>();
    let _ = tokio::time::timeout(delay, nudge.notified()).await;
    while let Some(next) = take_next(&state) {
        let gone = state.race.lock().gone;
        browser::say(&app, &if gone { format!("{first} did not work, trying {}", next.ctx.site) } else { format!("Also trying {}", next.ctx.site) });
        let found = finder::find(&app, &next).await;
        state.race.lock().trying = None;
        match found {
            Ok(f) => {
                // yours is the page while you use it: then the other stream waits
                loop {
                    let wait = { let r = state.race.lock(); r.touched && !r.gone };
                    if !wait { break; }
                    state.race.lock().warm = Some(f.clone());
                    nudge.notified().await;
                }
                return win(&app, f);
            }
            // half a failure: out of sight a site has it harder
            Err(_) => ranking::record(&app, &next.ctx.key, Outcome::Abandoned),
        }
    }
    // no other site is left: this one gets all the time it needs
    while !state.race.lock().gone { nudge.notified().await; }
    browser::nothing_worked(&app, None);
}

fn take_next(state: &AppState) -> Option<Entry> {
    let mut r = state.race.lock();
    if r.tried >= MAX_SITES {
        return None;
    }
    let e = r.line.pop_front()?;
    r.tried += 1;
    r.trying = Some(e.clone());
    Some(e)
}

/// Another site was first: its stream goes to the player, and the slow page closes.
fn win(app: &AppHandle, f: Found) {
    let state = app.state::<AppState>();
    {
        let mut r = state.race.lock();
        if !r.running { return; }
        r.running = false;
        r.won = true;
        if !r.gone {
            // only slower: first in line should that stream break off
            if let Some(first) = r.first.take() {
                r.line.push_front(first);
                r.tried -= 1;
            }
        }
        r.warm = None;
        r.task = None;
    }
    ranking::outrun(app);
    log::info!("race: {} wins", f.ctx.site);
    browser::play_found(app, f);
}

/// The site window's own stream passed the test. False when another site has won meanwhile.
pub fn first_found(app: &AppHandle) -> bool {
    let state = app.state::<AppState>();
    if state.race.lock().won { return false; }
    stop(app);
    true
}

/// The first site is out (no video in time, or its stream is dead). False when there is no race to go on without it.
pub fn first_gone(app: &AppHandle) -> bool {
    let state = app.state::<AppState>();
    let mut r = state.race.lock();
    if !r.running { return false; }
    r.gone = true;
    r.nudge.notify_one();
    true
}

/// The first site's stream is dead, but its page may bring another: no point in waiting out its head start.
pub fn hurry(app: &AppHandle) {
    app.state::<AppState>().race.lock().nudge.notify_one();
}

pub fn touched(state: &AppState) {
    state.race.lock().touched = true;
}

/// The race ends here: a site still being tried goes back in line, a stream already found stays ready for the player.
pub fn stop(app: &AppHandle) {
    let state = app.state::<AppState>();
    let mut r = state.race.lock();
    r.running = false;
    if let Some(t) = r.task.take() {
        t.abort();
    }
    if let Some(e) = r.trying.take() {
        r.line.push_front(e);
        r.tried -= 1;
    }
}

// ---- for the player ----

/// Another site is left for what is playing.
pub fn has_spare(state: &AppState, req: &PlayRequest) -> bool {
    let r = state.race.lock();
    !req.id.is_empty() && r.what == what(req) && (r.warm.is_some() || r.trying.is_some() || (r.tried < MAX_SITES && !r.line.is_empty()))
}

/// The film stands still: a stream on another site is looked for while this one may still come back.
pub fn get_ready(app: &AppHandle, req: &PlayRequest) {
    let state = app.state::<AppState>();
    if !has_spare(&state, req) { return; }
    let mut r = state.race.lock();
    if r.warm.is_some() || r.trying.is_some() { return; }
    let app = app.clone();
    r.task = Some(tauri::async_runtime::spawn(async move {
        let state = app.state::<AppState>();
        while let Some(next) = take_next(&state) {
            let found = finder::find(&app, &next).await;
            let mut r = state.race.lock();
            r.trying = None;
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
    state.race.lock().trying.as_ref().map(|e| e.ctx.site.clone())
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
        state.race.lock().trying = None;
        match found {
            Ok(f) => return Some(f),
            Err(_) => ranking::record(app, &next.ctx.key, Outcome::Abandoned),
        }
    }
    None
}
