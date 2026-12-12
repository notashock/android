//! Site attempts and the self-learning site order (see `anant_core::ranking` for the score).
//!
//! Opening a catalog title on a site starts an *attempt*. It ends as soon as the page starts a video (worked, with
//! the time it took), when the time limit passes with no video (failed: the UI then moves on to the next site), or
//! when the user leaves the page early (abandoned, half a failure). Each result updates the site's stats, saved in
//! `site-stats.json`.

use crate::state::AppState;
use crate::store::{self, now};
use anant_core::ranking::{Outcome, Ranker, Score};
use std::collections::BTreeMap;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager, State};

/// No video after this long: the site failed. A page that has to search for the title gets longer.
const LIMIT: Duration = Duration::from_secs(30);
const LIMIT_SEARCH: Duration = Duration::from_secs(45);
/// Leaving the page sooner than this says nothing about the site (a mis-click, a change of mind).
const ABANDON_AFTER: Duration = Duration::from_secs(8);

#[derive(Default)]
pub struct Attempt {
    pub gen: u64,
    pub site: String,
    pub started: Option<Instant>,
    pub done: bool,
}

fn file(s: &AppState) -> std::path::PathBuf {
    s.store.dir.join("site-stats.json")
}

pub fn load(s: &AppState) {
    *s.ranker.lock() = Ranker::from_json(&s.store.read(&file(s)));
}

fn record(app: &AppHandle, site: &str, outcome: Outcome) {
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

/// A catalog title was opened on `site`: start timing it, and fail it if no video shows up in time.
pub fn begin(app: &AppHandle, site: String, searching: bool) {
    end_early(app);
    let s = app.state::<AppState>();
    let gen = {
        let mut a = s.attempt.lock();
        a.gen += 1;
        a.site = site;
        a.started = Some(Instant::now());
        a.done = false;
        a.gen
    };
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(if searching { LIMIT_SEARCH } else { LIMIT }).await;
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

/// The page started a video: the attempt worked.
pub fn worked(app: &AppHandle) {
    let s = app.state::<AppState>();
    let (site, ms) = {
        let mut a = s.attempt.lock();
        let Some(t) = a.started else { return };
        if a.done {
            return;
        }
        a.done = true;
        (a.site.clone(), t.elapsed().as_millis() as u64)
    };
    record(app, &site, Outcome::Worked(ms));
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
    let r = state.ranker.lock();
    let t = now();
    sites.into_iter().map(|k| {
        let sc = r.score(&k, t);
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
