//! Site attempts and the self-learning site order (see `anant_core::ranking` for the score).
//!
//! With LetsPlayer off the site's page is the player, and opening a title there starts an *attempt*. (With it on, the
//! sites are tried out of sight, and `race.rs` records how each did.) It ends when the page brings a stream, when the time limit
//! passes without one (failed: `watch.js` opens the next site), or when the user leaves the page early (abandoned,
//! half a failure). A stream alone is no success yet: that counts once it has really played for 30 s, in AnantPlayer
//! (`player.rs`) or in the page ([`proved`]). Each result updates the site's stats, saved in `site-stats.json`.

use crate::state::AppState;
use crate::store::{self, now};
use anant_core::engine::{limit, more, TROUBLE};
use anant_core::ranking::{Outcome, Ranker, Score};
use std::collections::BTreeMap;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager, State};

/// Leaving the page sooner than this says nothing about the site (a mis-click, a change of mind).
const ABANDON_AFTER: Duration = Duration::from_secs(8);
/// While the user clicks or types on the page (choosing a server, pressing play), the limit moves to this long after
/// their last input, but never past [`MAX_WAIT`] from the start: they are working with the site, not waiting on it.
const AFTER_INPUT: Duration = Duration::from_secs(45);
const MAX_WAIT: Duration = Duration::from_secs(180);

#[derive(Default)]
pub struct Attempt {
    pub gen: u64,
    pub site: String,
    pub started: Option<Instant>,
    pub deadline: Option<Instant>,
    /// When its page was there.
    pub loaded: Option<Instant>,
    pub done: bool,
    /// The page says that it cannot play.
    pub trouble: bool,
    /// How long the site took to its stream, until that has played long enough to count.
    pub found: Option<u64>,
}

fn file(s: &AppState) -> std::path::PathBuf {
    s.store.dir.join("site-stats.json")
}

pub fn load(s: &AppState) {
    *s.ranker.lock() = Ranker::from_json(&s.store.read(&file(s)));
}

pub fn record(app: &AppHandle, site: &str, outcome: Outcome) {
    let s = app.state::<AppState>();
    let json = {
        let mut r = s.ranker.lock();
        r.record(site, outcome, now());
        r.to_json()
    };
    store::write_atomic(&file(&s), json.as_bytes());
    log::info!("site {site}: {outcome:?}");
    let _ = app.emit("site-stats", ());
}

fn learn(app: &AppHandle, change: impl FnOnce(&mut Ranker)) {
    let s = app.state::<AppState>();
    let json = {
        let mut r = s.ranker.lock();
        change(&mut r);
        r.to_json()
    };
    store::write_atomic(&file(&s), json.as_bytes());
    let _ = app.emit("site-stats", ());
}

/// A film of `site` was found, or played, in these languages.
pub fn heard(app: &AppHandle, site: &str, languages: &[String]) {
    learn(app, |r| r.heard(site, languages));
}

/// `site` has the film, and not in this language.
pub fn lacks(app: &AppHandle, site: &str, language: &str) {
    learn(app, |r| r.lacks(site, language));
}

/// A film of `site` has sound in this many languages.
pub fn speaks(app: &AppHandle, site: &str, languages: usize) {
    learn(app, |r| r.speaks(site, languages));
    log::info!("site {site}: {languages} audio language(s)");
}

/// A catalog title was opened on `site`: start timing it, and fail it if no video shows up in time.
pub fn begin(app: &AppHandle, site: String, searching: bool) {
    end_early(app);
    let s = app.state::<AppState>();
    let usual = s.ranker.lock().usual_ms(&site);
    let gen = {
        let mut a = s.attempt.lock();
        a.gen += 1;
        a.site = site;
        let t = Instant::now();
        a.started = Some(t);
        a.deadline = Some(t + limit(usual, searching));
        a.loaded = None;
        a.done = false;
        a.trouble = false;
        a.found = None;
        a.gen
    };
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        loop {
            let wait = {
                let s = app.state::<AppState>();
                let mut a = s.attempt.lock();
                if a.gen != gen || a.done {
                    return;
                }
                let left = a.deadline.map(|d| d.saturating_duration_since(Instant::now())).unwrap_or_default();
                match a.started.filter(|_| left.is_zero()).and_then(|t| more(t.elapsed(), a.loaded.map(|l| l.elapsed()))) {
                    Some(extra) if !a.trouble => {
                        a.deadline = Some(Instant::now() + extra); // slow to load is not dead
                        extra
                    }
                    _ => left,
                }
            };
            if wait.is_zero() {
                break;
            }
            // the time can get shorter meanwhile ([`trouble`])
            tokio::time::sleep(wait.min(Duration::from_millis(500))).await;
        }
        let s = app.state::<AppState>();
        let site = {
            let mut a = s.attempt.lock();
            if a.gen != gen || a.done {
                return;
            }
            a.done = true;
            a.site.clone()
        };
        record(&app, &site, Outcome::Failed);
        let _ = app.emit("site-failed", serde_json::json!({ "site": site }));
    });
}

/// The site window's page is there.
pub fn loaded(app: &AppHandle) {
    app.state::<AppState>().attempt.lock().loaded = Some(Instant::now());
}

/// The page says that it cannot play: a few seconds more, some go on to another server by themselves.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn trouble(app: &AppHandle) {
    let s = app.state::<AppState>();
    let mut a = s.attempt.lock();
    if !a.done && !a.trouble {
        a.trouble = true;
        let end = Instant::now() + TROUBLE;
        a.deadline = Some(a.deadline.map_or(end, |d| d.min(end)));
    }
}

/// The user clicked or typed on the page: give the attempt more time (see [`AFTER_INPUT`]).
pub fn interacted(app: &AppHandle) {
    let s = app.state::<AppState>();
    let mut a = s.attempt.lock();
    let (Some(start), false) = (a.started, a.done) else { return };
    let later = (Instant::now() + AFTER_INPUT).min(start + MAX_WAIT);
    if a.deadline.is_none_or(|d| later > d) {
        a.deadline = Some(later);
    }
}

/// The page brought a stream: the time limit is off. Returns how long it took in ms (0 when that says nothing: the
/// attempt had already ended).
pub fn found(app: &AppHandle) -> u64 {
    let s = app.state::<AppState>();
    let mut a = s.attempt.lock();
    let (Some(t), false) = (a.started, a.done) else { return 0 };
    a.done = true;
    let ms = t.elapsed().as_millis() as u64;
    a.found = Some(ms);
    ms
}

/// The page's own player has really played: the site worked.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn proved(app: &AppHandle) {
    let ended = {
        let s = app.state::<AppState>();
        let mut a = s.attempt.lock();
        a.found.take().map(|ms| (a.site.clone(), ms))
    };
    if let Some((site, ms)) = ended {
        record(app, &site, Outcome::Worked(ms));
    }
}

/// The page was closed or replaced before the attempt ended.
pub fn end_early(app: &AppHandle) {
    let s = app.state::<AppState>();
    let site = {
        let mut a = s.attempt.lock();
        let Some(t) = a.started else { return };
        if a.done {
            return;
        }
        a.done = true;
        if t.elapsed() < ABANDON_AFTER {
            return;
        }
        a.site.clone()
    };
    record(app, &site, Outcome::Abandoned);
}

// ---- commands ----

/// Scores of the given site keys, for ordering the "Watch on" list and the badges on the site cards.
#[tauri::command]
pub fn site_scores(state: State<'_, AppState>, sites: Vec<String>) -> BTreeMap<String, Score> {
    let language = state.store.str("audioLang");
    let r = state.ranker.lock();
    let t = now();
    sites.into_iter().map(|k| {
        let sc = r.score_for(&k, &language, t);
        (k, sc)
    }).collect()
}

/// Forget what the app learned (Settings).
#[tauri::command]
pub fn site_stats_reset(app: AppHandle, state: State<'_, AppState>) {
    *state.ranker.lock() = Ranker::default();
    store::write_atomic(&file(&state), b"{}");
    let _ = app.emit("site-stats", ());
}
