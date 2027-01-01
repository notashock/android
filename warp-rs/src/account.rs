//! The free WARP device: signs up the way the 1.1.1.1 app does, and keeps the keys in warp.json (same file as the earlier Go helper).
use crate::{log, resolve::{self, Source}, short, web};
use boringtun::x25519::{PublicKey, StaticSecret};
use ring::rand::{SecureRandom, SystemRandom};
use serde_json::{json, Value};
use std::io::Write;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Account {
    pub private_key: String,
    pub peer_key: String,
    pub v4: String,
    pub v6: String,
    pub endpoint: String,
}

const LIMITED: &str = "Cloudflare is limiting new WARP sign-ups from your network (HTTP 429): try again later, or on another connection";

impl Account {
    pub fn load(path: &Path) -> Option<Account> {
        let v: Value = serde_json::from_slice(&std::fs::read(path).ok()?).ok()?;
        let get = |k: &str| v[k].as_str().unwrap_or_default().to_string();
        let a = Account { private_key: get("private_key"), peer_key: get("peer_key"), v4: get("v4"), v6: get("v6"), endpoint: get("endpoint") };
        (key(&a.private_key).is_some() && key(&a.peer_key).is_some()).then_some(a)
    }

    pub fn save(&self, path: &Path) {
        let text = json!({"private_key": self.private_key, "peer_key": self.peer_key, "v4": self.v4, "v6": self.v6, "endpoint": self.endpoint}).to_string();
        let mut open = std::fs::OpenOptions::new();
        open.write(true).create(true).truncate(true);
        #[cfg(unix)]
        std::os::unix::fs::OpenOptionsExt::mode(&mut open, 0o600);
        if let Err(e) = open.open(path).and_then(|mut f| f.write_all(text.as_bytes())) {
            log(&format!("could not save the account: {e}"));
        }
    }

    /// Up to three tries (a slow or flaky network often fails the first). Cloudflare limits sign-ups per network address (many
    /// phones share one on a mobile network) and retrying only keeps the limit going, so a 429 is final for this start.
    pub fn register_retry(sources: &[Source]) -> Result<Account, String> {
        let mut last = String::new();
        for n in 1..=3 {
            match Account::register(sources, n == 1, Duration::from_secs(12)) {
                Ok(a) => return Ok(a),
                Err(e) => last = e,
            }
            log(&format!("sign-up try {n} of 3: {}", short(&last)));
            if last == LIMITED {
                break;
            }
            if n < 3 {
                std::thread::sleep(Duration::from_secs(n));
            }
        }
        Err(last)
    }

    fn register(sources: &[Source], verbose: bool, timeout: Duration) -> Result<Account, String> {
        let mut private = [0u8; 32];
        SystemRandom::new().fill(&mut private).map_err(|_| "no random numbers")?;
        private[0] &= 248;
        private[31] = private[31] & 127 | 64;
        let public = PublicKey::from(&StaticSecret::from(private));
        let body = json!({
            "key": encode(public.as_bytes()), "install_id": "", "fcm_token": "", "tos": utc(SystemTime::now()),
            "model": "PC", "type": "Android", "locale": "en_US",
        }).to_string();
        let tls = resolve::connect(resolve::API, 443, sources, &Arc::new(web::config()), Instant::now() + timeout, verbose)?;
        let r = web::fetch(tls, "POST", resolve::API, "/v0a2158/reg",
            &[("content-type", "application/json"), ("user-agent", "okhttp/3.12.1"), ("cf-client-version", "a-6.11-2158")], body.as_bytes())?;
        if r.status == 429 {
            return Err(LIMITED.into());
        }
        Account::parse(&private, &r.body).ok_or_else(|| {
            format!("HTTP {}: {}", r.status, String::from_utf8_lossy(&r.body).chars().take(200).collect::<String>())
        })
    }

    fn parse(private: &[u8], body: &[u8]) -> Option<Account> {
        let v: Value = serde_json::from_slice(body).ok()?;
        let peer = v.pointer("/config/peers/0/public_key")?.as_str()?;
        key(peer)?;
        let addr = |k: &str| v.pointer("/config/interface/addresses").and_then(|a| a[k].as_str()).unwrap_or_default().to_string();
        Some(Account { private_key: encode(private), peer_key: peer.into(), v4: addr("v4"), v6: addr("v6"), endpoint: String::new() })
    }
}

/// A 32 byte key from its base64 text.
pub fn key(text: &str) -> Option<[u8; 32]> {
    let (mut out, mut bits, mut n) = (Vec::with_capacity(33), 0u32, 0);
    for c in text.trim_end_matches('=').bytes() {
        bits = bits << 6 | ABC.iter().position(|&a| a == c)? as u32;
        n += 6;
        if n >= 8 {
            n -= 8;
            out.push((bits >> n) as u8);
        }
    }
    out.try_into().ok()
}

const ABC: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn encode(bytes: &[u8]) -> String {
    bytes.chunks(3).flat_map(|c| {
        let v = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        (0..4).map(move |i| if i <= c.len() { ABC[(v >> (18 - 6 * i) & 63) as usize] as char } else { '=' })
    }).collect()
}

/// 2026-12-31T19:03:50.000Z
fn utc(t: SystemTime) -> String {
    let d = t.duration_since(UNIX_EPOCH).unwrap_or_default();
    let (days, s) = ((d.as_secs() / 86400) as i64, d.as_secs() % 86400);
    // days since 1970 to a calendar date (Howard Hinnant's civil_from_days)
    let z = days + 719468;
    let era = z / 146097;
    let doe = z % 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + (m <= 2) as i64;
    format!("{y:04}-{m:02}-{:02}T{:02}:{:02}:{:02}.{:03}Z", doy - (153 * mp + 2) / 5 + 1, s / 3600, s / 60 % 60, s % 60, d.subsec_millis())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_both_ways() {
        let k: [u8; 32] = std::array::from_fn(|i| (i * 37 + 200) as u8);
        assert_eq!(key(&encode(&k)), Some(k));
        assert_eq!(encode(b"ab"), "YWI=");
        assert_eq!(encode(b"abcd"), "YWJjZA==");
        assert_eq!(key("bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=").unwrap()[..3], [0x6e, 0x65, 0xce]);
        assert!(key("too short").is_none() && key("").is_none());
    }

    #[test]
    fn dates() {
        let at = |s| utc(UNIX_EPOCH + Duration::from_millis(s));
        assert_eq!(at(0), "1970-01-01T00:00:00.000Z");
        assert_eq!(at(951_782_400_123), "2000-02-29T00:00:00.123Z");
        assert_eq!(at(1_798_743_830_000), "2026-12-31T19:03:50.000Z");
    }

    #[test]
    fn reads_the_go_helpers_file_and_the_sign_up_answer() {
        let k = encode(&[7; 32]);
        let body = format!(r#"{{"id":"x","config":{{"peers":[{{"public_key":"{k}"}}],"interface":{{"addresses":{{"v4":"172.16.0.2","v6":"2606::1"}}}}}}}}"#);
        let mut a = Account::parse(&[8; 32], body.as_bytes()).unwrap();
        assert_eq!((a.v4.as_str(), a.v6.as_str(), a.peer_key.as_str()), ("172.16.0.2", "2606::1", k.as_str()));
        a.endpoint = "162.159.192.1:500".into();
        let p = std::env::temp_dir().join(format!("warp-test-{}.json", std::process::id()));
        a.save(&p);
        assert_eq!(Account::load(&p), Some(a));
        std::fs::write(&p, "{}").unwrap();
        assert_eq!(Account::load(&p), None);
        std::fs::remove_file(&p).unwrap();
        assert!(Account::parse(&[8; 32], b"<html>blocked</html>").is_none());
    }
}
