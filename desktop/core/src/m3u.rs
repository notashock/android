//! IPTV playlists: M3U parsing and Xtream Codes accounts (port of the parsing half of `Iptv.java`).

use serde::Serialize;
use std::collections::HashMap;

#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct Channel {
    pub name: String,
    pub url: String,
    pub logo: String,
    /// The playlist's `group-title`, split on `;` ("News;General").
    pub groups: Vec<String>,
    /// Two-letter country from `tvg-id` ("bbc.uk" → "UK").
    pub country: String,
    /// Languages from the languages playlist, when the source has one.
    pub languages: Vec<String>,
    pub referrer: String,
    pub user_agent: String,
    pub adult: bool,
}

/// The text after the last comma that is outside quotes (logo URLs can hold commas).
fn name(line: &str) -> String {
    let mut quoted = false;
    let mut comma = None;
    for (i, ch) in line.char_indices() {
        if ch == '"' {
            quoted = !quoted;
        } else if ch == ',' && !quoted {
            comma = Some(i);
        }
    }
    comma.map(|i| line[i + 1..].trim().to_string()).unwrap_or_default()
}

fn attr(line: &str, key: &str) -> String {
    let k = format!("{key}=\"");
    let mut from = 0;
    while let Some(off) = line[from..].find(&k) {
        let i = from + off;
        if i > 0 && line.as_bytes()[i - 1] != b' ' {
            from = i + 1;
            continue;
        }
        let start = i + k.len();
        return line[start..].find('"').map(|e| line[start..start + e].to_string()).unwrap_or_default();
    }
    String::new()
}

/// Some playlists leave ad-server macros in the link (`cb=[CACHEBUSTER]`); the server wants those gone.
fn clean(u: &str) -> String {
    let Some(q) = u.find('?') else { return u.to_string() };
    if !u[q..].contains('[') {
        return u.to_string();
    }
    let mut out = u[..q].to_string();
    let mut sep = '?';
    for p in u[q + 1..].split('&') {
        let v = p.split_once('=').map(|x| x.1).unwrap_or("");
        if v.starts_with('[') && v.ends_with(']') {
            continue;
        }
        out.push(sep);
        out.push_str(p);
        sep = '&';
    }
    out
}

pub fn parse(text: &str, adult: bool) -> Vec<Channel> {
    let mut out = Vec::new();
    let mut c: Option<Channel> = None;
    for raw in text.lines() {
        let line = raw.trim();
        if line.starts_with("#EXTINF") {
            let mut ch = Channel { adult, name: name(line), logo: attr(line, "tvg-logo"), user_agent: attr(line, "http-user-agent"), referrer: attr(line, "http-referrer"), ..Default::default() };
            let id = attr(line, "tvg-id");
            if let Some(dot) = id.rfind('.') {
                let cc = id[dot + 1..].split('@').next().unwrap_or("");
                if cc.len() == 2 {
                    ch.country = cc.to_uppercase();
                }
            }
            let group = if adult { "Mature".to_string() } else { attr(line, "group-title") };
            ch.groups = group.split(';').map(str::trim).filter(|g| !g.is_empty() && *g != "Undefined").map(str::to_string).collect();
            c = Some(ch);
        } else if let (Some(ch), true) = (c.as_mut(), line.starts_with("#EXTVLCOPT:")) {
            if let Some(i) = line.find("http-referrer=") {
                ch.referrer = line[i + 14..].to_string();
            } else if let Some(i) = line.find("http-user-agent=") {
                ch.user_agent = line[i + 16..].to_string();
            }
        } else if !line.is_empty() && !line.starts_with('#') {
            if let Some(mut ch) = c.take() {
                // A name with no letter in it ("", "#00054", "1234") is not a channel anyone can pick
                let named = ch.name.chars().any(char::is_alphabetic);
                if line.starts_with("http") && named {
                    ch.url = clean(line);
                    out.push(ch);
                }
            }
        }
    }
    out
}

/// Stream URL → languages, from a playlist grouped by language (iptv-org's `index.language.m3u`).
pub fn languages(m3u: &str) -> HashMap<String, Vec<String>> {
    let mut out: HashMap<String, Vec<String>> = HashMap::new();
    let mut group: Option<String> = None;
    for line in m3u.lines().map(str::trim) {
        if line.starts_with("#EXTINF") {
            let g = attr(line, "group-title");
            group = if g.is_empty() { None } else { Some(g) };
        } else if !line.is_empty() && !line.starts_with('#') {
            if let Some(g) = group.take() {
                for x in g.split(';').filter(|x| !x.is_empty() && *x != "Undefined") {
                    out.entry(clean(line)).or_default().push(x.to_string());
                }
            }
        }
    }
    out
}

/// The Xtream Codes API address of an account (server, user name, password).
pub fn xtream_url(server: &str, user: &str, pass: &str) -> String {
    let re = regex::Regex::new(r"/+(player_api\.php.*|get\.php.*)?$").unwrap();
    let mut base = re.replace(server.trim(), "").to_string();
    if !crate::util::is_http(&base) {
        base = format!("http://{base}"); // most providers serve plain http on a port
    }
    format!("{base}/player_api.php?username={}&password={}", crate::util::encode(user.trim()), crate::util::encode(pass.trim()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_channels() {
        let m = "#EXTM3U\n#EXTINF:-1 tvg-id=\"bbc1.uk\" tvg-logo=\"https://l/a,b.png\" group-title=\"News;General\",BBC One\n#EXTVLCOPT:http-referrer=https://r/\nhttps://s/bbc.m3u8?cb=[CACHEBUSTER]&k=1\n#EXTINF:-1,1234\nhttps://s/x.m3u8\n#EXTINF:-1 group-title=\"Undefined\",Plain\nhttps://s/p.m3u8\n";
        let c = parse(m, false);
        assert_eq!(c.len(), 2);
        assert_eq!(c[0].name, "BBC One");
        assert_eq!(c[0].logo, "https://l/a,b.png");
        assert_eq!(c[0].groups, vec!["News", "General"]);
        assert_eq!(c[0].country, "UK");
        assert_eq!(c[0].referrer, "https://r/");
        assert_eq!(c[0].url, "https://s/bbc.m3u8?k=1");
        assert!(c[1].groups.is_empty());
    }

    #[test]
    fn language_map() {
        let l = languages("#EXTINF:-1 group-title=\"Hindi;English\",A\nhttps://a\n#EXTINF:-1 group-title=\"Undefined\",B\nhttps://b\n");
        assert_eq!(l["https://a"], vec!["Hindi", "English"]);
        assert!(!l.contains_key("https://b"));
    }

    #[test]
    fn xtream() {
        assert_eq!(xtream_url("host:8080/get.php?x", "u", "p w"), "http://host:8080/player_api.php?username=u&password=p%20w");
    }
}
