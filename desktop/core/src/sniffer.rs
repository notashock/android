//! Spots the video stream a page starts (HLS/DASH manifest, subtitle files) from the WebView's requests, so it can
//! play natively (port of `Sniffer.java`).
//!
//! The Android class posts timers on the main thread; here the struct is pure state and the caller drives time:
//! when [`Sniffer::request`] returns [`Seen::Armed`], wait [`HANDOFF_DELAY_MS`] and call [`Sniffer::found`].

use crate::util::plain;
use once_regex::*;
use serde::Serialize;
use std::collections::{BTreeMap, HashSet};
use std::time::{Duration, Instant};

/// A master playlist usually follows the variant that was asked for first, so wait this long before handing over.
pub const HANDOFF_DELAY_MS: u64 = 700;

mod once_regex {
    use regex::Regex;
    use std::sync::OnceLock;
    pub fn promo() -> &'static Regex {
        static R: OnceLock<Regex> = OnceLock::new();
        R.get_or_init(|| Regex::new(r"/(promo|promos|preroll|pre-roll|bumper|bumpers)/").unwrap())
    }
    pub fn carried() -> &'static Regex {
        static R: OnceLock<Regex> = OnceLock::new();
        R.get_or_init(|| Regex::new(r"(?i)[?&][^=&]+=(https?(?::|%3A)[^&]+)").unwrap())
    }
    pub fn media() -> &'static Regex {
        static R: OnceLock<Regex> = OnceLock::new();
        R.get_or_init(|| Regex::new(r"(?i)\.(m3u8|mpd|flv|vtt|srt)$").unwrap())
    }
}

#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct Hit {
    pub url: String,
    pub dash: bool,
    pub master: bool,
    /// The sound, when the stream is only the picture (found by `probe.rs`).
    pub audio: Vec<String>,
    /// The request headers the page sent (Referer, Origin, User-Agent): many servers refuse the stream without them.
    pub headers: BTreeMap<String, String>,
}

impl Hit {
    pub fn new(url: &str, dash: bool, headers: BTreeMap<String, String>) -> Self {
        // by the file's name, not the whole address: a show called "MasterChef" in the folder made every quality a "master"
        let p = path(url);
        let file = &p[p.rfind('/').map(|i| i + 1).unwrap_or(0)..];
        Hit { url: url.to_string(), dash, master: !dash && file.contains("master"), audio: Vec::new(), headers }
    }
}

/// What a request meant.
#[derive(Debug, PartialEq)]
pub enum Seen {
    Nothing,
    /// A stream showed up and the sniffer is armed: call [`Sniffer::found`] after [`HANDOFF_DELAY_MS`].
    Armed,
    /// A stream was added while a hand-off is already pending or not armed.
    Added,
    /// A plain .mp4: ask its server for its size and call [`Sniffer::manifest`] if it is a whole movie (see [`WHOLE_MOVIE_BYTES`]).
    ProbeMp4,
    Subtitle,
}

/// A plain MP4 over this size is a movie to hand over; a short ad is not.
pub const WHOLE_MOVIE_BYTES: u64 = 100_000_000;

#[derive(Default)]
pub struct Sniffer {
    manifests: Vec<Hit>,
    subs: Vec<String>,
    pub sub_labels: BTreeMap<String, String>,
    armed: bool,
    pending: bool,
    handed: String,
    key: String,
    stale: Vec<String>,
    stale_at: Option<Instant>,
    since: usize,
    last: Option<Hit>,
    probed: HashSet<String>,
}

impl Sniffer {
    pub fn new() -> Self {
        Sniffer { armed: true, ..Default::default() }
    }

    /// A new page (host or path changed) starts over; the same page keeps what it has. After a hand-off the site's
    /// player is still alive while the next episode loads, so the stream just watched stays ignored.
    pub fn page(&mut self, url: &str) {
        let k = path(url);
        if k == self.key {
            return;
        }
        self.key = k;
        if self.handed.is_empty() {
            self.fresh();
        } else {
            self.switching();
        }
    }

    /// One dead stream: forget just it, so the next one the page fetches is tried instead.
    pub fn drop_stream(&mut self, url: &str) {
        self.manifests.retain(|h| h.url != url);
        if self.last.as_ref().is_some_and(|h| h.url == url) {
            self.last = None;
        }
    }

    /// Forget what was seen and watch for the next stream.
    pub fn fresh(&mut self) {
        self.manifests.clear();
        self.since = 0;
        self.subs.clear();
        self.armed = true;
        self.handed.clear();
    }

    /// Another episode is coming: forget the current stream but ignore it until a different one shows up.
    pub fn switching(&mut self) {
        self.stale = self.manifests.iter().map(|h| path(&h.url)).collect();
        if !self.handed.is_empty() {
            self.stale.push(self.handed.clone());
        }
        self.stale_at = Some(Instant::now());
        self.fresh();
    }

    fn is_stale(&mut self, url: &str) -> bool {
        if self.stale.is_empty() {
            return false;
        }
        if self.stale_at.is_some_and(|t| t.elapsed() > Duration::from_secs(90)) {
            self.stale.clear();
            return false;
        }
        let p = path(url);
        self.stale.iter().any(|s| {
            if !s.ends_with('/') {
                return *s == p;
            }
            // a folder counts only when it is a directory or more below the host (a host root would block every stream there)
            let after_scheme = s.find("//").map(|i| i + 2).unwrap_or(0);
            let first_slash = s[after_scheme..].find('/').map(|i| i + after_scheme).unwrap_or(s.len());
            p.starts_with(s.as_str()) && first_slash < s.len() - 1
        })
    }

    /// This stream went to the player: stay quiet about it (and its own variants) until a different one shows up.
    pub fn handed_off(&mut self, h: &Hit) {
        self.stale.clear();
        self.armed = false;
        self.handed = folder(&h.url);
        self.since = self.manifests.len();
    }

    /// Feed every request the page makes (any thread, behind a lock). `blocked` is the ad-block check for the host.
    pub fn request(&mut self, url: &str, headers: &BTreeMap<String, String>, blocked: impl Fn(&str) -> bool) -> Seen {
        let p = path(url);
        let (hls, dash, flv) = (p.ends_with(".m3u8"), p.ends_with(".mpd"), p.ends_with(".flv"));
        if hls || dash || flv {
            self.manifest(url, dash, headers.clone(), blocked)
        } else if p.ends_with(".mp4") && self.probed.insert(url.to_string()) {
            Seen::ProbeMp4
        } else if (p.ends_with(".vtt") || p.ends_with(".srt")) && self.subs.len() < 12 && !self.subs.iter().any(|s| s == url) {
            self.subs.push(url.to_string());
            Seen::Subtitle
        } else {
            Seen::Nothing
        }
    }

    /// A subtitle file the page's player has (read off the page) with its label ("English").
    pub fn subtitle(&mut self, url: &str, label: &str) {
        if !label.is_empty() {
            self.sub_labels.insert(url.to_string(), label.to_string());
        }
        if self.subs.len() < 12 && !self.subs.iter().any(|s| s == url) {
            self.subs.push(url.to_string());
        }
    }

    /// A stream the page asked for.
    pub fn manifest(&mut self, url: &str, dash: bool, headers: BTreeMap<String, String>, blocked: impl Fn(&str) -> bool) -> Seen {
        if promo().is_match(&path(url)) {
            return Seen::Nothing;
        }
        let host = crate::util::host_of(url);
        if host.is_empty() || blocked(&host) || self.manifests.len() >= 20 {
            return Seen::Nothing;
        }
        let hit = Hit::new(url, dash, headers);
        self.last = Some(hit.clone());
        if self.is_stale(url) || self.manifests.iter().any(|h| h.url == url) {
            return Seen::Nothing;
        }
        // After Back, a stream from somewhere else (another server picked on the page) goes native again
        if !self.armed && !self.handed.is_empty() && !related(&self.handed, &folder(url)) {
            self.fresh();
        }
        self.manifests.push(hit);
        if self.armed && !self.pending {
            self.pending = true;
            Seen::Armed
        } else {
            Seen::Added
        }
    }

    /// Called [`HANDOFF_DELAY_MS`] after [`Seen::Armed`]: the stream to hand to the player, if still armed.
    pub fn found(&mut self) -> Option<Hit> {
        self.pending = false;
        if self.armed {
            self.best()
        } else {
            None
        }
    }

    pub fn has(&self) -> bool {
        !self.manifests.is_empty()
    }

    /// What the page plays right now, also when it was held back: for the "Play in AnantPlayer" button.
    pub fn last_seen(&self) -> Option<Hit> {
        self.best().or_else(|| self.last.clone())
    }

    /// HLS before DASH; among HLS the newest master playlist, else the first one asked for.
    pub fn best(&self) -> Option<Hit> {
        let start = if self.since < self.manifests.len() { self.since } else { 0 };
        let (mut first, mut master, mut dash) = (None, None, None);
        for h in &self.manifests[start..] {
            if h.dash {
                dash = dash.or(Some(h));
                continue;
            }
            first = first.or(Some(h));
            if h.master {
                master = Some(h);
            }
        }
        master.or(first).or(dash).cloned()
    }

    /// The streams that came with the one that [`Sniffer::best`] picks: a master playlist under another name, or its sound.
    pub fn others(&self, than: &str) -> Vec<Hit> {
        let start = if self.since < self.manifests.len() { self.since } else { 0 };
        self.manifests[start..].iter().filter(|h| h.url != than).cloned().collect()
    }

    pub fn subtitles(&self) -> &[String] {
        &self.subs
    }
}

fn related(a: &str, b: &str) -> bool {
    a.starts_with(b) || b.starts_with(a)
}

pub fn folder(url: &str) -> String {
    let p = path(url);
    p[..p.rfind('/').map(|i| i + 1).unwrap_or(0)].to_string()
}

/// The address that identifies a stream: lower-cased, without query. A proxy carries the real address in its query
/// (`/proxy/hls?url=https%3A%2F%2Fcdn/.../master.m3u8`): that address is the stream.
pub fn path(url: &str) -> String {
    let mut u = url.to_string();
    if !media().is_match(plain(url)) {
        if let Some(m) = carried().captures(url) {
            let inner = percent_encoding::percent_decode_str(&m[1]).decode_utf8_lossy().to_string();
            if inner.starts_with("http") {
                u = inner;
            }
        }
    }
    plain(&u).to_lowercase()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn no(_: &str) -> bool {
        false
    }
    fn h() -> BTreeMap<String, String> {
        BTreeMap::new()
    }

    #[test]
    fn prefers_master_then_hls_then_dash() {
        let mut s = Sniffer::new();
        assert_eq!(s.request("https://cdn.x/v/a.mpd", &h(), no), Seen::Armed);
        assert_eq!(s.request("https://cdn.x/v/720.m3u8?t=1", &h(), no), Seen::Added);
        assert_eq!(s.best().unwrap().url, "https://cdn.x/v/720.m3u8?t=1");
        s.request("https://cdn.x/v/master.m3u8", &h(), no);
        assert_eq!(s.found().unwrap().url, "https://cdn.x/v/master.m3u8");
    }

    #[test]
    fn masterchef_folder_is_not_a_master() {
        assert!(!Hit::new("https://cdn/masterchef/720.m3u8", false, h()).master);
        assert!(Hit::new("https://cdn/show/master.m3u8", false, h()).master);
    }

    #[test]
    fn ignores_promos_and_blocked_hosts() {
        let mut s = Sniffer::new();
        assert_eq!(s.request("https://cdn/promo/a.m3u8", &h(), no), Seen::Nothing);
        assert_eq!(s.request("https://ads.bad/a.m3u8", &h(), |host| host == "ads.bad"), Seen::Nothing);
        assert!(!s.has());
    }

    #[test]
    fn carried_address_is_the_stream() {
        assert_eq!(path("https://p.x/proxy?url=https%3A%2F%2Fcdn.y%2Fa%2Fmaster.m3u8&r=1"), "https://cdn.y/a/master.m3u8");
        assert_eq!(path("https://cdn.y/master.m3u8?ref=https://site"), "https://cdn.y/master.m3u8");
    }

    #[test]
    fn after_handoff_same_stream_is_quiet_new_server_rearms() {
        let mut s = Sniffer::new();
        s.request("https://cdn.a/show/e1/master.m3u8", &h(), no);
        let hit = s.found().unwrap();
        s.handed_off(&hit);
        assert_eq!(s.request("https://cdn.a/show/e1/720.m3u8", &h(), no), Seen::Added);
        assert!(s.found().is_none());
        // another server: armed again
        assert_eq!(s.request("https://other.b/x/index.m3u8", &h(), no), Seen::Armed);
        assert_eq!(s.found().unwrap().url, "https://other.b/x/index.m3u8");
    }

    #[test]
    fn next_episode_ignores_old_stream() {
        let mut s = Sniffer::new();
        s.page("https://site/watch/1");
        s.request("https://cdn.a/show/e1/master.m3u8", &h(), no);
        let hit = s.found().unwrap();
        s.handed_off(&hit);
        s.page("https://site/watch/2");
        assert_eq!(s.request("https://cdn.a/show/e1/master.m3u8", &h(), no), Seen::Nothing);
        assert_eq!(s.request("https://cdn.a/show/e2/master.m3u8", &h(), no), Seen::Armed);
    }

    #[test]
    fn subtitles_and_mp4() {
        let mut s = Sniffer::new();
        assert_eq!(s.request("https://x/a.vtt", &h(), no), Seen::Subtitle);
        assert_eq!(s.request("https://x/a.vtt", &h(), no), Seen::Nothing);
        assert_eq!(s.request("https://x/movie.mp4", &h(), no), Seen::ProbeMp4);
        assert_eq!(s.request("https://x/movie.mp4", &h(), no), Seen::Nothing);
        assert_eq!(s.subtitles().len(), 1);
    }
}
