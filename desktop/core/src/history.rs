//! "Continue watching": the last title opened on each site, newest first, with where the player left off
//! (port of `History.java`, simplified: one entry per title, keyed by its cleaned name).

use regex::Regex;
use serde::{Deserialize, Serialize};
use std::sync::OnceLock;

pub const MAX: usize = 60;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct Entry {
    pub title: String,
    /// The site's name ("7Movies") and home address.
    pub site: String,
    pub site_url: String,
    /// The page the title was played from: reopening it lets the site pick the next episode.
    pub url: String,
    pub image: String,
    /// "S1 E2" when the page or address says so.
    pub episode: String,
    /// Unix seconds when it was last played.
    pub time: u64,
    /// Where the player left off and the video's length, in seconds; 0 = from the start.
    pub pos: f64,
    pub dur: f64,
    /// Watched to the credits.
    pub done: bool,
    /// The catalog title (Cinemeta id, "movie" / "series") when it was played from a title page.
    pub id: String,
    #[serde(rename = "type")]
    pub kind: String,
    /// The last stream played: IPTV channels and direct links resume from it without the site.
    pub stream: String,
}

impl Entry {
    /// 0..1 of the way through, for the progress bar on the card.
    pub fn progress(&self) -> f64 {
        if self.dur > 0.0 {
            (self.pos / self.dur).clamp(0.0, 1.0)
        } else {
            0.0
        }
    }
}

fn re(cell: &'static OnceLock<Regex>, pat: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pat).unwrap())
}

/// Episode in a title or address: (season, episode).
pub fn episode_of(text: &str) -> Option<(u32, u32)> {
    static T: OnceLock<Regex> = OnceLock::new();
    static U: OnceLock<Regex> = OnceLock::new();
    let t = re(&T, r"(?i)\bS(\d{1,2})\s*[:.x-]?\s*E(\d{1,4})\b|Season\s*(\d{1,3})\W*Episode\s*(\d{1,5})");
    if let Some(c) = t.captures(text) {
        let s = c.get(1).or(c.get(3))?.as_str().parse().ok()?;
        let e = c.get(2).or(c.get(4))?.as_str().parse().ok()?;
        return Some((s, e));
    }
    let u = re(&U, r"(?i)/(?:tv|series|show)/[^/?#]+/(\d{1,2})/(\d{1,4})(?:[/?#]|$)");
    let c = u.captures(text)?;
    Some((c[1].parse().ok()?, c[2].parse().ok()?))
}

/// A page title cleaned for display and matching: no "(2024)", no "S1 E2", no "Watch … online free" tail.
pub fn clean_title(raw: &str) -> String {
    static YEAR: OnceLock<Regex> = OnceLock::new();
    static EP: OnceLock<Regex> = OnceLock::new();
    static JUNK: OnceLock<Regex> = OnceLock::new();
    static WATCH: OnceLock<Regex> = OnceLock::new();
    let mut t = raw.trim().to_string();
    // "Title | Site" / "Title - Site": the site's name is the last part
    for sep in [" | ", " – ", " - "] {
        if let Some(i) = t.rfind(sep) {
            if i > 2 {
                t.truncate(i);
            }
        }
    }
    t = re(&WATCH, r"(?i)^watch\s+").replace(&t, "").to_string();
    t = re(&JUNK, r"(?i)\s+(online|free|hd|streaming|full movie|for free|eng(lish)? sub(bed)?|subbed|dubbed)\b.*$").replace(&t, "").to_string();
    t = re(&EP, r"(?i)\b(S\d{1,2}\s*[:.x-]?\s*E\d{1,4}|Season\s*\d{1,3}\W*Episode\s*\d{1,5}|(Episode|Ep\.?)\s*\d{1,5})\b").replace_all(&t, "").to_string();
    t = re(&YEAR, r"\s*[(\[]\d{4}[)\]]\s*$").replace(&t, "").to_string();
    t.trim_matches(|c: char| c.is_whitespace() || ":,|–-".contains(c)).to_string()
}

/// The key two titles are the same by: lower case, letters and digits only.
pub fn same(title: &str) -> String {
    title.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

/// Puts `e` first, replacing the older copy of the same title (keeping its catalog id and image if the new one has none).
pub fn upsert(list: &mut Vec<Entry>, mut e: Entry) {
    let key = same(&e.title);
    if let Some(i) = list.iter().position(|x| same(&x.title) == key) {
        let old = list.remove(i);
        if e.id.is_empty() {
            e.id = old.id;
            e.kind = old.kind;
        }
        if e.image.is_empty() {
            e.image = old.image;
        }
        // a new episode starts from the beginning; the same one keeps its place until the player reports
        if e.pos == 0.0 && e.episode == old.episode && !old.done {
            e.pos = old.pos;
            e.dur = old.dur;
        }
    }
    list.insert(0, e);
    list.truncate(MAX);
}

/// The player reported where it is: watched past 95 % (or within 2 minutes of the end) counts as done.
pub fn record_position(list: &mut [Entry], title: &str, pos: f64, dur: f64, now: u64) {
    let key = same(title);
    if let Some(e) = list.iter_mut().find(|x| same(&x.title) == key) {
        e.dur = dur;
        e.done = dur > 0.0 && (pos / dur > 0.95 || dur - pos < 120.0 && dur > 600.0);
        e.pos = if e.done { 0.0 } else { pos };
        e.time = now;
    }
}

/// Where to start playing a title again (seconds), if it was left part-way.
pub fn resume_at(list: &[Entry], title: &str, episode: &str) -> f64 {
    let key = same(title);
    list.iter()
        .find(|x| same(&x.title) == key && x.episode == episode && !x.done && x.pos > 30.0)
        .map(|x| x.pos - 3.0) // a few seconds back, to pick the thread up again
        .unwrap_or(0.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleans_titles() {
        assert_eq!(clean_title("Watch Anora (2024) Online Free | 7Movies"), "Anora");
        assert_eq!(clean_title("The Bear S2 E3 - Site"), "The Bear");
        assert_eq!(episode_of("The Bear S02E03"), Some((2, 3)));
        assert_eq!(episode_of("https://x/tv/123/1/4"), Some((1, 4)));
        assert_eq!(episode_of("Movie"), None);
    }

    #[test]
    fn upsert_and_resume() {
        let mut l = Vec::new();
        upsert(&mut l, Entry { title: "Anora".into(), id: "tt1".into(), ..Default::default() });
        upsert(&mut l, Entry { title: "Other".into(), ..Default::default() });
        record_position(&mut l, "Anora", 1200.0, 8000.0, 5);
        upsert(&mut l, Entry { title: "anora".into(), ..Default::default() });
        assert_eq!(l.len(), 2);
        assert_eq!(l[0].id, "tt1");
        assert_eq!(l[0].pos, 1200.0);
        assert_eq!(resume_at(&l, "ANORA", ""), 1197.0);
        record_position(&mut l, "Anora", 7990.0, 8000.0, 6);
        assert!(l[0].done);
        assert_eq!(resume_at(&l, "Anora", ""), 0.0);
    }
}
