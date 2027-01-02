//! Finds a title's stream on a site without showing the site: for the race (`race.rs`), and as the
//! player's way to a fresh address or another site when a film stops (`player.rs`). Port of `Resolver.java`.
//!
//! The page loads in a muted window that Windows does not draw (`browser::open_unseen`). Not a hidden one: WebView2 tells a page in a hidden
//! window that nobody looks at it, and such a page does not start its video. The app presses Play there like the site
//! window does, tests the first stream that shows up, and closes the window again.

use crate::browser;
use crate::player::Sub;
use crate::race::Stage;
use crate::state::{AppState, SiteContext};
use anant_core::engine::{self, limit, more, Verdict, LANES, TROUBLE};
use anant_core::sniffer::{Hit, Sniffer, HANDOFF_DELAY_MS};
use serde::Deserialize;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Manager};
use tokio::sync::mpsc;

/// A site whose stream is being tested when its time is up gets this much longer.
const TEST_EXTRA: Duration = Duration::from_secs(15);
/// A page shows its language buttons within this time, or has none; and a pressed one brings its stream within that.
const ASK: Duration = Duration::from_secs(8);
/// The page says that it has no such button: a player in a frame of it may still have one.
const NONE: Duration = Duration::from_millis(1500);
const PRESSED: Duration = Duration::from_secs(20);

/// A title (or one page) on one site, as the site window would open it.
#[derive(Clone, Debug, Default, Deserialize)]
pub struct Entry {
    pub url: String,
    pub ctx: SiteContext,
    /// The site is listed under the language wanted: a stream that does not say its language counts as in it.
    #[serde(default)]
    pub trusted: bool,
}

#[derive(Clone, Debug)]
pub struct Found {
    /// The site, with the page's address and title filled in.
    pub ctx: SiteContext,
    pub hit: Hit,
    pub subs: Vec<Sub>,
    /// How long the site took to bring it.
    pub took: Duration,
    pub at: Instant,
    /// The language it was looked for in and counts as in, "" when none was wanted or it has not got it.
    pub speaks: String,
    /// Its line is slower than the film needs.
    pub slow: bool,
}

/// A page being looked at.
pub struct Page {
    id: u64,
    pub ctx: SiteContext,
    pub sniffer: Sniffer,
    pub loads: u32,
    pub loaded: Option<Instant>,
    tell: mpsc::UnboundedSender<Event>,
}

pub enum Event {
    Loaded,
    Stream,
    /// The page says that it cannot play.
    Trouble,
    /// The page has a button that names the wanted language: it is on already, or is about to be pressed.
    /// Not `sure`: the button only says that there are several.
    Language { on: bool, sure: bool },
    /// It has no such button.
    NoLanguage,
}

/// How many pages may be open out of sight at once: fewer on a PC that is short of memory, and always one.
pub fn room() -> usize {
    #[cfg(windows)]
    {
        use windows::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
        let mut m = MEMORYSTATUSEX { dwLength: std::mem::size_of::<MEMORYSTATUSEX>() as u32, ..Default::default() };
        if unsafe { GlobalMemoryStatusEx(&mut m) }.is_ok() {
            return engine::room(m.ullAvailPhys >> 20);
        }
    }
    LANES
}

/// Only a stream in this audio language will do.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct Want {
    /// Two letters, and its name.
    pub code: String,
    pub name: String,
    pub anime: bool,
    /// The title was made in that language: a stream that says nothing is in it.
    pub native: bool,
}

/// Why a search ended when the site has the film, and not in the language.
pub const NOT_IN_IT: &str = "not in that language";

/// Why it ended when the site first wants to see a person.
pub const PERSON: &str = "asks for a person";

/// An answer that holds for a while: this site has the film without that language.
pub struct Asked {
    film: (String, u32, u32),
    code: String,
    site: String,
    at: Instant,
}
const HOLDS: Duration = Duration::from_secs(3600);

/// The site said lately that it has this film, and not in the language.
pub fn lacks(state: &AppState, c: &SiteContext, code: &str) -> bool {
    state.asked.lock().iter().any(|a| a.at.elapsed() < HOLDS && a.site == c.key && a.code == code && a.film == (c.id.clone(), c.season, c.episode))
}

pub fn remember(app: &AppHandle, c: &SiteContext, code: &str) {
    let state = app.state::<AppState>();
    {
        let mut all = state.asked.lock();
        all.retain(|a| a.at.elapsed() < HOLDS);
        all.push(Asked { film: (c.id.clone(), c.season, c.episode), code: code.into(), site: c.key.clone(), at: Instant::now() });
    }
    crate::ranking::lacks(app, &c.key, code);
}

static NEXT: AtomicU64 = AtomicU64::new(1);

pub fn label(id: u64) -> String {
    format!("finder-{id}")
}

pub fn is(label: &str) -> bool {
    label.starts_with("finder-")
}

/// The page with this id, if it is still the one being looked at.
pub fn with<T>(state: &AppState, id: u64, f: impl FnOnce(&mut Page) -> T) -> Option<T> {
    state.finder.lock().iter_mut().find(|p| p.id == id).map(f)
}

impl Page {
    pub fn tell(&self, e: Event) {
        let _ = self.tell.send(e);
    }
}

/// Closes the page however the search ends, also when its task is stopped half-way.
struct Close(AppHandle, u64);
impl Drop for Close {
    fn drop(&mut self) {
        let (app, id) = (self.0.clone(), self.1);
        app.state::<AppState>().finder.lock().retain(|p| p.id != id);
        // on another thread: a window closed from its own event handler hangs WebView2
        tauri::async_runtime::spawn(async move {
            if let Some(w) = app.get_webview_window(&label(id)) {
                let _ = w.destroy();
            }
        });
    }
}

/// Opens the entry's page out of sight and returns the first stream there that delivers video. Dropping the future
/// closes the page.
pub async fn find(app: &AppHandle, entry: &Entry) -> Result<Found, String> {
    search(app, entry, None).await
}

pub async fn search(app: &AppHandle, entry: &Entry, want: Option<Want>) -> Result<Found, String> {
    let started = Instant::now();
    let usual = app.state::<AppState>().ranker.lock().usual_ms(&entry.ctx.key);
    let limit = limit(usual, !entry.ctx.search.is_empty()) + if want.is_some() { ASK } else { Duration::ZERO };
    let (testing, has_it) = (AtomicBool::new(false), AtomicBool::new(false));
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    let r = {
        let mut search = std::pin::pin!(look(app, id, entry, &testing, &has_it, want.as_ref()));
        let mut r = tokio::time::timeout(limit, &mut search).await;
        // slow to load is not dead
        while r.is_err() && !testing.load(Ordering::Relaxed) {
            let loaded = with(&app.state::<AppState>(), id, |p| p.loaded).flatten();
            let Some(extra) = more(started.elapsed(), loaded.map(|t| t.elapsed())) else { break };
            r = tokio::time::timeout(extra, &mut search).await;
        }
        if r.is_err() && testing.load(Ordering::Relaxed) {
            r = tokio::time::timeout(TEST_EXTRA, &mut search).await;
        }
        // it had the film, and the time ran out while it was asked for the language
        r.unwrap_or_else(|_| Err(if has_it.load(Ordering::Relaxed) { NOT_IN_IT } else { "no video in time" }.into()))
    };
    if let (Some(w), Err(e)) = (&want, &r) {
        if e == NOT_IN_IT {
            remember(app, &entry.ctx, &w.code);
        }
    }
    match &r {
        Ok(f) => log::info!("finder {}: {} after {:.1} s", entry.ctx.site, f.hit.url, f.took.as_secs_f32()),
        Err(e) => log::info!("finder {}: {e}", entry.ctx.site),
    }
    r
}

async fn look(app: &AppHandle, id: u64, entry: &Entry, testing: &AtomicBool, has_it: &AtomicBool, want: Option<&Want>) -> Result<Found, String> {
    let state = app.state::<AppState>();
    let started = Instant::now();
    let (tell, mut events) = mpsc::unbounded_channel();
    let mut ctx = entry.ctx.clone();
    ctx.page_url = entry.url.clone();
    state.finder.lock().push(Page { id, ctx, sniffer: Sniffer::new(), loads: 0, loaded: None, tell });
    let _close = Close(app.clone(), id);
    browser::open_unseen(app, id, &entry.url)?;
    // asked: when the page was; pressed: its button for the language, or the one for several
    let (mut asked, mut pressed, mut several): (Option<Instant>, bool, bool) = (None, false, false);
    let mut patience = ASK;
    let mut trouble: Option<Instant> = None;
    let mut why = "the page says it cannot play";
    let stage = |s| crate::race::stage(app, &entry.ctx.key, s);
    loop {
        let next = if let Some(since) = asked {
            tokio::time::timeout(patience.saturating_sub(since.elapsed()), events.recv()).await.map_err(|_| NOT_IN_IT.to_string())?
        } else if let Some(since) = trouble {
            // some pages go on to another server by themselves
            tokio::time::timeout(TROUBLE.saturating_sub(since.elapsed()), events.recv()).await.map_err(|_| why.to_string())?
        } else {
            events.recv().await
        };
        let Some(mut event) = next else { break };
        if let Event::Language { on, sure } = event {
            if pressed || several {
                continue;
            }
            (pressed, several) = (sure, !sure);
            (asked, patience) = (Some(Instant::now()), PRESSED);
            if !on {
                with(&state, id, |p| p.sniffer.switching());
                browser::press_play_soon(app, &label(id), "");
                continue;
            }
            event = Event::Stream; // it plays already: the stream seen before is the one
        }
        match event {
            Event::Trouble => {
                trouble.get_or_insert_with(Instant::now);
                stage(Stage::Trouble);
            }
            Event::Loaded => {
                trouble = None; // it went on to another page
                let title = with(&state, id, |p| p.ctx.page_title.clone()).unwrap_or_default();
                if browser::asks_for_a_person(&title) {
                    // such a check often passes by itself; the app does not touch it, and no other site waits for it
                    why = PERSON;
                    trouble = Some(Instant::now());
                    stage(Stage::Check);
                    continue;
                }
                stage(Stage::Waiting);
                browser::press_play_soon(app, &label(id), &entry.ctx.search);
            }
            Event::Language { .. } => {}
            Event::NoLanguage => {
                if let (Some(since), false) = (asked, pressed || several) {
                    patience = patience.min(since.elapsed() + NONE);
                }
            }
            Event::Stream => {
                testing.store(true, Ordering::Relaxed);
                stage(Stage::Testing);
                tokio::time::sleep(Duration::from_millis(HANDOFF_DELAY_MS)).await;
                while let Some(mut hit) = with(&state, id, |p| p.sniffer.found()).flatten() {
                    let asked_for = hit.url.clone();
                    let t = crate::probe::whole(&state, &mut hit, || with(&state, id, |p| p.sniffer.others(&asked_for)).unwrap_or_default()).await;
                    let half = t.silent() || t.sound_only();
                    if half {
                        log::info!("{}: a film without {}", entry.ctx.site, if t.silent() { "sound" } else { "a picture" });
                    }
                    if t.verdict != Verdict::Dead && !half {
                        let found = |hit: Hit, speaks: String| {
                            with(&state, id, |p| Found { ctx: p.ctx.clone(), subs: subs_of(&p.sniffer), hit, took: started.elapsed(), at: Instant::now(), speaks, slow: t.verdict == Verdict::Slow }).ok_or_else(|| "closed".to_string())
                        };
                        let Some(w) = want else { return found(hit, String::new()) };
                        // a stream that says nothing of itself is not taken for the wanted one without a reason
                        // (films in other languages are often marked as English by mistake; anime is dubbed a lot)
                        let assumed = entry.trusted || w.native && (t.spoken.is_empty() || !w.anime && t.spoken == ["en"]);
                        // that it is named is not enough: its sound has to come
                        let here = t.speaks(&w.code, pressed, assumed) && (!t.langs.contains(&w.code) || crate::probe::voice(&state, &hit, &w.code).await);
                        if here {
                            if t.speaks(&w.code, pressed, false) {
                                crate::ranking::heard(app, &entry.ctx.key, &if t.langs.contains(&w.code) { t.langs.clone() } else { vec![w.code.clone()] });
                            }
                            return found(hit, w.code.clone());
                        }
                        // one quality of a film says nothing of its languages: the playlist that does may be there too
                        if t.langs.is_empty() && !t.master {
                            for o in with(&state, id, |p| p.sniffer.others(&asked_for)).unwrap_or_default().into_iter().rev().take(3) {
                                let u = crate::probe::test(&state, &o.url, &o.headers, o.dash).await;
                                if u.verdict != Verdict::Dead && !u.silent() && u.langs.contains(&w.code) && crate::probe::voice(&state, &o, &w.code).await {
                                    crate::ranking::heard(app, &entry.ctx.key, &u.langs);
                                    return found(o, w.code.clone());
                                }
                            }
                        }
                        // good, but in another language: it plays if no site has the wanted one in time
                        has_it.store(true, Ordering::Relaxed);
                        if let Ok(f) = found(hit, String::new()) {
                            crate::race::offer(app, f);
                        }
                        if asked.is_none() {
                            (asked, patience) = (Some(Instant::now()), ASK);
                            browser::ask_language(app, &label(id), w);
                            stage(Stage::Language);
                        }
                        break;
                    }
                    // the page may try another server by itself
                    with(&state, id, |p| p.sniffer.drop_stream(&asked_for));
                }
                testing.store(false, Ordering::Relaxed);
                if asked.is_none() {
                    stage(Stage::Waiting);
                }
            }
        }
    }
    Err("closed".into())
}

pub fn subs_of(s: &Sniffer) -> Vec<Sub> {
    s.subtitles().iter().map(|u| Sub { url: u.clone(), label: s.sub_labels.get(u).cloned().unwrap_or_default() }).collect()
}
