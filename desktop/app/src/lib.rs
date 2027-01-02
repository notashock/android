//! AnantPlay for Windows. `main.rs` only calls [`run`]; everything lives in the library so it can be tested.
//!
//! Module map (Android class it ports in brackets):
//! - `browser`   the site window, stream sniffing, ad block            [WebActivity, Sniffer, AdBlock]
//! - `player`    AnantPlayer = mpv over JSON IPC, history, skips        [PlayerActivity, History, Skips]
//! - `sources`   Settings → Sources, site lists, title links, IPTV     [Sources, Sites, Iptv]
//! - `downloads` HLS/DASH → MP4 with ffmpeg                             [Downloads]
//! - `cast`      DLNA and Chromecast, with a header-adding relay        [Cast, Dlna, Chromecast]
//! - `warp`      Cloudflare WARP helper as a local proxy                [Warp]
//! - `update`    newer releases on GitHub, and installing them         [Update]
//! - `net`       the app's own HTTP (catalog, sync), cached            [Catalog.get, Warp.open]
//! - `store`     settings and files on disk                             [SharedPreferences]

pub mod browser;
pub mod cast;
pub mod downloads;
pub mod finder;
pub mod net;
pub mod player;
pub mod probe;
pub mod race;
pub mod ranking;
pub mod sources;
pub mod state;
pub mod store;
pub mod update;
pub mod warp;

use serde_json::{json, Map, Value};
use state::AppState;
use tauri::{AppHandle, Manager, State};

#[tauri::command]
fn prefs_get(state: State<'_, AppState>) -> Map<String, Value> {
    state.store.all()
}

#[tauri::command]
fn prefs_set(state: State<'_, AppState>, key: String, value: Value) {
    state.store.set(&key, value);
}

#[tauri::command]
fn app_info(app: AppHandle, state: State<'_, AppState>) -> Value {
    json!({
        "version": app.package_info().version.to_string(),
        "dataDir": state.store.dir,
        "adblockHosts": state.block.read().len(),
        "warp": state.warp(),
    })
}

/// Loads the bundled-or-cached ad blocklist and refreshes it weekly in the background.
async fn load_blocklist(app: AppHandle) {
    let state = app.state::<AppState>();
    let file = state.store.dir.join("blocklist.txt");
    let text = state.store.read(&file);
    if !text.is_empty() {
        state.block.write().add_text(&text);
    }
    if store::age_secs(&file) < anant_core::adblock::WEEK_SECS {
        return;
    }
    // The list there is stays if every mirror fails; tried again on the next start
    'mirrors: for mirror in anant_core::adblock::MIRRORS {
        let mut fresh = anant_core::adblock::Blocklist::default();
        for list in anant_core::adblock::LISTS {
            let url = format!("{mirror}{list}");
            match net::get_text(&state, &url).await {
                Ok(t) => fresh.add_text(&t),
                Err(e) => {
                    log::warn!("blocklist {url}: {e}");
                    continue 'mirrors;
                }
            }
        }
        if fresh.len() >= anant_core::adblock::ENOUGH {
            store::write_atomic(&file, fresh.to_text().as_bytes());
            *state.block.write() = fresh;
            return;
        }
        log::warn!("blocklist {mirror}: only {} lines", fresh.len());
    }
}

/// Writes `log::` lines to `%LOCALAPPDATA%\AnantPlay\anantplay.log` (and stderr), for bug reports.
struct FileLog(parking_lot::Mutex<Option<std::fs::File>>);
impl log::Log for FileLog {
    fn enabled(&self, m: &log::Metadata) -> bool {
        m.level() <= log::Level::Info || m.target().starts_with("anantplay")
    }
    fn log(&self, r: &log::Record) {
        if !self.enabled(r.metadata()) {
            return;
        }
        let line = format!("{} {:<5} {}: {}\n", store::now(), r.level(), r.target(), r.args());
        eprint!("{line}");
        if let Some(f) = self.0.lock().as_mut() {
            use std::io::Write;
            let _ = f.write_all(line.as_bytes());
        }
    }
    fn flush(&self) {}
}

fn init_log(dir: &std::path::Path) {
    let _ = std::fs::create_dir_all(dir);
    let f = std::fs::OpenOptions::new().create(true).write(true).truncate(true).open(dir.join("anantplay.log")).ok();
    let logger: &'static FileLog = Box::leak(Box::new(FileLog(parking_lot::Mutex::new(f))));
    if log::set_logger(logger).is_ok() {
        log::set_max_level(log::LevelFilter::Debug);
    }
}

pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .setup(|app| {
            // the folder keeps the app's earlier name: settings, history and site stats of every install are in it
            let dir = dirs::data_local_dir().unwrap_or_else(std::env::temp_dir).join("AnantPlay");
            init_log(&dir);
            log::info!("Let's Play {} starting, data in {}", app.package_info().version, dir.display());
            let store = store::Store::open(dir);
            // LetsPlayer became the default player with the racing engine: an "off" saved before that was the old default
            if !store.bool("racing", false) {
                store.set("anantPlayer", serde_json::Value::Null);
                store.set("racing", true.into());
            }
            player::empty_cache(&store);
            app.manage(AppState::new(store));
            downloads::load(&app.state::<AppState>());
            ranking::load(&app.state::<AppState>());
            tauri::async_runtime::spawn(update::watch(app.handle().clone()));
            let handle = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                let state = handle.state::<AppState>();
                if state.store.bool("warp", false) {
                    if let Err(e) = warp::start(&handle).await {
                        log::warn!("WARP: {e}");
                    }
                }
                load_blocklist(handle.clone()).await;
                sources::refresh(&handle.state::<AppState>(), false).await;
            });
            Ok(())
        })
        .on_window_event(|w, e| {
            // closing the main window ends the app (and with it the player and the site window)
            if w.label() == "main" {
                if let tauri::WindowEvent::Destroyed = e {
                    let app = w.app_handle();
                    player::stop(&app.state::<AppState>());
                    app.exit(0);
                }
            }
            // the site window closed with its X: the attempt there ends, with no other site opening for it
            if w.label() == browser::LABEL {
                if let tauri::WindowEvent::Destroyed = e {
                    ranking::end_early(w.app_handle());
                }
            }
            if let (true, tauri::WindowEvent::Moved(to)) = (finder::is(w.label()), e) {
                browser::keep_away(w, *to);
            }
        })
        .invoke_handler(tauri::generate_handler![
            prefs_get,
            prefs_set,
            app_info,
            net::http,
            sources::sources_view,
            sources::index_add,
            sources::index_remove,
            sources::source_add,
            sources::source_remove,
            sources::sources_refresh,
            sources::sites,
            sources::my_site_add,
            sources::my_site_remove,
            sources::deeplink,
            sources::playlist_add,
            sources::playlist_add_text,
            sources::playlist_remove,
            sources::iptv,
            sources::iptv_mark,
            sources::events,
            browser::open_site,
            browser::open_own,
            browser::open_title,
            race::next_site,
            race::play_other,
            browser::close_site,
            browser::site_context,
            player::play_stream,
            player::player_command,
            player::player_stop,
            player::player_language,
            player::history_list,
            player::history_remove,
            player::history_clear,
            ranking::site_scores,
            ranking::site_stats_reset,
            downloads::download_start,
            downloads::downloads_list,
            downloads::download_cancel,
            downloads::download_remove,
            downloads::download_play,
            downloads::downloads_folder,
            cast::cast_devices,
            cast::cast_play,
            cast::cast_stop,
            warp::warp_set,
            warp::warp_status,
            update::update_status,
            update::update_check,
            update::update_skip,
            update::update_download,
            update::update_install,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Let's Play");
}
