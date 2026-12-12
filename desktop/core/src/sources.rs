//! Where sites, channels and title links come from (port of `Sources.java`).
//!
//! The app ships no sites or channels. An *index* (a JSON list; AnantPlay's own is offered in Settings) names
//! *sources*, and only the ones the user adds are downloaded, cached on disk and read.

use serde::{Deserialize, Serialize};

/// The one address built into the app: listed in Settings → Sources and added only when the user asks.
pub const INDEX: &str = "https://raw.githubusercontent.com/AnantPlay/index/main/index.json";

pub const SITES: &str = "sites";
pub const PLAYLIST: &str = "playlist";
pub const DEEPLINKS: &str = "deeplinks";
pub const EVENTS: &str = "events";

/// Sources older than this are downloaded again (12 hours, as on Android).
pub const REFRESH_SECS: u64 = 12 * 3600;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Source {
    pub id: String,
    pub name: String,
    pub description: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub url: String,
    /// A second playlist that tags each channel with its language (iptv-org's `index.language.m3u`).
    pub languages: String,
    /// The index this source was added from (empty for ones typed in by hand).
    pub index: String,
    pub adult: bool,
    #[serde(rename = "default")]
    pub is_default: bool,
}

impl Source {
    /// A type this version can read; others are shown greyed out.
    pub fn known(&self) -> bool {
        matches!(self.kind.as_str(), SITES | PLAYLIST | DEEPLINKS | EVENTS)
    }
}

fn contains(list: &[Source], url: &str) -> bool {
    list.iter().any(|s| s.url == url)
}

/// An index: JSON (`{"sources": [...]}`) or the older text list (`label|url`, `label|url|18`, `@deeplinks|url`; `#` = note).
pub fn parse_index(text: &str, index_url: &str) -> Vec<Source> {
    let mut out: Vec<Source> = Vec::new();
    let t = text.trim();
    if t.starts_with('{') {
        let Ok(v) = serde_json::from_str::<serde_json::Value>(t) else { return out };
        let Some(arr) = v.get("sources").and_then(|a| a.as_array()) else { return out };
        for o in arr {
            let Ok(mut s) = serde_json::from_value::<Source>(o.clone()) else { continue };
            s.url = s.url.trim().to_string();
            s.languages = s.languages.trim().to_string();
            if s.id.is_empty() {
                s.id = s.url.clone();
            }
            s.index = index_url.to_string();
            if crate::util::is_http(&s.url) && !contains(&out, &s.url) {
                out.push(s);
            }
        }
        return out;
    }
    for line in t.lines() {
        let line = line.trim();
        let f: Vec<&str> = line.splitn(3, '|').collect();
        if line.starts_with('#') || f.len() < 2 || !crate::util::is_http(f[1].trim()) || contains(&out, f[1].trim()) {
            continue;
        }
        let label = f[0].trim();
        let mut s = Source { url: f[1].trim().into(), id: f[1].trim().into(), index: index_url.into(), is_default: true, ..Default::default() };
        if label == "@deeplinks" {
            s.kind = DEEPLINKS.into();
        } else if label.starts_with('@') {
            continue;
        } else {
            s.kind = PLAYLIST.into();
            s.name = label.into();
            s.adult = f.len() > 2 && f[2].trim() == "18";
        }
        out.push(s);
    }
    out
}

/// Checks that a download looks like the type it should be, so a site's error page never replaces a good copy.
pub fn looks_valid(kind: &str, text: &str) -> bool {
    let t = text.trim_start();
    match kind {
        PLAYLIST => t.starts_with("#EXTM3U") || t.starts_with("#EXTINF"),
        "index" => t.starts_with('{') || t.contains("|http"),
        _ => t.starts_with('{'),
    }
}

/// The sources added from index `url` follow what it lists now: a list that moved or was renamed is updated, one it
/// dropped is removed, and while any of its 18+ lists is added a new 18+ list joins them. Returns the sources whose
/// cached files are stale, and whether anything changed.
pub fn follow(all: &mut Vec<Source>, listed: &[Source], url: &str) -> (Vec<Source>, bool) {
    let mut gone = Vec::new();
    let mut moved = false;
    let mut i = 0;
    while i < all.len() {
        if all[i].index != url {
            i += 1;
            continue;
        }
        let Some(l) = listed.iter().find(|x| x.id == all[i].id).cloned() else {
            gone.push(all.remove(i));
            moved = true;
            continue;
        };
        if l.url != all[i].url && contains(all, &l.url) {
            i += 1;
            continue;
        }
        if l.url != all[i].url {
            gone.push(all[i].clone());
            moved = true;
        }
        all[i] = l;
        i += 1;
    }
    let mature = all.iter().any(|s| s.adult && s.index == url);
    if mature {
        for l in listed {
            if l.adult && l.known() && !contains(all, &l.url) {
                all.push(l.clone());
                moved = true;
            }
        }
    }
    (gone, moved)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn json_index() {
        let j = r#"{"sources":[{"id":"sites","name":"S","type":"sites","url":"https://x/sites.json","default":true},
                   {"id":"bad","type":"sites","url":"ftp://nope"},
                   {"type":"playlist","url":"https://x/a.m3u","adult":true}]}"#;
        let l = parse_index(j, "https://idx");
        assert_eq!(l.len(), 2);
        assert_eq!(l[0].kind, SITES);
        assert!(l[0].is_default);
        assert_eq!(l[1].id, "https://x/a.m3u");
        assert!(l[1].adult);
        assert_eq!(l[1].index, "https://idx");
    }

    #[test]
    fn text_index() {
        let l = parse_index("# note\nNews|https://a/n.m3u\nX|https://a/x.m3u|18\n@deeplinks|https://a/d.json\n@other|https://a/o", "i");
        assert_eq!(l.len(), 3);
        assert_eq!(l[0].name, "News");
        assert!(l[1].adult);
        assert_eq!(l[2].kind, DEEPLINKS);
    }

    #[test]
    fn follows_moves_and_drops() {
        let a = Source { id: "a".into(), url: "https://old/a".into(), index: "i".into(), kind: SITES.into(), ..Default::default() };
        let b = Source { id: "b".into(), url: "https://b".into(), index: "i".into(), kind: SITES.into(), ..Default::default() };
        let mut all = vec![a, b];
        let listed = vec![Source { id: "a".into(), url: "https://new/a".into(), index: "i".into(), kind: SITES.into(), ..Default::default() }];
        let (gone, moved) = follow(&mut all, &listed, "i");
        assert!(moved);
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].url, "https://new/a");
        assert_eq!(gone.len(), 2);
    }

    #[test]
    fn validity() {
        assert!(looks_valid(PLAYLIST, "#EXTM3U\n"));
        assert!(!looks_valid(PLAYLIST, "<html>"));
        assert!(looks_valid(SITES, "{}"));
    }
}
