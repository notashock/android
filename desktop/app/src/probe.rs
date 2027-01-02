//! The stream test (`anant_core::engine::probe`) over the app's own HTTP client, so it follows WARP like the player.

use crate::state::AppState;
use anant_core::engine::{self, Answer, Http, Tested, Tracks};
use anant_core::sniffer::Hit;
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
        .unwrap_or_else(|e| Tested { verdict: engine::Verdict::Good, status: 0, mbps: 0.0, no_answer: false, langs: Vec::new(), spoken: Vec::new(), holds: None, master: false, why: e.to_string() });
    log::info!("stream test {:?} {} HTTP {} {:.1} Mbit/s: {shown}", t.verdict, t.why, t.status, t.mbps);
    t
}

/// The sound in this language really comes, for a stream whose playlist names it.
pub async fn voice(state: &AppState, hit: &Hit, code: &str) -> bool {
    let mut http = Client { client: state.http(), headers: hit.headers.clone(), runtime: tokio::runtime::Handle::current() };
    let (url, language, dash) = (hit.url.clone(), code.to_string(), hit.dash);
    let comes = dash || tokio::task::spawn_blocking(move || engine::voice(&mut http, &url, &language)).await.unwrap_or(true);
    log::info!("the {code} sound {}: {}", if comes { "comes" } else { "does not come" }, hit.url);
    comes
}

/// A page's sound shows up this long after its picture, or never.
const SOUND_WAIT: Duration = Duration::from_secs(5);

/// Tests a page's stream like [`test`], and makes sure of its sound. Some sites send picture and sound apart; then the
/// first thing seen may be one quality of the picture alone. `others` gives what else the page has asked for by now:
/// the playlist that names both is taken instead, or else the sound goes along in `hit.audio`. A picture that stays
/// without sound keeps `silent()` (and a sound without a picture `sound_only()`), and it is the caller's to say what that means.
pub async fn whole(state: &AppState, hit: &mut Hit, others: impl Fn() -> Vec<Hit>) -> Tested {
    let t = test(state, &hit.url, &hit.headers, hit.dash).await;
    let alone = t.sound_only(); // the sound was asked for first: then it is the picture that is missing
    if t.verdict == engine::Verdict::Dead || !(t.silent() || alone) {
        return t;
    }
    log::info!("only the {} at {}: looking for the rest", if alone { "sound" } else { "picture" }, hit.url);
    let (began, mut seen) = (Instant::now(), std::collections::HashSet::new());
    let mut heard: Option<Instant> = None;
    loop {
        for o in others() {
            if !seen.insert(o.url.clone()) {
                continue;
            }
            let u = test(state, &o.url, &o.headers, o.dash).await;
            if u.verdict == engine::Verdict::Dead {
                continue;
            }
            if alone && u.silent() {
                let sound = std::mem::replace(hit, o);
                hit.audio.push(sound.url);
                return Tested { holds: Some(Tracks { video: true, audio: true }), ..u };
            }
            if u.sound_only() && !alone {
                hit.audio.push(o.url);
                heard.get_or_insert_with(Instant::now);
            } else if !u.silent() && !u.sound_only() && (u.master || o.dash || u.holds.is_some()) {
                *hit = o;
                return u;
            }
        }
        // a moment more after the first: other languages
        if heard.is_some_and(|h| h.elapsed() > Duration::from_millis(700)) {
            return Tested { holds: Some(Tracks { video: true, audio: true }), ..t };
        }
        if began.elapsed() > SOUND_WAIT && heard.is_none() {
            return t;
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
}

/// The PC reaches the internet: without it every site fails alike, and switching would only use them up. Asks the
/// address Windows itself checks its connection with.
pub async fn online(state: &AppState) -> bool {
    let ask = |url: &'static str| state.http().get(url).timeout(Duration::from_secs(5)).send();
    ask("http://www.msftconnecttest.com/connecttest.txt").await.is_ok() || ask("https://github.com/robots.txt").await.is_ok()
}
