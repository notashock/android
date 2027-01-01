//! The stream test (`anant_core::engine::probe`) over the app's own HTTP client, so it follows WARP like the player.

use crate::state::AppState;
use anant_core::engine::{self, Answer, Http, Tested};
use std::collections::BTreeMap;
use std::time::{Duration, Instant};

/// Short waits: a stream that needs longer is no good anyway.
const EACH: Duration = Duration::from_secs(10);

struct Client {
    client: reqwest::Client,
    headers: BTreeMap<String, String>,
    runtime: tokio::runtime::Handle,
}

impl Client {
    async fn fetch(&self, url: &str, from: u64, max: usize) -> Result<Answer, reqwest::Error> {
        let mut request = self.client.get(url);
        for (k, v) in &self.headers {
            request = request.header(k, v);
        }
        if from > 0 {
            request = request.header("Range", format!("bytes={from}-"));
        }
        let at = Instant::now();
        let mut r = request.send().await?;
        let (status, url) = (r.status().as_u16(), r.url().to_string());
        let mut body = Vec::new();
        while body.len() < max {
            let Some(chunk) = r.chunk().await? else { break };
            body.extend_from_slice(&chunk);
        }
        body.truncate(max);
        Ok(Answer { status, body, ms: at.elapsed().as_millis().max(1) as u64, url })
    }
}

impl Http for Client {
    fn get(&mut self, url: &str, from: u64, max: usize) -> Result<Answer, String> {
        self.runtime.block_on(async {
            match tokio::time::timeout(EACH, self.fetch(url, from, max)).await {
                Ok(r) => r.map_err(|e| e.without_url().to_string()),
                Err(_) => Err("timed out".into()),
            }
        })
    }
}

/// Whether this stream delivers video right now.
pub async fn test(state: &AppState, url: &str, headers: &BTreeMap<String, String>, dash: bool) -> Tested {
    let mut http = Client { client: state.http(), headers: headers.clone(), runtime: tokio::runtime::Handle::current() };
    let url = url.to_string();
    let path = anant_core::sniffer::path(&url);
    let progressive = !dash && !path.ends_with(".m3u8") && path.ends_with(".mp4");
    let shown = url.clone();
    let t = tokio::task::spawn_blocking(move || engine::probe(&mut http, &url, dash, progressive))
        .await
        .unwrap_or_else(|e| Tested { verdict: engine::Verdict::Good, status: 0, mbps: 0.0, no_answer: false, langs: Vec::new(), why: e.to_string() });
    log::info!("stream test {:?} {} HTTP {} {:.1} Mbit/s: {shown}", t.verdict, t.why, t.status, t.mbps);
    t
}

/// The PC reaches the internet: without it every site fails alike, and switching would only use them up. Asks the
/// address Windows itself checks its connection with.
pub async fn online(state: &AppState) -> bool {
    let ask = |url: &'static str| state.http().get(url).timeout(Duration::from_secs(5)).send();
    ask("http://www.msftconnecttest.com/connecttest.txt").await.is_ok() || ask("https://github.com/robots.txt").await.is_ok()
}
