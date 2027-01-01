//! The one shared object every command gets (`tauri::State<AppState>`). Fields that change after start-up sit
//! behind locks, because commands run on Tokio's worker threads and WebView2 callbacks on the UI thread.

use crate::store::Store;
use anant_core::adblock::Blocklist;
use anant_core::sniffer::Sniffer;
use parking_lot::{Mutex, RwLock};
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicU16, AtomicU32, Ordering};

/// What the site window is showing: the player and history need it to name what plays.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SiteContext {
    pub site: String,
    pub site_url: String,
    /// The catalog title the page was opened for ("" when the user browsed the site freely).
    pub title: String,
    pub id: String,
    pub kind: String,
    pub image: String,
    pub season: u32,
    pub episode: u32,
    /// Type this into the site's search when it has no title link (autosearch.js).
    pub search: String,
    pub year: String,
    /// The site's key in the source lists, for its stats (`anant_core::ranking`).
    pub key: String,
    /// The page plays it itself: AnantPlayer could not, so it does not take this page's stream again.
    #[serde(skip_deserializing)]
    pub own_player: bool,
    /// The page itself was asked for: it is shown, without the app's cover (cover.js).
    #[serde(skip)]
    pub uncovered: bool,
    /// What the cover says.
    #[serde(skip)]
    pub line: String,
    /// The page's own title, updated as it navigates.
    #[serde(skip_deserializing)]
    pub page_title: String,
    #[serde(skip_deserializing)]
    pub page_url: String,
    /// The current page finished loading: from then on a jump to another website is a pop-up redirect.
    #[serde(skip)]
    pub loaded: bool,
}

pub struct AppState {
    pub store: Store,
    http: RwLock<reqwest::Client>,
    pub block: RwLock<Blocklist>,
    pub sniffer: Mutex<Sniffer>,
    pub site: Mutex<SiteContext>,
    /// Port of the local WARP proxy, 0 when it is off.
    pub warp_port: AtomicU16,
    /// The WARP port the site window was made with (WebView2 fixes its proxy at creation).
    pub site_warp: AtomicU16,
    /// Page loads since the title search started (autosearch.js types once, then only picks).
    pub searches: AtomicU32,
    pub player: Mutex<Option<crate::player::PlayerSession>>,
    pub downloads: Mutex<Vec<crate::downloads::Download>>,
    pub warp_child: Mutex<Option<tokio::process::Child>>,
    pub update: Mutex<crate::update::Update>,
    /// Self-learning site order, and the site attempt in progress.
    pub ranker: Mutex<anant_core::ranking::Ranker>,
    pub attempt: Mutex<crate::ranking::Attempt>,
    /// The other sites for the title being opened, and the one being looked at out of sight.
    pub race: Mutex<crate::race::Race>,
    pub finder: Mutex<Option<crate::finder::Page>>,
}

impl AppState {
    pub fn new(store: Store) -> Self {
        AppState {
            store,
            http: RwLock::new(crate::net::client(0)),
            block: RwLock::new(Blocklist::default()),
            sniffer: Mutex::new(Sniffer::new()),
            site: Mutex::new(SiteContext::default()),
            warp_port: AtomicU16::new(0),
            site_warp: AtomicU16::new(0),
            searches: AtomicU32::new(0),
            player: Mutex::new(None),
            downloads: Mutex::new(Vec::new()),
            warp_child: Mutex::new(None),
            update: Mutex::new(Default::default()),
            ranker: Mutex::new(Default::default()),
            attempt: Mutex::new(Default::default()),
            race: Mutex::new(Default::default()),
            finder: Mutex::new(None),
        }
    }

    pub fn http(&self) -> reqwest::Client {
        self.http.read().clone()
    }

    pub fn warp(&self) -> u16 {
        self.warp_port.load(Ordering::Relaxed)
    }

    /// WARP came up or went down: the app's own requests follow it.
    pub fn set_warp(&self, port: u16) {
        self.warp_port.store(port, Ordering::Relaxed);
        *self.http.write() = crate::net::client(port);
    }

    pub fn adblock_on(&self) -> bool {
        self.store.bool("adblock", true)
    }

    pub fn blocked(&self, host: &str) -> bool {
        self.adblock_on() && self.block.read().blocked(host)
    }
}
