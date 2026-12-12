//! HTTP for the app itself (catalog, sources, sync services). Pages of sites go through WebView2, not this.
//!
//! The UI calls [`http`] instead of `fetch()`: the requests then go out from Rust, so no CORS rules apply, the
//! answers can be cached on disk, and they take the WARP tunnel when it is on, like on Android.

use crate::state::AppState;
use crate::store::{age_secs, write_atomic};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::time::Duration;
use tauri::State;

pub const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

pub fn client(proxy_port: u16) -> reqwest::Client {
    let mut b = reqwest::Client::builder()
        .user_agent(USER_AGENT)
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(40));
    if proxy_port > 0 {
        if let Ok(p) = reqwest::Proxy::all(format!("http://127.0.0.1:{proxy_port}")) {
            b = b.proxy(p);
        }
    }
    b.build().expect("http client")
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct HttpRequest {
    pub url: String,
    pub method: Option<String>,
    pub headers: BTreeMap<String, String>,
    pub body: Option<String>,
    /// Use a copy on disk younger than this many seconds; on a failed request any copy is used.
    pub cache_secs: u64,
}

#[derive(Serialize)]
pub struct HttpResponse {
    pub status: u16,
    pub text: String,
    pub cached: bool,
}

pub async fn get_text(state: &AppState, url: &str) -> Result<String, String> {
    let r = state.http().get(url).send().await.map_err(|e| e.to_string())?;
    if !r.status().is_success() {
        return Err(format!("HTTP {}", r.status()));
    }
    r.text().await.map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn http(state: State<'_, AppState>, req: HttpRequest) -> Result<HttpResponse, String> {
    let method = req.method.clone().unwrap_or_else(|| "GET".into()).to_uppercase();
    let cacheable = method == "GET" && req.cache_secs > 0;
    let cache = state.store.file_for("cache", &req.url, ".txt");
    if cacheable && age_secs(&cache) < req.cache_secs {
        return Ok(HttpResponse { status: 200, text: state.store.read(&cache), cached: true });
    }
    let m = reqwest::Method::from_bytes(method.as_bytes()).map_err(|e| e.to_string())?;
    let mut rb = state.http().request(m, &req.url);
    for (k, v) in &req.headers {
        rb = rb.header(k, v);
    }
    if let Some(b) = req.body {
        rb = rb.body(b);
    }
    match rb.send().await {
        Ok(r) => {
            let status = r.status().as_u16();
            let text = r.text().await.unwrap_or_default();
            if cacheable && (200..300).contains(&status) {
                write_atomic(&cache, text.as_bytes());
            }
            Ok(HttpResponse { status, text, cached: false })
        }
        Err(e) if cacheable && cache.exists() => {
            log::warn!("{}: {e}; using the copy on disk", req.url);
            Ok(HttpResponse { status: 200, text: state.store.read(&cache), cached: true })
        }
        Err(e) => Err(e.to_string()),
    }
}

/// Asks a server for a file's size with a one-byte range request (for the "whole movie" check of plain MP4s).
pub async fn content_length(state: &AppState, url: &str, headers: &BTreeMap<String, String>) -> Option<u64> {
    let mut rb = state.http().get(url).header("Range", "bytes=0-0").timeout(Duration::from_secs(8));
    for (k, v) in headers {
        rb = rb.header(k, v);
    }
    let r = rb.send().await.ok()?;
    if let Some(cr) = r.headers().get("content-range").and_then(|v| v.to_str().ok()) {
        return cr.rsplit('/').next()?.trim().parse().ok();
    }
    r.content_length()
}
