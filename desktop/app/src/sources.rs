//! Settings → Sources, the site lists, title links and IPTV channels (the disk side of `Sources.java`, `Sites.java`
//! and `Iptv.java`). Parsing lives in `anant-core`; this module downloads, caches and serves it to the UI.

use crate::net::get_text;
use crate::state::AppState;
use crate::store::{age_secs, write_atomic};
use anant_core::m3u::{self, Channel};
use anant_core::sites::{Deeplinks, SiteLists};
use anant_core::sources::{self as src, Source};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use tauri::State;

fn indexes(s: &AppState) -> Vec<String> {
    s.store.typed("indexes")
}
fn added(s: &AppState) -> Vec<Source> {
    s.store.typed("sources")
}
fn index_file(s: &AppState, url: &str) -> std::path::PathBuf {
    s.store.file_for("sources", url, ".index")
}
fn data_file(s: &AppState, x: &Source) -> std::path::PathBuf {
    s.store.file_for("sources", &x.url, if x.kind == src::PLAYLIST { ".m3u" } else { ".json" })
}
fn lang_file(s: &AppState, x: &Source) -> std::path::PathBuf {
    s.store.file_for("sources", &x.languages, ".m3u")
}

/// Downloads `url` into `path` when the answer looks like `kind`; true if the copy changed.
async fn fetch_into(s: &AppState, url: &str, path: &std::path::Path, kind: &str) -> bool {
    match get_text(s, url).await {
        Ok(text) if src::looks_valid(kind, &text) => {
            if s.store.read(path) == text {
                return false;
            }
            write_atomic(path, text.as_bytes());
            true
        }
        Ok(_) => false,
        Err(e) => {
            log::warn!("{url}: {e}");
            false
        }
    }
}

fn listed(s: &AppState, index: &str) -> Vec<Source> {
    src::parse_index(&s.store.read(&index_file(s, index)), index)
}

async fn fetch_index(s: &AppState, url: &str) -> bool {
    fetch_into(s, url, &index_file(s, url), "index").await;
    let l = listed(s, url);
    if l.is_empty() {
        return false;
    }
    let mut all = added(s);
    let (gone, _) = src::follow(&mut all, &l, url);
    for g in gone {
        let _ = std::fs::remove_file(data_file(s, &g));
    }
    s.store.set_typed("sources", &all);
    true
}

async fn fetch_source(s: &AppState, x: &Source) -> bool {
    let mut c = fetch_into(s, &x.url, &data_file(s, x), &x.kind).await;
    if !x.languages.is_empty() {
        c |= fetch_into(s, &x.languages, &lang_file(s, x), src::PLAYLIST).await;
    }
    c
}

/// Downloads indexes and sources older than 12 hours (all of them with `force`).
pub async fn refresh(s: &AppState, force: bool) -> bool {
    let max = if force { 0 } else { src::REFRESH_SECS };
    for i in indexes(s) {
        if age_secs(&index_file(s, &i)) >= max {
            fetch_index(s, &i).await;
        }
    }
    let mut changed = false;
    for x in added(s) {
        let max = if x.kind == src::EVENTS { 15 * 60 } else { max };
        if age_secs(&data_file(s, &x)) >= max {
            changed |= fetch_source(s, &x).await;
        }
    }
    changed
}

#[derive(Serialize)]
pub struct SourcesView {
    indexes: Vec<String>,
    added: Vec<Source>,
    listed: BTreeMap<String, Vec<Source>>,
    default_index: &'static str,
}

#[tauri::command]
pub fn sources_view(state: State<'_, AppState>) -> SourcesView {
    let idx = indexes(&state);
    let listed = idx.iter().map(|i| (i.clone(), listed(&state, i))).collect();
    SourcesView { indexes: idx, added: added(&state), listed, default_index: src::INDEX }
}

/// Adds an index; with `add_defaults` also the sources it marks default (the first-run "Add AnantPlay's index").
#[tauri::command]
pub async fn index_add(state: State<'_, AppState>, url: String, add_defaults: bool) -> Result<usize, String> {
    let url = url.trim().to_string();
    if !anant_core::util::is_http(&url) {
        return Err("Not a web address".into());
    }
    if !fetch_index(&state, &url).await {
        return Err("Nothing to read at that address".into());
    }
    let mut idx = indexes(&state);
    if !idx.contains(&url) {
        idx.push(url.clone());
    }
    state.store.set_typed("indexes", &idx);
    let l = listed(&state, &url);
    if add_defaults {
        let mut all = added(&state);
        for x in l.iter().filter(|x| x.is_default && x.known() && !x.adult) {
            if !all.iter().any(|a| a.url == x.url) {
                all.push(x.clone());
            }
        }
        state.store.set_typed("sources", &all);
        refresh(&state, false).await;
    }
    Ok(l.len())
}

#[tauri::command]
pub fn index_remove(state: State<'_, AppState>, url: String) {
    let idx: Vec<String> = indexes(&state).into_iter().filter(|i| *i != url).collect();
    state.store.set_typed("indexes", &idx);
    let all: Vec<Source> = added(&state).into_iter().filter(|x| x.index != url).collect();
    state.store.set_typed("sources", &all);
    let _ = std::fs::remove_file(index_file(&state, &url));
}

#[tauri::command]
pub async fn source_add(state: State<'_, AppState>, source: Source) -> Result<(), String> {
    let mut all = added(&state);
    if !all.iter().any(|a| a.url == source.url) {
        all.push(source.clone());
    }
    state.store.set_typed("sources", &all);
    fetch_source(&state, &source).await;
    Ok(())
}

#[tauri::command]
pub fn source_remove(state: State<'_, AppState>, url: String) {
    let (gone, kept): (Vec<Source>, Vec<Source>) = added(&state).into_iter().partition(|x| x.url == url);
    for g in gone {
        let _ = std::fs::remove_file(data_file(&state, &g));
    }
    state.store.set_typed("sources", &kept);
}

#[tauri::command]
pub async fn sources_refresh(state: State<'_, AppState>, force: bool) -> Result<bool, String> {
    Ok(refresh(&state, force).await)
}

// ---- sites ----

/// A site the user typed in (Home → +), kept in prefs "mySites".
#[derive(Serialize, Deserialize, Clone, Default)]
#[serde(default)]
pub struct MySite {
    pub name: String,
    pub url: String,
    pub cat: String,
}

pub fn site_lists(s: &AppState) -> SiteLists {
    let mut l = SiteLists::new();
    for x in added(s).into_iter().filter(|x| x.kind == src::SITES) {
        l.merge_json(&s.store.read(&data_file(s, &x)), x.adult);
    }
    // the user's own sites, first in their row
    let mine: Vec<MySite> = s.store.typed("mySites");
    for m in mine.iter().rev() {
        let i = anant_core::sites::ORDER.iter().position(|c| *c == m.cat).unwrap_or(5);
        let site = anant_core::sites::Site { name: m.name.clone(), url: m.url.clone(), adult: m.cat == "Adult", ..Default::default() };
        if !l.rows[i].1.iter().any(|x| x.url == site.url) {
            l.rows[i].1.insert(0, site);
        }
    }
    l.finish()
}

pub fn deeplinks(s: &AppState) -> Deeplinks {
    let mut d = Deeplinks::default();
    for x in added(s).into_iter().filter(|x| x.kind == src::DEEPLINKS) {
        d.merge_json(&s.store.read(&data_file(s, &x)));
    }
    d
}

#[tauri::command]
pub fn sites(state: State<'_, AppState>) -> Value {
    let l = site_lists(&state);
    let d = deeplinks(&state);
    let adult = state.store.bool("adult", false);
    let decorate = |list: &Vec<anant_core::sites::Site>| -> Vec<Value> {
        list.iter()
            .filter(|s| adult || !s.adult)
            .map(|s| {
                let mut v = serde_json::to_value(s).unwrap();
                v["key"] = json!(s.key());
                v["cloudflare"] = json!(d.cloudflare(&s.url));
                v["stable"] = json!(d.stable(&s.url));
                v["links"] = json!(["movie", "tv", "episode", "anime"].iter().filter(|k| d.has(&s.url, k)).collect::<Vec<_>>());
                v
            })
            .collect()
    };
    let rows: Vec<Value> = l.rows.iter().filter(|(c, _)| adult || c != "Adult").map(|(c, list)| json!({"cat": c, "sites": decorate(list)})).collect();
    let langs: BTreeMap<String, Vec<Value>> = l.languages.iter().map(|(k, v)| (k.clone(), decorate(v))).collect();
    json!({"rows": rows, "languages": langs})
}

#[tauri::command]
pub fn my_site_add(state: State<'_, AppState>, site: MySite) -> Result<(), String> {
    if !anant_core::util::is_http(&site.url) {
        return Err("Not a web address".into());
    }
    let mut mine: Vec<MySite> = state.store.typed("mySites");
    mine.retain(|m| m.url != site.url);
    let mut site = site;
    if site.name.trim().is_empty() {
        site.name = anant_core::util::host_of(&site.url);
    }
    mine.insert(0, site);
    state.store.set_typed("mySites", &mine);
    Ok(())
}

#[tauri::command]
pub fn my_site_remove(state: State<'_, AppState>, url: String) {
    let mut mine: Vec<MySite> = state.store.typed("mySites");
    mine.retain(|m| m.url != url);
    state.store.set_typed("mySites", &mine);
}

/// The title's own page on a site (by TMDB / IMDb / Kitsu id …); None means search the site for the name instead.
#[tauri::command]
pub fn deeplink(state: State<'_, AppState>, site_url: String, key: String, vars: BTreeMap<String, String>) -> Option<String> {
    deeplinks(&state).link(&site_url, &key, &vars)
}

// ---- IPTV ----

/// Your own playlists (prefs "myPlaylists": address → name), downloaded like sources.
#[derive(Serialize, Deserialize, Clone, Default)]
#[serde(default)]
pub struct MyPlaylist {
    pub url: String,
    pub name: String,
}

fn my_file(s: &AppState, url: &str) -> std::path::PathBuf {
    s.store.file_for("sources", url, ".mine.m3u")
}

#[tauri::command]
pub async fn playlist_add(state: State<'_, AppState>, url: String, name: String) -> Result<usize, String> {
    let url = url.trim().to_string();
    let text = if url.contains("/player_api.php") {
        xtream_playlist(&state, &url).await?
    } else {
        let t = get_text(&state, &url).await?;
        if src::looks_valid(src::PLAYLIST, &t) {
            t
        } else if url.to_lowercase().contains(".m3u8") || url.to_lowercase().contains(".mpd") {
            // a bare stream link becomes a playlist of one channel
            format!("#EXTM3U\n#EXTINF:-1 group-title=\"Streams\",{}\n{url}\n", if name.is_empty() { anant_core::util::host_of(&url) } else { name.clone() })
        } else {
            return Err("That address is not a playlist".into());
        }
    };
    let n = m3u::parse(&text, false).len();
    write_atomic(&my_file(&state, &url), text.as_bytes());
    let mut mine: Vec<MyPlaylist> = state.store.typed("myPlaylists");
    mine.retain(|m| m.url != url);
    mine.push(MyPlaylist { url, name });
    state.store.set_typed("myPlaylists", &mine);
    Ok(n)
}

/// Adds a Stalker portal's channels, already turned into M3U text by the UI (stalker.js).
#[tauri::command]
pub fn playlist_add_text(state: State<'_, AppState>, url: String, name: String, text: String) -> usize {
    write_atomic(&my_file(&state, &url), text.as_bytes());
    let mut mine: Vec<MyPlaylist> = state.store.typed("myPlaylists");
    mine.retain(|m| m.url != url);
    mine.push(MyPlaylist { url, name });
    state.store.set_typed("myPlaylists", &mine);
    m3u::parse(&text, false).len()
}

#[tauri::command]
pub fn playlist_remove(state: State<'_, AppState>, url: String) {
    let mut mine: Vec<MyPlaylist> = state.store.typed("myPlaylists");
    mine.retain(|m| m.url != url);
    state.store.set_typed("myPlaylists", &mine);
    let _ = std::fs::remove_file(my_file(&state, &url));
}

/// Signs in to an Xtream Codes account and turns its live channels into an M3U playlist (group = category).
async fn xtream_playlist(s: &AppState, api: &str) -> Result<String, String> {
    let login: Value = serde_json::from_str(&get_text(s, api).await?).map_err(|_| "Not an Xtream server")?;
    if login["user_info"]["auth"].as_i64() != Some(1) {
        return Err("The server refused the user name or password".into());
    }
    let formats = login["user_info"]["allowed_output_formats"].to_string();
    let ext = if formats != "null" && !formats.contains("m3u8") { "ts" } else { "m3u8" };
    let cats: Value = serde_json::from_str(&get_text(s, &format!("{api}&action=get_live_categories")).await?).unwrap_or(json!([]));
    let names: BTreeMap<String, String> = cats
        .as_array()
        .map(|a| a.iter().map(|c| (c["category_id"].as_str().unwrap_or("").to_string(), c["category_name"].as_str().unwrap_or("").to_string())).collect())
        .unwrap_or_default();
    let u = url::Url::parse(api).map_err(|e| e.to_string())?;
    let q: BTreeMap<String, String> = u.query_pairs().into_owned().collect();
    let base = format!(
        "{}/live/{}/{}/",
        &api[..api.find("/player_api.php").unwrap()],
        anant_core::util::encode(q.get("username").map(String::as_str).unwrap_or("")),
        anant_core::util::encode(q.get("password").map(String::as_str).unwrap_or(""))
    );
    let live: Value = serde_json::from_str(&get_text(s, &format!("{api}&action=get_live_streams")).await?).unwrap_or(json!([]));
    let mut out = String::from("#EXTM3U\n");
    for st in live.as_array().into_iter().flatten() {
        let cat = st["category_id"].as_str().map(str::to_string).unwrap_or_else(|| st["category_id"].to_string());
        let group = names.get(&cat).cloned().unwrap_or_else(|| "Live".into()).replace('"', "'");
        let id = st["stream_id"].as_i64().map(|i| i.to_string()).or_else(|| st["stream_id"].as_str().map(str::to_string)).unwrap_or_default();
        out.push_str(&format!(
            "#EXTINF:-1 tvg-logo=\"{}\" group-title=\"{}\",{}\n{}{}.{}\n",
            st["stream_icon"].as_str().unwrap_or(""),
            group,
            st["name"].as_str().unwrap_or("").replace('\n', " ").trim(),
            base,
            id,
            ext
        ));
    }
    Ok(out)
}

#[derive(Serialize)]
pub struct IptvView {
    channels: Vec<Channel>,
    playlists: Vec<MyPlaylist>,
}

/// Every channel: the added playlist sources (with their language lists) and your own playlists.
#[tauri::command]
pub fn iptv(state: State<'_, AppState>) -> IptvView {
    let adult_on = state.store.bool("adult", false);
    let mut channels = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for x in added(&state).into_iter().filter(|x| x.kind == src::PLAYLIST) {
        if x.adult && !adult_on {
            continue;
        }
        let mut list = m3u::parse(&state.store.read(&data_file(&state, &x)), x.adult);
        if !x.languages.is_empty() {
            let langs = m3u::languages(&state.store.read(&lang_file(&state, &x)));
            for c in &mut list {
                if let Some(l) = langs.get(&c.url) {
                    c.languages = l.clone();
                }
            }
        }
        channels.extend(list.into_iter().filter(|c| seen.insert(c.url.clone())));
    }
    let mine: Vec<MyPlaylist> = state.store.typed("myPlaylists");
    for p in &mine {
        for mut c in m3u::parse(&state.store.read(&my_file(&state, &p.url)), false) {
            if c.groups.is_empty() {
                c.groups.push(if p.name.is_empty() { "My playlists".into() } else { p.name.clone() });
            }
            if seen.insert(c.url.clone()) {
                channels.push(c);
            }
        }
    }
    let hidden: Vec<String> = state.store.typed("iptvDead");
    if state.store.bool("hideDead", true) {
        channels.retain(|c| !hidden.contains(&c.url));
    }
    IptvView { channels, playlists: mine }
}

/// The player could not open a channel: hide it (Settings can show hidden channels again).
#[tauri::command]
pub fn iptv_mark(state: State<'_, AppState>, url: String, works: bool) {
    let mut dead: Vec<String> = state.store.typed("iptvDead");
    dead.retain(|u| *u != url);
    if !works {
        dead.push(url);
    }
    state.store.set_typed("iptvDead", &dead);
}

/// The sports events of every added events source (the UI scores and sorts them).
#[tauri::command]
pub fn events(state: State<'_, AppState>) -> Vec<Value> {
    added(&state)
        .into_iter()
        .filter(|x| x.kind == src::EVENTS)
        .filter_map(|x| serde_json::from_str::<Value>(&state.store.read(&data_file(&state, &x))).ok())
        .collect()
}
