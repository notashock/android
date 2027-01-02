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

/// How many of them fit in this much free memory (MB): a page with a player takes up to some 300.
pub fn room(free: u64) -> usize {
    match free {
        0..=900 => 1,
        901..=1800 => 2,
        _ => LANES,
    }
}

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
    /// The audio languages written in its first piece. Many encoders write "English" into everything, so these only
    /// count for a language, never against it ([`Tested::speaks`]).
    pub spoken: Vec<String>,
    /// What its first piece holds, when that can be told.
    pub holds: Option<Tracks>,
    /// A master playlist: it names the qualities, and the sound when that is a stream of its own.
    pub master: bool,
    pub why: String,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Tracks {
    pub video: bool,
    pub audio: bool,
}

impl Tested {
    fn good(why: &str) -> Tested {
        Tested { verdict: Verdict::Good, status: 0, mbps: 0.0, no_answer: false, langs: Vec::new(), spoken: Vec::new(), holds: None, master: false, why: why.into() }
    }
    fn dead(status: u16, why: &str) -> Tested {
        Tested { verdict: Verdict::Dead, status, mbps: 0.0, no_answer: false, langs: Vec::new(), spoken: Vec::new(), holds: None, master: false, why: why.into() }
    }
    /// Its sound is in this language, as far as can be told. `pressed`: the page's button for it was pressed. `assumed`:
    /// the site or the title is in that language, so a playlist that does not say is taken for it.
    pub fn speaks(&self, code: &str, pressed: bool, assumed: bool) -> bool {
        let has = |list: &[String]| list.iter().any(|l| l == code);
        // a playlist with one language may have it wrong; one that lists several without it does not have it
        has(&self.langs) || has(&self.spoken) || pressed && self.langs.len() < 2 || assumed && self.langs.is_empty()
    }
    /// A picture for sure, and for sure no sound with it: one quality of a stream whose sound comes apart.
    pub fn silent(&self) -> bool {
        self.holds == Some(Tracks { video: true, audio: false })
    }
    /// The sound that belongs to such a picture.
    pub fn sound_only(&self) -> bool {
        !self.master && self.holds == Some(Tracks { video: false, audio: true })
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
const HEADER_MAX: usize = 64 << 10;

/// Looks at a stream before the player is opened on it: its playlist answers, its first piece is video, and how fast
/// that piece comes. Only a clear "no" counts against a stream; anything not understood is left for the player to judge.
pub fn probe(http: &mut dyn Http, url: &str, dash: bool, progressive: bool) -> Tested {
    let mut langs = Vec::new();
    let t = look(http, url, dash, progressive, &mut langs).unwrap_or_else(|e| Tested { no_answer: true, ..Tested::dead(0, &format!("no answer: {e}")) });
    Tested { langs, ..t }
}

/// A master playlist names a language, but its sound is a stream of its own: whether that one really comes. True when the
/// playlist has no such stream, or cannot be read again: then there is nothing against it.
pub fn voice(http: &mut dyn Http, master: &str, code: &str) -> bool {
    let Ok(a) = http.get(master, 0, PLAYLIST_MAX) else { return true };
    let text = String::from_utf8_lossy(&a.body).into_owned();
    match crate::lang::sound_of(&text, code) {
        Some(uri) => probe(http, &resolve(&a.url, &uri), false, false).verdict != Verdict::Dead,
        None => true,
    }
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
    let (master, mut apart) = (text.contains("#EXT-X-STREAM-INF"), false);
    if master {
        apart = text.lines().any(|l| l.starts_with("#EXT-X-MEDIA:") && l.contains("TYPE=AUDIO") && l.contains("URI="));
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
        Some(p) => {
            let mut t = piece(http, &p.url, p.from, p.plain, need)?;
            t.master = master;
            if apart {
                t.holds = None; // the pieces are silent, the stream is not
            } else if let (None, true, Some((url, from))) = (t.holds, p.plain && t.verdict != Verdict::Dead, header(&text, &a.url)) {
                // MP4 pieces: what they hold is written in a file of its own. No answer there says nothing
                if let Some(a) = http.get(&url, from, HEADER_MAX).ok().filter(|a| a.status < 400) {
                    (t.holds, t.spoken) = (tracks(&a.body), spoken(&a.body));
                }
            }
            Ok(t)
        }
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
    let (holds, spoken) = if plain { (tracks(&a.body), spoken(&a.body)) } else { (None, Vec::new()) };
    // a tiny piece says more about the round trip than about the line
    let mbps = if a.body.len() >= 128 << 10 && a.ms > 0 { a.body.len() as f64 * 8.0 / 1000.0 / a.ms as f64 } else { 0.0 };
    if need > 0 && mbps > 0.0 && mbps * 1e6 < need as f64 * 0.8 {
        return Ok(Tested { verdict: Verdict::Slow, mbps, holds, spoken, ..Tested::good("slower than its lowest quality") });
    }
    Ok(Tested { mbps, holds, spoken, ..Tested::good("first piece came") })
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

/// A master playlist for a picture and the sound that belongs to it.
pub fn joined(picture: &str, sound: &[String]) -> String {
    let mut out = "#EXTM3U\n".to_string();
    for (i, s) in sound.iter().enumerate() {
        out += &format!("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Audio {}\",DEFAULT={},AUTOSELECT=YES,URI=\"{s}\"\n", i + 1, if i == 0 { "YES" } else { "NO" });
    }
    out + &format!("#EXT-X-STREAM-INF:BANDWIDTH=4000000,AUDIO=\"a\"\n{picture}\n")
}

/// The header MP4 pieces share (`#EXT-X-MAP`): its address, and where it begins there.
fn header(media: &str, base: &str) -> Option<(String, u64)> {
    let line = media.lines().find(|l| l.starts_with("#EXT-X-MAP:"))?;
    let value = |name: &str| line.split_once(&format!("{name}=\"")).and_then(|(_, rest)| rest.split('"').next());
    let from = value("BYTERANGE").and_then(|r| r.split_once('@')).and_then(|(_, at)| at.parse().ok()).unwrap_or(0);
    Some((resolve(base, value("URI")?), from))
}

/// Which tracks a piece holds: MPEG-TS, the header of an MP4, or plain AAC and MP3. `None` when that is not certain.
pub fn tracks(b: &[u8]) -> Option<Tracks> {
    if b.starts_with(b"ID3") || (b.len() > 2 && b[0] == 0xFF && b[1] & 0xE0 == 0xE0 && b[1] & 0x06 != 0x06) {
        return Some(Tracks { video: false, audio: true });
    }
    let has = |what: &[u8]| b.windows(what.len()).any(|w| w == what);
    if b.get(4..8) == Some(b"ftyp") || b.get(4..8) == Some(b"moov") {
        // "hdlr", its version and flags and four empty bytes, then the kind of track
        let handler = |kind: &[u8]| b.windows(16).any(|w| &w[..4] == b"hdlr" && &w[12..] == kind);
        let t = Tracks { video: handler(b"vide"), audio: handler(b"soun") };
        // a header that is cut off may hold more; "encrypted" tracks are still told apart by their handler
        return (has(b"moov") && (t.video || t.audio) && (has(b"mvex") || t.video && t.audio)).then_some(t);
    }
    let mut t = Tracks::default();
    for (kind, _) in streams(b)? {
        match kind {
            0x01 | 0x02 | 0x10 | 0x1B | 0x24 | 0x33 | 0xDB => t.video = true,
            0x03 | 0x04 | 0x0F | 0x11 | 0x1C | 0x81 | 0x87 | 0xCF => t.audio = true,
            0x15 => {} // tags
            _ => return None, // it may be sound of another kind
        }
    }
    (t.video || t.audio).then_some(t)
}

/// The languages a piece says its sound is in: a tag per stream in MPEG-TS, per track in the header of an MP4.
pub fn spoken(b: &[u8]) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut add = |tag: &[u8]| {
        let c = crate::lang::code(&String::from_utf8_lossy(tag));
        if !c.is_empty() && !out.contains(&c) {
            out.push(c);
        }
    };
    if b.get(4..8) == Some(b"ftyp") || b.get(4..8) == Some(b"moov") {
        // each track: "mdhd" with the language as three times five bits, then "hdlr" with its kind
        let mut tag: Option<[u8; 3]> = None;
        for (i, w) in b.windows(4).enumerate() {
            if w == b"mdhd" {
                let at = i + 4 + if b.get(i + 4) == Some(&1) { 32 } else { 20 };
                tag = b.get(at..at + 2).map(|l| u16::from(l[0]) << 8 | u16::from(l[1])).map(|l| [10, 5, 0].map(|s| (l >> s & 31) as u8 + 0x60));
            } else if w == b"hdlr" && b.get(i + 12..i + 16) == Some(b"soun") {
                if let Some(t) = tag.take() {
                    add(&t);
                }
            }
        }
        return out;
    }
    for (kind, mut tags) in streams(b).unwrap_or_default() {
        if matches!(kind, 0x01 | 0x02 | 0x10 | 0x1B | 0x24 | 0x33 | 0xDB) {
            continue;
        }
        while let [tag, len, rest @ ..] = tags {
            let (body, next) = rest.split_at((*len as usize).min(rest.len()));
            if *tag == 0x0A {
                body.chunks_exact(4).for_each(|l| add(&l[..3]));
            }
            tags = next;
        }
    }
    out
}

/// The streams in a piece of MPEG-TS: each one's kind, and what else is said of it.
fn streams(b: &[u8]) -> Option<Vec<(u8, &[u8])>> {
    // packets of 188 bytes; some sites put the header of a picture before the first
    let first = (0..b.len().min(64 << 10)).find(|&i| (0..4).all(|n| b.get(i + n * 188) == Some(&0x47)))?;
    let mut table = None;
    for p in b[first..].chunks_exact(188) {
        let id = u16::from(p[1] & 0x1F) << 8 | u16::from(p[2]);
        if p[0] != 0x47 || p[1] & 0x40 == 0 || p[3] & 0x10 == 0 || !(id == 0 || Some(id) == table) {
            continue;
        }
        let skip = 4 + if p[3] & 0x20 != 0 { 1 + usize::from(p[4]) } else { 0 };
        let s = p.get(skip + 1 + usize::from(*p.get(skip)?)..)?; // the section
        let end = 3 + (usize::from(*s.get(1)? & 0x0F) << 8 | usize::from(*s.get(2)?));
        let s = s.get(..end.checked_sub(4)?)?; // one that goes on in the next packet is rare, and left alone
        if id == 0 {
            let program = s.get(8..)?.chunks_exact(4).find(|e| e[0] != 0 || e[1] != 0)?;
            table = Some(u16::from(program[2] & 0x1F) << 8 | u16::from(program[3]));
            continue;
        }
        let mut out = Vec::new();
        let mut at = 12 + (usize::from(*s.get(10)? & 0x0F) << 8 | usize::from(*s.get(11)?));
        while let Some(e) = s.get(at..at + 5) {
            let end = at + 5 + (usize::from(e[3] & 0x0F) << 8 | usize::from(e[4]));
            out.push((e[0], s.get(at + 5..end).unwrap_or_default()));
            at = end;
        }
        return Some(out);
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

    /// A real TS file: a program table, and a map with these kinds of streams.
    fn ts_of(kinds: &[u8]) -> Vec<u8> {
        let packet = |id: u16, section: Vec<u8>| {
            let mut p = vec![0x47, 0x40 | (id >> 8) as u8, id as u8, 0x10, 0];
            p.extend(section);
            p.resize(188, 0xFF);
            p
        };
        let pat = vec![0, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xF0, 0x00, 0, 0, 0, 0];
        let mut pmt = vec![2, 0xB0, (13 + 5 * kinds.len()) as u8, 0, 1, 0xC1, 0, 0, 0xE1, 0, 0xF0, 0];
        for (i, k) in kinds.iter().enumerate() {
            pmt.extend([*k, 0xE1, i as u8, 0xF0, 0]);
        }
        pmt.extend([0; 4]);
        [packet(0, pat), packet(0x1000, pmt), ts(188 * 4)].concat()
    }

    #[test]
    fn what_a_piece_holds() {
        let t = |video, audio| Some(Tracks { video, audio });
        assert_eq!(tracks(&ts_of(&[0x1B])), t(true, false));
        assert_eq!(tracks(&ts_of(&[0x1B, 0x0F])), t(true, true));
        assert_eq!(tracks(&ts_of(&[0x0F])), t(false, true));
        assert_eq!(tracks(&ts_of(&[0x1B, 0x06])), None); // may be AC-3
        assert_eq!(tracks(&[b"\x89PNG\r\n....IEND".to_vec(), ts_of(&[0x24])].concat()), t(true, false));
        assert_eq!(tracks(&ts(20_000)), None);
        assert_eq!(tracks(b"ID3\x04 and so on"), t(false, true));
        let mp4 = |kinds: &[&str]| format!("\0\0\0\x18ftypiso6....moov{}mvex", kinds.iter().map(|k| format!("hdlr\0\0\0\0\0\0\0\0{k}")).collect::<String>());
        assert_eq!(tracks(mp4(&["vide"]).as_bytes()), t(true, false));
        assert_eq!(tracks(mp4(&["soun"]).as_bytes()), t(false, true));
        assert_eq!(tracks(mp4(&["vide", "soun"]).as_bytes()), t(true, true));
    }

    #[test]
    fn a_piece_says_its_language() {
        // the map of a TS file with a picture, and a sound marked "hin"
        let mut b = ts_of(&[0x1B, 0x0F]);
        let map = 188 + 5;
        b[map + 2] += 6;
        let end = map + 12 + 10;
        b[end - 1] = 6;
        b[end..end + 6].copy_from_slice(&[0x0A, 4, b'h', b'i', b'n', 0]);
        assert_eq!((spoken(&b), tracks(&b)), (vec!["hi".to_string()], Some(Tracks { video: true, audio: true })));
        assert!(spoken(&ts_of(&[0x1B, 0x0F])).is_empty());
        let track = |kind: &str, lang: &[u8; 3]| {
            let l = lang.iter().fold(0u16, |n, c| n << 5 | u16::from(c - 0x60));
            [b"mdhd".as_slice(), &[0; 20], &l.to_be_bytes(), b"\0\0....hdlr", &[0; 8], kind.as_bytes()].concat()
        };
        let mp4 = [b"\0\0\0\x18ftypiso6....moov".to_vec(), track("vide", b"eng"), track("soun", b"tam"), track("soun", b"und")].concat();
        assert_eq!(spoken(&mp4), ["ta"]);
    }

    #[test]
    fn a_language_whose_sound_does_not_come() {
        let master = MASTER.replace("#EXTM3U\n", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Hindi\",LANGUAGE=\"hi\",URI=\"hi.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Tamil\",URI=\"ta.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\"\n");
        let mut f = Fake::default().page("https://c.x/m.m3u8", 200, &master, 5).page("https://c.x/hi.m3u8", 200, MEDIA, 5).page("https://c.x/1.ts", 200, ts(20_000), 5).page("https://c.x/ta.m3u8", 404, "", 5);
        assert!(voice(&mut f, "https://c.x/m.m3u8", "hi") && voice(&mut f, "https://c.x/m.m3u8", "en"));
        assert!(!voice(&mut f, "https://c.x/m.m3u8", "ta"));
    }

    #[test]
    fn fewer_pages_when_memory_is_short() {
        assert_eq!([0, 900, 1500, 4000].map(room), [1, 1, 2, LANES]);
    }

    #[test]
    fn when_a_stream_counts_as_in_the_language() {
        let t = |langs: &[&str], spoken: &[&str]| Tested { langs: langs.iter().map(|s| s.to_string()).collect(), spoken: spoken.iter().map(|s| s.to_string()).collect(), ..Tested::good("") };
        assert!(t(&["en", "hi"], &[]).speaks("hi", false, false) && t(&[], &["hi"]).speaks("hi", false, false));
        assert!(!t(&[], &[]).speaks("hi", false, false) && t(&[], &["en"]).speaks("hi", true, false) && t(&["en"], &[]).speaks("hi", true, false));
        assert!(!t(&["en", "ta"], &[]).speaks("hi", true, true) && t(&[], &["en"]).speaks("hi", false, true) && !t(&["en"], &[]).speaks("hi", false, true));
    }

    #[test]
    fn a_picture_without_its_sound_is_noticed() {
        let on = |list: &str| {
            let mut f = Fake::default().page("https://c.x/m.m3u8", 200, list, 5).page("https://c.x/hi/x.m3u8", 200, MEDIA, 5).page("https://c.x/lo/x.m3u8", 200, MEDIA, 5);
            f = f.page("https://c.x/1.ts", 200, ts_of(&[0x1B]), 5).page("https://c.x/lo/1.ts", 200, ts_of(&[0x1B]), 5).page("https://c.x/1.m4s", 200, "....moof", 5);
            f = f.page("https://c.x/i.mp4", 200, "\0\0\0\x18ftypiso6....moovhdlr\0\0\0\0\0\0\0\0videmvex", 5);
            probe(&mut f, "https://c.x/m.m3u8", false, false)
        };
        assert!(on(MEDIA).silent());
        assert!(on("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"700@0\"\n#EXTINF:4,\n1.m4s\n").silent());
        assert!(!on("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\n1.ts\n").silent());
        assert!(on(MASTER).silent());
        assert!(!on(&MASTER.replace("#EXTM3U\n", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"a.m3u8\"\n")).silent());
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
