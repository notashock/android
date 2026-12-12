//! The streaming sites of the added "sites" sources, merged, plus title links (port of `Sites.java` and `Cats.java`).

use crate::util::{encode, host_of, is_http, site_name};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

/// The Home rows sites are shown in: a sites.json names them by key, the app by title, in this order.
pub const ORDER: [&str; 7] = ["Movies", "TV", "Sports", "Anime", "Live TV", "More", "Adult"];
pub const KEYS: [&str; 7] = ["movies", "tv", "sports", "anime", "live", "more", "adult"];

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Site {
    pub name: String,
    pub url: String,
    pub mirrors: Vec<String>,
    pub tags: Vec<String>,
    /// The section of its list it came from ("Stream Aggregators").
    pub group: String,
    /// The list's editors recommend it.
    pub pick: bool,
    pub index: bool,
    pub adult: bool,
}

impl Site {
    /// Its host without the ending, so a move to a new ending keeps history and picks.
    pub fn key(&self) -> String {
        site_name(&host_of(&self.url))
    }
}

/// Row title → sites, and language → sites, in display order.
#[derive(Debug, Clone, Default, Serialize)]
pub struct SiteLists {
    pub rows: Vec<(String, Vec<Site>)>,
    pub languages: BTreeMap<String, Vec<Site>>,
}

impl SiteLists {
    pub fn new() -> Self {
        SiteLists { rows: ORDER.iter().map(|c| (c.to_string(), Vec::new())).collect(), languages: BTreeMap::new() }
    }

    /// One sites.json (`{"rows": {"movies": [...]}, "languages": {"Spanish": [...]}}`) merged in; an address already there keeps its place.
    pub fn merge_json(&mut self, json: &str, adult_source: bool) {
        let Ok(v) = serde_json::from_str::<Value>(json) else { return };
        if let Some(r) = v.get("rows").and_then(Value::as_object) {
            for (i, key) in KEYS.iter().enumerate() {
                let adult = adult_source || ORDER[i] == "Adult";
                merge(r.get(*key), &mut self.rows[i].1, adult);
            }
        }
        if let Some(l) = v.get("languages").and_then(Value::as_object) {
            for (lang, arr) in l {
                merge(Some(arr), self.languages.entry(lang.clone()).or_default(), false);
            }
        }
    }

    /// Drops empty rows and languages (call once after every source is merged).
    pub fn finish(mut self) -> Self {
        self.rows.retain(|(_, l)| !l.is_empty());
        self.languages.retain(|_, l| !l.is_empty());
        self
    }

    /// Whether a site is for live sports or TV only: what plays there is not "Continue watching".
    pub fn live(&self, site_url: &str) -> bool {
        let key = site_name(&host_of(site_url));
        let mut live = false;
        for (cat, list) in &self.rows {
            if list.iter().any(|s| s.key() == key) {
                if cat != "Sports" && cat != "Live TV" {
                    return false;
                }
                live = true;
            }
        }
        live
    }
}

fn merge(arr: Option<&Value>, into: &mut Vec<Site>, adult: bool) {
    let Some(arr) = arr.and_then(Value::as_array) else { return };
    for o in arr {
        let s = |k: &str| o.get(k).and_then(Value::as_str).unwrap_or("").trim().to_string();
        let b = |k: &str| o.get(k).and_then(Value::as_bool).unwrap_or(false);
        let list = |k: &str| -> Vec<String> {
            o.get(k).and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).filter(|x| !x.is_empty()).map(str::to_string).collect()).unwrap_or_default()
        };
        let site = Site {
            name: s("name"),
            url: s("url"),
            mirrors: list("mirrors").into_iter().filter(|m| is_http(m)).collect(),
            tags: list("tags"),
            group: s("group"),
            pick: b("pick"),
            index: b("index"),
            adult: adult || b("adult"),
        };
        if site.name.is_empty() || !is_http(&site.url) || into.iter().any(|x| x.url == site.url) {
            continue;
        }
        into.push(site);
    }
}

/// Title links: host → `{movie, tv, episode, anime}` URL templates, merged from every "deeplinks" source (the first added wins a host).
#[derive(Debug, Clone, Default)]
pub struct Deeplinks {
    table: Map<String, Value>,
}

impl Deeplinks {
    pub fn merge_json(&mut self, json: &str) {
        let Ok(Value::Object(o)) = serde_json::from_str::<Value>(json) else { return };
        for (host, rules) in o {
            if !host.starts_with('@') {
                self.table.entry(format!("~{}", site_name(&host))).or_insert_with(|| rules.clone());
            }
            self.table.entry(host).or_insert(rules);
        }
    }

    /// A site's link rules by its host, else by the same name under another ending.
    fn rules(&self, site_url: &str) -> Option<&Map<String, Value>> {
        let host = host_of(site_url);
        self.table.get(&host).or_else(|| self.table.get(&format!("~{}", site_name(&host)))).and_then(Value::as_object)
    }

    pub fn has(&self, site_url: &str, key: &str) -> bool {
        self.rules(site_url).and_then(|r| r.get(key)).and_then(Value::as_str).is_some_and(|s| !s.is_empty())
    }

    /// Sites that make you pass a "verify you are human" check first; listed last.
    pub fn cloudflare(&self, site_url: &str) -> bool {
        self.rules(site_url).and_then(|r| r.get("cloudflare")).and_then(Value::as_bool).unwrap_or(false)
    }

    /// Checked to play in the app.
    pub fn stable(&self, site_url: &str) -> bool {
        self.rules(site_url).and_then(|r| r.get("stable")).and_then(Value::as_bool).unwrap_or(false)
    }

    /// A site's address of one kind (movie, tv, episode, anime) with its `{placeholders}` filled from `vars`
    /// (tmdb, imdb, season, episode, kitsu, audio …). None when the site has no such address or a value is missing.
    pub fn link(&self, site_url: &str, key: &str, vars: &BTreeMap<String, String>) -> Option<String> {
        let site = self.rules(site_url)?;
        let tpl = site.get(key)?.as_str()?;
        if tpl.is_empty() {
            return None;
        }
        let audio = site.get("audio").and_then(Value::as_object);
        let re = regex::Regex::new(r"\{(\w+)\}").unwrap();
        let mut missing = false;
        let path = re.replace_all(tpl, |c: &regex::Captures| {
            let name = &c[1];
            let mut v = vars.get(name).cloned().unwrap_or_default();
            if name == "audio" {
                if let Some(mapped) = audio.and_then(|a| a.get(&v)).and_then(Value::as_str) {
                    v = mapped.to_string();
                }
            }
            if v.is_empty() {
                missing = true;
            }
            encode(&v)
        });
        if missing {
            return None;
        }
        if path.starts_with("http") {
            return Some(path.into_owned());
        }
        let u = url::Url::parse(site_url).ok()?;
        Some(format!("{}://{}{}", u.scheme(), u.host_str()?, path))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merges_rows_in_order() {
        let mut l = SiteLists::new();
        l.merge_json(r#"{"rows":{"tv":[{"name":"B","url":"https://b.tv/"}],"movies":[{"name":"A","url":"https://a.ws/","tags":["4K"],"pick":true},{"name":"dup","url":"https://a.ws/"}],
                       "sports":[{"name":"S","url":"https://s.pro/"}]},"languages":{"Hindi":[{"name":"H","url":"https://h.in/"}]}}"#, false);
        let l = l.finish();
        assert_eq!(l.rows.iter().map(|r| r.0.as_str()).collect::<Vec<_>>(), vec!["Movies", "TV", "Sports"]);
        assert_eq!(l.rows[0].1.len(), 1);
        assert!(l.rows[0].1[0].pick);
        assert_eq!(l.languages["Hindi"][0].key(), "h");
        assert!(l.live("https://s.st/"));
        assert!(!l.live("https://a.ws/"));
    }

    #[test]
    fn fills_links() {
        let mut d = Deeplinks::default();
        d.merge_json(r#"{"site.ws":{"movie":"/movie/{tmdb}","episode":"/tv/{tmdb}/{season}/{episode}","anime":"https://x.y/{kitsu}/{audio}","audio":{"dub":"english"}}}"#);
        let mut v = BTreeMap::new();
        v.insert("tmdb".to_string(), "123".to_string());
        assert_eq!(d.link("https://site.ws/home", "movie", &v).unwrap(), "https://site.ws/movie/123");
        // another ending, same name
        assert_eq!(d.link("https://site.st/", "movie", &v).unwrap(), "https://site.st/movie/123");
        assert!(d.link("https://site.ws/", "episode", &v).is_none());
        v.insert("kitsu".into(), "9".into());
        v.insert("audio".into(), "dub".into());
        assert_eq!(d.link("https://site.ws/", "anime", &v).unwrap(), "https://x.y/9/english");
        assert!(d.has("https://site.ws", "movie"));
    }
}
