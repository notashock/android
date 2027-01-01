//! Casts to a TV: DLNA renderers and Chromecast (port of `Cast.java`, `Dlna.java`, `Chromecast.java`).
//!
//! A TV fetches the stream itself, but stream servers often want the page's Referer, which a TV does not send. So,
//! like the Android app, the PC relays the stream: the TV is given `http://<this PC>:<port>/p?u=…`, and the relay
//! fetches the real address with the right headers. HLS playlists are rewritten on the way so every segment also
//! comes through the relay.

use crate::state::AppState;
use serde::Serialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::OnceLock;
use std::time::Duration;
use tauri::{AppHandle, Manager, State};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

#[derive(Debug, Clone, Serialize)]
pub struct Device {
    pub kind: String, // "dlna" | "chromecast"
    pub name: String,
    /// DLNA: the AVTransport control URL. Chromecast: "ip:port".
    pub address: String,
}

fn lan_ip() -> Option<Ipv4Addr> {
    // connecting a UDP socket sends nothing; it only makes the OS pick the interface that leads outside
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("8.8.8.8:80").ok()?;
    match s.local_addr().ok()? {
        SocketAddr::V4(a) => Some(*a.ip()),
        _ => None,
    }
}

// ---- discovery ----

async fn ssdp() -> Vec<String> {
    let Ok(sock) = tokio::net::UdpSocket::bind("0.0.0.0:0").await else { return vec![] };
    let msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n";
    for _ in 0..2 {
        let _ = sock.send_to(msg.as_bytes(), "239.255.255.250:1900").await;
    }
    let mut out = Vec::new();
    let mut buf = [0u8; 2048];
    let end = tokio::time::Instant::now() + Duration::from_secs(3);
    while let Ok(Ok((n, _))) = tokio::time::timeout_at(end, sock.recv_from(&mut buf)).await {
        let text = String::from_utf8_lossy(&buf[..n]);
        for line in text.lines() {
            if let Some((k, v)) = line.split_once(':') {
                if k.trim().eq_ignore_ascii_case("location") && !out.contains(&v.trim().to_string()) {
                    out.push(v.trim().to_string());
                }
            }
        }
    }
    out
}

/// From a UPnP device description: its friendly name and the AVTransport control URL.
pub fn parse_description(xml: &str, location: &str) -> Option<(String, String)> {
    let tag = |s: &str, t: &str| -> Option<String> {
        let a = s.find(&format!("<{t}>"))? + t.len() + 2;
        let b = s[a..].find(&format!("</{t}>"))? + a;
        Some(s[a..b].trim().to_string())
    };
    let name = tag(xml, "friendlyName").unwrap_or_else(|| "TV".into());
    let mut rest = xml;
    while let Some(i) = rest.find("<service>") {
        let block_end = rest[i..].find("</service>")? + i;
        let block = &rest[i..block_end];
        if block.contains("AVTransport") {
            let ctl = tag(block, "controlURL")?;
            let base = url::Url::parse(location).ok()?;
            return Some((name, base.join(&ctl).ok()?.to_string()));
        }
        rest = &rest[block_end..];
    }
    None
}

async fn dlna_devices(state: &AppState) -> Vec<Device> {
    let mut out = Vec::new();
    for loc in ssdp().await {
        if let Ok(xml) = crate::net::get_text(state, &loc).await {
            if let Some((name, ctl)) = parse_description(&xml, &loc) {
                out.push(Device { kind: "dlna".into(), name, address: ctl });
            }
        }
    }
    out
}

fn chromecasts() -> Vec<Device> {
    let Ok(mdns) = mdns_sd::ServiceDaemon::new() else { return vec![] };
    let Ok(rx) = mdns.browse("_googlecast._tcp.local.") else { return vec![] };
    let mut out: Vec<Device> = Vec::new();
    let end = std::time::Instant::now() + Duration::from_secs(3);
    while let Some(left) = end.checked_duration_since(std::time::Instant::now()) {
        match rx.recv_timeout(left) {
            Ok(mdns_sd::ServiceEvent::ServiceResolved(info)) => {
                let name = info.get_property_val_str("fn").unwrap_or("Chromecast").to_string();
                if let Some(ip) = info.get_addresses_v4().into_iter().next() {
                    let address = format!("{ip}:{}", info.get_port());
                    if !out.iter().any(|d| d.address == address) {
                        out.push(Device { kind: "chromecast".into(), name, address });
                    }
                }
            }
            Ok(_) => {}
            Err(_) => break,
        }
    }
    let _ = mdns.shutdown();
    out
}

#[tauri::command]
pub async fn cast_devices(state: State<'_, AppState>) -> Result<Vec<Device>, String> {
    let cc = tauri::async_runtime::spawn_blocking(chromecasts);
    let mut d = dlna_devices(&state).await;
    d.extend(cc.await.unwrap_or_default());
    Ok(d)
}

// ---- the relay ----

static RELAY: OnceLock<u16> = OnceLock::new();

fn b64(s: &str) -> String {
    const T: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let b = s.as_bytes();
    let mut out = String::new();
    for c in b.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..(c.len() + 1) {
            out.push(T[(n >> (18 - 6 * i) & 63) as usize] as char);
        }
    }
    out
}

fn unb64(s: &str) -> String {
    let val = |c: u8| -> u32 {
        match c {
            b'A'..=b'Z' => (c - b'A') as u32,
            b'a'..=b'z' => (c - b'a' + 26) as u32,
            b'0'..=b'9' => (c - b'0' + 52) as u32,
            b'-' => 62,
            _ => 63,
        }
    };
    let mut out = Vec::new();
    for c in s.as_bytes().chunks(4) {
        let mut n = 0u32;
        for (i, &x) in c.iter().enumerate() {
            n |= val(x) << (18 - 6 * i);
        }
        for i in 0..c.len().saturating_sub(1) {
            out.push((n >> (16 - 8 * i)) as u8);
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn relay_url(base: &str, url: &str, headers: &str) -> String {
    format!("{base}/p?u={}&h={headers}", b64(url))
}

/// Rewrites every address in an HLS playlist (segment lines and URI="…" attributes) to come through the relay.
pub fn rewrite_playlist(text: &str, playlist_url: &str, relay_base: &str, headers: &str) -> String {
    let base = url::Url::parse(playlist_url).ok();
    let abs = |u: &str| base.as_ref().and_then(|b| b.join(u).ok()).map(|x| x.to_string()).unwrap_or_else(|| u.to_string());
    let re = regex::Regex::new(r#"URI="([^"]+)""#).unwrap();
    text.lines()
        .map(|l| {
            let t = l.trim();
            if t.is_empty() {
                l.to_string()
            } else if t.starts_with('#') {
                re.replace_all(l, |c: &regex::Captures| format!("URI=\"{}\"", relay_url(relay_base, &abs(&c[1]), headers))).into_owned()
            } else {
                relay_url(relay_base, &abs(t), headers)
            }
        })
        .collect::<Vec<_>>()
        .join("\n")
}

/// A relayed address that begins with this is the playlist itself.
const JOIN: &str = "join:";

async fn answer_playlist(sock: &mut tokio::net::TcpStream, body: &str) {
    let head = format!("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n", body.len());
    let _ = sock.write_all(head.as_bytes()).await;
    let _ = sock.write_all(body.as_bytes()).await;
}

async fn relay_conn(app: AppHandle, mut sock: tokio::net::TcpStream, base: String) {
    let mut buf = vec![0u8; 8192];
    let Ok(n) = sock.read(&mut buf).await else { return };
    let req = String::from_utf8_lossy(&buf[..n]).to_string();
    let first = req.lines().next().unwrap_or("");
    let path = first.split_whitespace().nth(1).unwrap_or("");
    let range = req.lines().find_map(|l| l.split_once(':').filter(|(k, _)| k.eq_ignore_ascii_case("range")).map(|(_, v)| v.trim().to_string()));
    let Ok(u) = url::Url::parse(&format!("http://x{path}")) else { return };
    let q: BTreeMap<String, String> = u.query_pairs().into_owned().collect();
    let target = unb64(q.get("u").map(String::as_str).unwrap_or(""));
    let hraw = q.get("h").cloned().unwrap_or_default();
    if let Some(text) = target.strip_prefix(JOIN) {
        return answer_playlist(&mut sock, &rewrite_playlist(text, "", &base, &hraw)).await;
    }
    let headers: BTreeMap<String, String> = serde_json::from_str(&unb64(&hraw)).unwrap_or_default();
    let state = app.state::<AppState>();
    let mut rb = state.http().get(&target);
    for (k, v) in &headers {
        rb = rb.header(k, v);
    }
    if let Some(r) = &range {
        rb = rb.header("Range", r);
    }
    let Ok(resp) = rb.send().await else {
        let _ = sock.write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n").await;
        return;
    };
    let status = resp.status();
    let ctype = resp.headers().get("content-type").and_then(|v| v.to_str().ok()).unwrap_or("").to_string();
    let is_playlist = ctype.contains("mpegurl") || anant_core::util::plain(&target).to_lowercase().ends_with(".m3u8");
    if is_playlist {
        let text = resp.text().await.unwrap_or_default();
        return answer_playlist(&mut sock, &rewrite_playlist(&text, &target, &base, &hraw)).await;
    }
    let mut head = format!("HTTP/1.1 {} {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n", status.as_u16(), status.canonical_reason().unwrap_or(""));
    for h in ["content-type", "content-length", "content-range", "accept-ranges"] {
        if let Some(v) = resp.headers().get(h).and_then(|v| v.to_str().ok()) {
            head.push_str(&format!("{h}: {v}\r\n"));
        }
    }
    head.push_str("\r\n");
    if sock.write_all(head.as_bytes()).await.is_err() {
        return;
    }
    let mut resp = resp;
    while let Ok(Some(chunk)) = resp.chunk().await {
        if sock.write_all(&chunk).await.is_err() {
            break;
        }
    }
}

async fn relay_base(app: &AppHandle) -> Result<String, String> {
    let ip = lan_ip().ok_or("This PC is not on a network")?;
    if let Some(p) = RELAY.get() {
        return Ok(format!("http://{ip}:{p}"));
    }
    let listener = tokio::net::TcpListener::bind("0.0.0.0:0").await.map_err(|e| e.to_string())?;
    let port = listener.local_addr().map_err(|e| e.to_string())?.port();
    let _ = RELAY.set(port);
    let base = format!("http://{ip}:{port}");
    let app = app.clone();
    let b2 = base.clone();
    tauri::async_runtime::spawn(async move {
        while let Ok((sock, _)) = listener.accept().await {
            tauri::async_runtime::spawn(relay_conn(app.clone(), sock, b2.clone()));
        }
    });
    Ok(base)
}

// ---- playing ----

fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

async fn soap(state: &AppState, control: &str, action: &str, body: &str) -> Result<(), String> {
    let env = format!(
        r#"<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:{action} xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID>{body}</u:{action}></s:Body></s:Envelope>"#
    );
    let r = state
        .http()
        .post(control)
        .header("Content-Type", "text/xml; charset=\"utf-8\"")
        .header("SOAPACTION", format!("\"urn:schemas-upnp-org:service:AVTransport:1#{action}\""))
        .body(env)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if r.status().is_success() { Ok(()) } else { Err(format!("The TV answered {}", r.status())) }
}

async fn dlna_play(state: &AppState, control: &str, url: &str, title: &str, hls: bool) -> Result<(), String> {
    let mime = if hls { "application/vnd.apple.mpegurl" } else { "video/mp4" };
    let meta = format!(
        r#"<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>{}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo="http-get:*:{mime}:*">{}</res></item></DIDL-Lite>"#,
        xml_escape(title),
        xml_escape(url)
    );
    let _ = soap(state, control, "Stop", "").await;
    soap(state, control, "SetAVTransportURI", &format!("<CurrentURI>{}</CurrentURI><CurrentURIMetaData>{}</CurrentURIMetaData>", xml_escape(url), xml_escape(&meta))).await?;
    soap(state, control, "Play", "<Speed>1</Speed>").await
}

fn chromecast_play(address: String, url: String, title: String, hls: bool, start: f64) -> Result<(), String> {
    use rust_cast::channels::media::{Media, StreamType};
    use rust_cast::channels::receiver::CastDeviceApp;
    use rust_cast::CastDevice;
    let (host, port) = address.rsplit_once(':').ok_or("bad address")?;
    let port: u16 = port.parse().map_err(|_| "bad port")?;
    let dev = CastDevice::connect_without_host_verification(host.to_string(), port).map_err(|e| e.to_string())?;
    dev.connection.connect("receiver-0").map_err(|e| e.to_string())?;
    let app = dev.receiver.launch_app(&CastDeviceApp::DefaultMediaReceiver).map_err(|e| e.to_string())?;
    dev.connection.connect(app.transport_id.as_str()).map_err(|e| e.to_string())?;
    let media = Media {
        content_id: url,
        content_type: if hls { "application/x-mpegurl".into() } else { "video/mp4".into() },
        stream_type: StreamType::Buffered,
        duration: None,
        metadata: Some(rust_cast::channels::media::Metadata::Generic(rust_cast::channels::media::GenericMediaMetadata { title: Some(title), subtitle: None, images: vec![], release_date: None })),
    };
    let status = dev.media.load(app.transport_id.as_str(), app.session_id.as_str(), &media).map_err(|e| e.to_string())?;
    if start > 5.0 {
        if let Some(s) = status.entries.first() {
            let _ = dev.media.seek(app.transport_id.as_str(), s.media_session_id, Some(start as f32), None);
        }
    }
    Ok(())
}

#[tauri::command]
pub async fn cast_play(app: AppHandle, device: Value, url: String, audio: Option<Vec<String>>, headers: BTreeMap<String, String>, title: String, start: f64) -> Result<(), String> {
    let kind = device["kind"].as_str().unwrap_or("").to_string();
    let address = device["address"].as_str().unwrap_or("").to_string();
    let base = relay_base(&app).await?;
    let h = b64(&serde_json::to_string(&headers).unwrap_or_default());
    let audio = audio.unwrap_or_default();
    let hls = !audio.is_empty() || anant_core::util::plain(&url).to_lowercase().ends_with(".m3u8");
    // the sound is a stream of its own: the TV gets one playlist that names both
    let target = if audio.is_empty() { url } else { format!("{JOIN}{}", anant_core::engine::joined(&url, &audio)) };
    let relayed = relay_url(&base, &target, &h);
    crate::player::stop(&app.state::<AppState>());
    if kind == "dlna" {
        dlna_play(&app.state::<AppState>(), &address, &relayed, &title, hls).await
    } else {
        tauri::async_runtime::spawn_blocking(move || chromecast_play(address, relayed, title, hls, start)).await.map_err(|e| e.to_string())?
    }
}

#[tauri::command]
pub async fn cast_stop(state: State<'_, AppState>, device: Value) -> Result<(), String> {
    if device["kind"] == json!("dlna") {
        soap(&state, device["address"].as_str().unwrap_or(""), "Stop", "").await
    } else {
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_round_trip() {
        for s in ["", "a", "ab", "abc", "https://x.y/z?q=1&r=ü"] {
            assert_eq!(unb64(&b64(s)), s);
        }
    }

    #[test]
    fn playlist_rewrite() {
        let p = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\nseg1.ts\nhttps://cdn/abs.ts";
        let out = rewrite_playlist(p, "https://cdn/v/index.m3u8", "http://pc:9", "h");
        assert!(out.contains(&format!("URI=\"http://pc:9/p?u={}&h=h\"", b64("https://cdn/v/key.bin"))));
        assert!(out.contains(&format!("http://pc:9/p?u={}&h=h", b64("https://cdn/v/seg1.ts"))));
        assert!(out.contains(&b64("https://cdn/abs.ts")));
    }

    #[test]
    fn picture_and_sound_apart() {
        let out = rewrite_playlist(&anant_core::engine::joined("https://cdn/v.m3u8", &["https://cdn/a.m3u8".into()]), "", "http://pc:9", "h");
        assert!(out.contains(&format!("URI=\"{}\"", relay_url("http://pc:9", "https://cdn/a.m3u8", "h"))));
        assert!(out.ends_with(&relay_url("http://pc:9", "https://cdn/v.m3u8", "h")));
    }

    #[test]
    fn description() {
        let x = "<root><device><friendlyName>Living room</friendlyName><serviceList><service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/AVTransport/control</controlURL></service></serviceList></device></root>";
        let (n, c) = parse_description(x, "http://192.168.1.5:8080/desc.xml").unwrap();
        assert_eq!(n, "Living room");
        assert_eq!(c, "http://192.168.1.5:8080/AVTransport/control");
    }
}
