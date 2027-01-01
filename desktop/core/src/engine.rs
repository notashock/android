//! The streaming engine's decisions, kept free of windows and sockets so they can be tested: when a second site joins
//! the race ([`race_delay`]), whether a stream really delivers video ([`probe`]), and what to try when a film stops
//! ([`Recovery`]). The Android app has the same three in `Race.java`, `Probe.java` and `Recovery.java`.

use std::time::Duration;

// ---- the race ----

/// How many sites are tried for one title before the app gives up.
pub const MAX_SITES: usize = 8;
/// A stream counts as working for its site once it has really played this long.
pub const PROVEN: Duration = Duration::from_secs(30);
/// A spare stream's address is trusted this long; older ones are looked up again (signed addresses run out).
pub const SPARE_FRESH: Duration = Duration::from_secs(600);

/// How long the first site gets alone before the next best one is opened behind it: one and a half times what it
/// usually takes, 5 s for a site with no history. ("Hedged requests": a spare is only paid for in the slow cases.)
pub fn race_delay(avg_ms: f64) -> Duration {
    let ms = if avg_ms <= 0.0 { 5000.0 } else { (avg_ms * 1.5).clamp(2500.0, 8000.0) };
    Duration::from_millis(ms as u64)
}

/// How many sites are tried at the same time at most: each is a whole web page with a player in it.
pub const LANES: usize = 3;

/// When the next site joins in, with `open` of them being tried and the `newest` at it for so long (and its usual time,
/// as [`race_delay`] takes it). `hurry`: one has just failed, or was skipped. `None`: not before one of them is out.
pub fn joins(open: usize, newest: Option<(Duration, f64)>, hurry: bool) -> Option<Duration> {
    match newest {
        _ if open >= LANES => None,
        Some((since, usual)) if open > 0 && !hurry => Some(race_delay(usual).saturating_sub(since)),
        _ => Some(Duration::ZERO),
    }
}

/// A site without a video after this long has failed: 20 s (12 more when it has to search), up to 30 for one that is
/// known to be slow.
pub fn limit(avg_ms: f64, searches: bool) -> Duration {
    Duration::from_millis((avg_ms * 2.0).clamp(20_000.0, 30_000.0) as u64 + if searches { 12_000 } else { 0 })
}

/// A page that is slow to load is no dead one: the time it still gets when its limit is up, if any. `loaded`: how long
/// ago its page was there.
pub fn more(since_start: Duration, loaded: Option<Duration>) -> Option<Duration> {
    let ms = match loaded {
        None if since_start.as_secs() < 40 => 5000,
        Some(l) if since_start.as_secs() < 50 => 10_000u64.saturating_sub(l.as_millis() as u64),
        _ => 0,
    };
    (ms > 0).then(|| Duration::from_millis(ms))
}

/// A page that says itself that it cannot play gets this much longer: some go on to another server by themselves.
pub const TROUBLE: Duration = Duration::from_secs(6);
/// In the player: an empty buffer for this long gets a spare ready.
pub const SPARE_AFTER: Duration = Duration::from_secs(3);

/// The player's buffer has been empty for `wait` and `bytes` came in since: this stream is given up. Sooner with a
/// spare at hand, later on a slow line that still moves.
pub fn dead(wait: Duration, bytes: u64, spare_ready: bool, started: bool) -> bool {
    // the first picture: the player itself has to open too
    let grace = match (started, spare_ready) {
        (true, _) => 0,
        (false, true) => 2,
        (false, false) => 8,
    };
    let secs = match (bytes > 512 << 10, spare_ready) {
        (true, true) | (false, false) => 12,
        (true, false) => 30,
        (false, true) => 6,
    };
    wait >= Duration::from_secs(secs + grace)
}

// ---- recovery ----

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Trouble {
    /// No answer, cut off, timed out.
    Network,
    /// Still "playing", but nothing has come in for a long while.
    Stalled,
    /// The address ran out or was turned down (401, 403, 410).
    Refused,
    /// The server says it is not there or is broken (404, 5xx).
    Gone,
    /// What came is not video, or this PC cannot decode it.
    BadData,
}

impl Trouble {
    pub fn of(status: u16, bad_data: bool) -> Trouble {
        match status {
            401 | 403 | 410 => Trouble::Refused,
            400.. => Trouble::Gone,
            _ if bad_data => Trouble::BadData,
            _ => Trouble::Network,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Step {
    WaitForNetwork,
    Retry,
    Refresh,
    Spare,
    GiveUp,
}

/// The cheapest thing that can work comes first: the same address again, a fresh address from the same page, the title
/// on another site, and only then giving up.
#[derive(Clone, Debug, Default)]
pub struct Recovery {
    retries: u32,
    refreshes: u32,
}

impl Recovery {
    /// This much smooth playback and the count starts over.
    pub const CALM: Duration = Duration::from_secs(120);

    /// `can_refresh`: the page the stream came from is known; `can_spare`: another site is left for this title;
    /// `ready`: its stream is found already.
    pub fn next(&mut self, t: Trouble, online: bool, can_refresh: bool, can_spare: bool, ready: bool) -> Step {
        if !online {
            return Step::WaitForNetwork; // every address fails alike without a network: none of them is used up
        }
        if ready && (t != Trouble::Network || self.retries > 0) {
            return Step::Spare; // a second's work, sooner than asking this site again
        }
        if (t == Trouble::Network && self.retries < 2) || (t == Trouble::Stalled && self.retries < 1) {
            self.retries += 1;
            return Step::Retry;
        }
        // another address of the same file would hold the same bytes
        if t != Trouble::BadData && can_refresh && self.refreshes < 1 {
            self.refreshes += 1;
            return Step::Refresh;
        }
        if can_spare {
            Step::Spare
        } else {
            Step::GiveUp
        }
    }

    pub fn calm(&mut self, played: Duration) {
        if played >= Self::CALM {
            self.reset();
        }
    }

    pub fn reset(&mut self) {
        *self = Recovery::default();
    }
}

// ---- the stream test ----

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Verdict {
    Good,
    Slow,
    Dead,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Tested {
    pub verdict: Verdict,
    /// The HTTP answer that decided it, 0 when it was something else.
    pub status: u16,
    /// How fast the first piece came, 0 = not measured.
    pub mbps: f64,
    /// Nothing answered at all (as opposed to an answer that is wrong).
    pub no_answer: bool,
    /// The audio languages its playlist says it has; most say none.
    pub langs: Vec<String>,
    pub why: String,
}

impl Tested {
    fn good(why: &str) -> Tested {
        Tested { verdict: Verdict::Good, status: 0, mbps: 0.0, no_answer: false, langs: Vec::new(), why: why.into() }
    }
    fn dead(status: u16, why: &str) -> Tested {
        Tested { verdict: Verdict::Dead, status, mbps: 0.0, no_answer: false, langs: Vec::new(), why: why.into() }
    }
    /// The trouble a dead stream is in, for [`Recovery::next`].
    pub fn trouble(&self) -> Trouble {
        Trouble::of(self.status, !self.no_answer)
    }
}

pub struct Answer {
    pub status: u16,
    pub body: Vec<u8>,
    pub ms: u64,
    /// Where redirects led: relative addresses in a playlist start here.
    pub url: String,
}

/// At most `max` bytes of `url` from byte `from`; `Err` when no answer came.
pub trait Http {
    fn get(&mut self, url: &str, from: u64, max: usize) -> Result<Answer, String>;
}

pub const PLAYLIST_MAX: usize = 2 << 20;
pub const PIECE_MAX: usize = 768 << 10;

/// Looks at a stream before the player is opened on it: its playlist answers, its first piece is video, and how fast
/// that piece comes. Only a clear "no" counts against a stream; anything not understood is left for the player to judge.
pub fn probe(http: &mut dyn Http, url: &str, dash: bool, progressive: bool) -> Tested {
    let mut langs = Vec::new();
    let t = look(http, url, dash, progressive, &mut langs).unwrap_or_else(|e| Tested { no_answer: true, ..Tested::dead(0, &format!("no answer: {e}")) });
    Tested { langs, ..t }
}

fn look(http: &mut dyn Http, url: &str, dash: bool, progressive: bool, langs: &mut Vec<String>) -> Result<Tested, String> {
    if progressive {
        return piece(http, url, 0, true, 0);
    }
    let mut a = http.get(url, 0, PLAYLIST_MAX)?;
    if a.status >= 400 {
        return Ok(Tested::dead(a.status, "playlist"));
    }
    let mut text = String::from_utf8_lossy(&a.body).into_owned();
    *langs = crate::lang::of_playlist(&text);
    if dash {
        return Ok(if text.contains("<MPD") { Tested::good("dash") } else { Tested::dead(0, "not a playlist") });
    }
    if !text.contains("#EXTM3U") {
        return Ok(if is_media(&a.body) { Tested::good("plain video") } else { Tested::dead(0, "not a playlist") });
    }
    let mut need = 0;
    if text.contains("#EXT-X-STREAM-INF") {
        let Some((bandwidth, address)) = lowest(&text, &a.url) else { return Ok(Tested::dead(0, "empty playlist")) };
        need = bandwidth;
        a = http.get(&address, 0, PLAYLIST_MAX)?;
        if a.status >= 400 {
            return Ok(Tested::dead(a.status, "quality playlist"));
        }
        text = String::from_utf8_lossy(&a.body).into_owned();
        if !text.contains("#EXTM3U") {
            return Ok(Tested::dead(0, "not a playlist"));
        }
    }
    match first_piece(&text, &a.url) {
        Some(p) => piece(http, &p.url, p.from, p.plain, need),
        None if text.contains("#EXT-X-ENDLIST") => Ok(Tested::dead(0, "empty playlist")),
        None => Ok(Tested::good("live, no pieces yet")),
    }
}

fn piece(http: &mut dyn Http, url: &str, from: u64, plain: bool, need: u64) -> Result<Tested, String> {
    let a = http.get(url, from, PIECE_MAX)?;
    if a.status >= 400 {
        return Ok(Tested::dead(a.status, "first piece"));
    }
    if a.body.is_empty() {
        return Ok(Tested::dead(0, "empty piece"));
    }
    if plain && is_web_page(&a.body) {
        return Ok(Tested::dead(0, "a web page instead of video"));
    }
    // a tiny piece says more about the round trip than about the line
    let mbps = if a.body.len() >= 128 << 10 && a.ms > 0 { a.body.len() as f64 * 8.0 / 1000.0 / a.ms as f64 } else { 0.0 };
    if need > 0 && mbps > 0.0 && mbps * 1e6 < need as f64 * 0.8 {
        return Ok(Tested { verdict: Verdict::Slow, mbps, ..Tested::good("slower than its lowest quality") });
    }
    Ok(Tested { mbps, ..Tested::good("first piece came") })
}

/// The variant of a master playlist with the least bandwidth: (bits per second, address).
fn lowest(master: &str, base: &str) -> Option<(u64, String)> {
    let mut best: Option<(u64, String)> = None;
    let mut bandwidth = None;
    for line in master.lines().map(str::trim) {
        if let Some(attrs) = line.strip_prefix("#EXT-X-STREAM-INF:") {
            let b = attrs.split(',').find_map(|a| a.trim().strip_prefix("BANDWIDTH=")).and_then(|v| v.parse().ok());
            bandwidth = Some(b.unwrap_or(0));
        } else if !line.is_empty() && !line.starts_with('#') {
            if let Some(b) = bandwidth.take() {
                if best.as_ref().is_none_or(|(least, _)| b < *least) {
                    best = Some((b, resolve(base, line)));
                }
            }
        }
    }
    best
}

struct Piece {
    url: String,
    from: u64,
    /// Not encrypted: its first bytes can be looked at.
    plain: bool,
}

fn first_piece(media: &str, base: &str) -> Option<Piece> {
    let (mut plain, mut from) = (true, 0);
    for line in media.lines().map(str::trim) {
        if line.starts_with("#EXT-X-KEY") {
            plain = line.contains("METHOD=NONE");
        } else if let Some(range) = line.strip_prefix("#EXT-X-BYTERANGE:") {
            from = range.split_once('@').and_then(|(_, at)| at.trim().parse().ok()).unwrap_or(0);
        } else if !line.is_empty() && !line.starts_with('#') {
            return Some(Piece { url: resolve(base, line), from, plain });
        }
    }
    None
}

/// The start of a TS, MP4, WebM or FLV file.
fn is_media(b: &[u8]) -> bool {
    (b.len() > 188 && b[0] == 0x47 && b[188] == 0x47) || b.get(4..8) == Some(b"ftyp") || b.starts_with(&[0x1A, 0x45]) || b.starts_with(b"FLV")
}

/// HTML or JSON where video should be. Pieces dressed up as pictures are not.
fn is_web_page(b: &[u8]) -> bool {
    let s = String::from_utf8_lossy(&b[..b.len().min(256)]).trim().to_ascii_lowercase();
    s.starts_with("<!doctype") || s.starts_with("<html") || s.starts_with("{\"")
}

fn resolve(base: &str, reference: &str) -> String {
    url::Url::parse(base).and_then(|b| b.join(reference)).map(String::from).unwrap_or_else(|_| reference.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    #[test]
    fn the_next_site_joins_when_the_newest_is_slow() {
        let s = Duration::from_secs;
        assert_eq!(joins(0, None, false), Some(s(0)));
        assert_eq!(joins(1, Some((s(1), 2000.0)), false), Some(s(2)));
        assert_eq!(joins(1, Some((s(9), 2000.0)), false), Some(s(0)));
        assert_eq!(joins(2, Some((s(1), 0.0)), false), Some(s(4)));
        assert_eq!(joins(2, Some((s(1), 0.0)), true), Some(s(0)));
        assert_eq!(joins(3, Some((s(60), 0.0)), true), None);
    }

    #[test]
    fn the_second_site_waits_for_the_usual_time() {
        assert_eq!(race_delay(0.0).as_millis(), 5000);
        assert_eq!(race_delay(4000.0).as_millis(), 6000);
        assert_eq!(race_delay(500.0).as_millis(), 2500);
        assert_eq!(race_delay(60000.0).as_millis(), 8000);
    }

    #[test]
    fn how_long_a_site_gets() {
        let s = Duration::from_secs;
        assert_eq!((limit(0.0, false), limit(12_000.0, true), limit(90_000.0, false)), (s(20), s(36), s(30)));
        assert_eq!(more(s(20), None), Some(s(5)));
        assert_eq!(more(s(40), None), None);
        assert_eq!(more(s(20), Some(s(4))), Some(s(6)));
        assert_eq!(more(s(20), Some(s(10))), None);
    }

    #[test]
    fn when_an_empty_buffer_is_the_end() {
        let s = Duration::from_secs;
        assert!(!dead(s(5), 0, true, true) && dead(s(6), 0, true, true));
        assert!(!dead(s(11), 0, false, true) && dead(s(12), 0, false, true));
        assert!(!dead(s(11), 1 << 20, true, true) && dead(s(12), 1 << 20, true, true));
        assert!(!dead(s(19), 0, false, false) && dead(s(20), 0, false, false) && dead(s(8), 0, true, false));
        assert!(!dead(s(29), 1 << 20, false, true) && dead(s(30), 1 << 20, false, true));
    }

    #[test]
    fn a_spare_at_hand_is_used_sooner() {
        let mut r = Recovery::default();
        assert_eq!(r.next(Trouble::Network, true, true, true, true), Step::Retry);
        assert_eq!(r.next(Trouble::Network, true, true, true, true), Step::Spare);
        assert_eq!(Recovery::default().next(Trouble::Refused, true, true, true, true), Step::Spare);
    }

    #[test]
    fn the_ladder_goes_from_cheap_to_dear() {
        let mut r = Recovery::default();
        let steps: Vec<Step> = (0..5).map(|_| r.next(Trouble::Network, true, true, true, false)).collect();
        assert_eq!(steps, [Step::Retry, Step::Retry, Step::Refresh, Step::Spare, Step::Spare]);
        assert_eq!(r.next(Trouble::Network, true, true, false, false), Step::GiveUp);
        r.calm(Duration::from_secs(60));
        assert_eq!(r.next(Trouble::Network, true, true, true, false), Step::Spare);
        r.calm(Recovery::CALM);
        assert_eq!(r.next(Trouble::Network, true, true, true, false), Step::Retry);
    }

    #[test]
    fn some_troubles_skip_steps() {
        assert_eq!(Recovery::default().next(Trouble::Refused, true, true, true, false), Step::Refresh);
        assert_eq!(Recovery::default().next(Trouble::Refused, true, false, true, false), Step::Spare);
        assert_eq!(Recovery::default().next(Trouble::BadData, true, true, true, false), Step::Spare);
        let mut r = Recovery::default();
        assert_eq!(r.next(Trouble::Stalled, true, true, true, false), Step::Retry);
        assert_eq!(r.next(Trouble::Stalled, true, true, true, false), Step::Refresh);
    }

    #[test]
    fn no_network_uses_nothing_up() {
        let mut r = Recovery::default();
        for _ in 0..50 {
            assert_eq!(r.next(Trouble::Network, false, true, true, false), Step::WaitForNetwork);
        }
        assert_eq!(r.next(Trouble::Network, true, true, true, false), Step::Retry);
    }

    #[test]
    fn troubles_by_status() {
        assert_eq!(Trouble::of(403, false), Trouble::Refused);
        assert_eq!(Trouble::of(410, false), Trouble::Refused);
        assert_eq!(Trouble::of(404, true), Trouble::Gone);
        assert_eq!(Trouble::of(502, false), Trouble::Gone);
        assert_eq!(Trouble::of(0, true), Trouble::BadData);
        assert_eq!(Trouble::of(0, false), Trouble::Network);
    }

    /// Pages by address: (status, body, milliseconds). Anything else does not answer.
    #[derive(Default)]
    struct Fake(HashMap<String, (u16, Vec<u8>, u64)>, Vec<(String, u64)>);
    impl Fake {
        fn page(mut self, url: &str, status: u16, body: impl AsRef<[u8]>, ms: u64) -> Self {
            self.0.insert(url.into(), (status, body.as_ref().to_vec(), ms));
            self
        }
    }
    impl Http for Fake {
        fn get(&mut self, url: &str, from: u64, max: usize) -> Result<Answer, String> {
            self.1.push((url.into(), from));
            let (status, body, ms) = self.0.get(url).cloned().ok_or("refused")?;
            Ok(Answer { status, body: body[..body.len().min(max)].to_vec(), ms, url: url.into() })
        }
    }
    fn ts(n: usize) -> Vec<u8> {
        (0..n).map(|i| if i % 188 == 0 { 0x47 } else { 1 }).collect()
    }
    const MASTER: &str = "#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=5000000,CODECS=\"a,b\"\nhi/x.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlo/x.m3u8\n";
    const MEDIA: &str = "#EXTM3U\n#EXTINF:4,\n1.ts\n#EXT-X-ENDLIST\n";

    #[test]
    fn a_working_stream_is_followed_to_its_first_piece() {
        let mut f = Fake::default().page("https://c.x/v/m.m3u8?t=1", 200, MASTER, 5).page("https://c.x/v/lo/x.m3u8", 200, MEDIA, 5).page("https://c.x/v/lo/1.ts", 200, ts(200_000), 100);
        let t = probe(&mut f, "https://c.x/v/m.m3u8?t=1", false, false);
        assert_eq!(t.verdict, Verdict::Good);
        assert!((t.mbps - 16.0).abs() < 0.1, "{t:?}");
        assert_eq!(f.1.len(), 3);
    }

    #[test]
    fn dead_and_slow_streams() {
        let on = |body: &str, piece: Option<(u16, Vec<u8>, u64)>| {
            let mut f = Fake::default().page("https://c.x/m.m3u8", 200, body, 5).page("https://c.x/lo/x.m3u8", 200, MEDIA, 5);
            if let Some((s, b, ms)) = piece {
                f = f.page("https://c.x/1.ts", s, &b, ms).page("https://c.x/lo/1.ts", s, b, ms);
            }
            probe(&mut f, "https://c.x/m.m3u8", false, false)
        };
        let refused = on(MEDIA, Some((403, vec![], 5)));
        assert_eq!((refused.verdict, refused.trouble()), (Verdict::Dead, Trouble::Refused));
        let silent = on(MEDIA, None);
        assert_eq!((silent.verdict, silent.trouble()), (Verdict::Dead, Trouble::Network));
        assert_eq!(on(MEDIA, Some((200, b"<!DOCTYPE html><p>no".to_vec(), 5))).trouble(), Trouble::BadData);
        assert_eq!(on("<html>", None).verdict, Verdict::Dead);
        assert_eq!(on("#EXTM3U\n#EXT-X-ENDLIST", None).verdict, Verdict::Dead);
        assert_eq!(on("#EXTM3U\n", None).verdict, Verdict::Good); // live, nothing out yet
        assert_eq!(on(MASTER, Some((200, ts(200_000), 4000))).verdict, Verdict::Slow); // 0.4 of the 0.8 Mbit/s it needs
    }

    #[test]
    fn byte_ranges_and_encrypted_pieces() {
        let list = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:1000@5000\nall.ts\n";
        // encrypted bytes can look like anything, also like the start of a web page
        let mut f = Fake::default().page("https://c.x/m.m3u8", 200, list, 5).page("https://c.x/all.ts", 206, "<html", 5);
        assert_eq!(probe(&mut f, "https://c.x/m.m3u8", false, false).verdict, Verdict::Good);
        assert_eq!(f.1[1], ("https://c.x/all.ts".to_string(), 5000));
    }
}
