//! How the helper reaches Cloudflare's WARP sign-up address on networks that block or poison DNS. The address is looked for in
//! several places at once and every address found is tried: the first one that completes a real TLS handshake for that name wins,
//! so an answer that is poisoned, black-holed or filtered is simply skipped. Every step is logged (Settings, WARP log).
use crate::{log, short, web};
use rustls::ClientConfig;
use serde_json::Value;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, ToSocketAddrs, UdpSocket};
use std::sync::{atomic::{AtomicBool, Ordering}, mpsc, Arc};
use std::time::{Duration, Instant};

pub const API: &str = "api.cloudflareclient.com";

/// The API sits behind Cloudflare, so any of Cloudflare's addresses answers it when the TLS name is right.
const BUILT_IN: [[u8; 4]; 4] = [[104, 16, 24, 84], [104, 16, 192, 82], [162, 159, 137, 105], [162, 159, 138, 105]];

/// Head start each address gets over the next one: a healthy network opens one connection, not a burst that looks like a flood.
const STAGGER: Duration = Duration::from_millis(300);

type Find = dyn Fn(&str, Instant) -> Result<Vec<IpAddr>, String> + Send + Sync;

#[derive(Clone)]
pub struct Source {
    name: String,
    find: Arc<Find>,
}

impl Source {
    fn new(name: impl Into<String>, find: impl Fn(&str, Instant) -> Result<Vec<IpAddr>, String> + Send + Sync + 'static) -> Source {
        Source { name: name.into(), find: Arc::new(find) }
    }
}

/// Where to ask: the user's own DNS servers (comma separated addresses) first, then the usual places.
pub fn sources(own: &str) -> Vec<Source> {
    let mut all: Vec<Source> = own.split(',').filter_map(|s| s.trim().parse::<IpAddr>().ok())
        .map(|ip| Source::new(format!("DNS {ip} (yours)"), move |h, t| dns(ip, h, t))).collect();
    all.push(Source::new("built-in", |_, _| Ok(BUILT_IN.map(IpAddr::from).to_vec())));
    // The phone's own resolver, what its browser uses
    all.push(Source::new("system DNS", |h, _| {
        Ok((h, 443).to_socket_addrs().map_err(|e| e.to_string())?.map(|a| a.ip()).collect())
    }));
    for ip in [[1, 1, 1, 1], [8, 8, 8, 8], [9, 9, 9, 9]].map(Ipv4Addr::from) {
        all.push(Source::new(format!("DNS {ip}"), move |h, t| dns(ip.into(), h, t)));
    }
    // DNS over HTTPS looks like ordinary web traffic and can't be tampered with
    for (ip, path) in [("1.1.1.1", "/dns-query"), ("8.8.8.8", "/resolve")] {
        all.push(Source::new(format!("DoH {ip}"), move |h, t| doh(ip, path, h, t)));
    }
    all
}

/// Plain DNS to one server: IPv4 addresses only.
fn dns(server: IpAddr, host: &str, until: Instant) -> Result<Vec<IpAddr>, String> {
    dns_at(SocketAddr::new(server, 53), host, until)
}

fn dns_at(server: SocketAddr, host: &str, until: Instant) -> Result<Vec<IpAddr>, String> {
    let io = |e: std::io::Error| e.to_string();
    let any: IpAddr = if server.is_ipv4() { Ipv4Addr::UNSPECIFIED.into() } else { std::net::Ipv6Addr::UNSPECIFIED.into() };
    let sock = UdpSocket::bind((any, 0)).map_err(io)?;
    sock.connect(server).map_err(io)?;
    let mut id = [0; 2];
    ring::rand::SecureRandom::fill(&ring::rand::SystemRandom::new(), &mut id).map_err(|_| "no random numbers")?;
    let mut q = vec![id[0], id[1], 1, 0, 0, 1, 0, 0, 0, 0, 0, 0]; // one question, recursion wanted
    for label in host.split('.') {
        q.push(label.len() as u8);
        q.extend_from_slice(label.as_bytes());
    }
    q.extend_from_slice(&[0, 0, 1, 0, 1]); // A, IN
    let mut buf = [0; 1500];
    while let Some(left) = until.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()) {
        sock.send(&q).map_err(io)?; // again every 2 s: UDP gets lost
        sock.set_read_timeout(Some(left.min(Duration::from_secs(2)))).map_err(io)?;
        match sock.recv(&mut buf) {
            Ok(n) if buf[..n].starts_with(&id) => return parse_dns(&buf[..n]).ok_or("not a DNS answer")?,
            Ok(_) => {}
            Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut) => {}
            Err(e) => return Err(io(e)),
        }
    }
    Err("no answer".into())
}

fn parse_dns(p: &[u8]) -> Option<Result<Vec<IpAddr>, String>> {
    let u16_at = |i: usize| Some(u16::from_be_bytes([*p.get(i)?, *p.get(i + 1)?]));
    let name = |mut i: usize| loop {
        match *p.get(i)? {
            0 => return Some(i + 1),
            n if n >= 0xc0 => return Some(i + 2),
            n => i += n as usize + 1,
        }
    };
    let code = p.get(3)? & 15;
    let mut at = 12;
    for _ in 0..u16_at(4)? {
        at = name(at)? + 4;
    }
    let mut out = Vec::new();
    for _ in 0..u16_at(6)? {
        at = name(at)?;
        let (kind, len) = (u16_at(at)?, u16_at(at + 8)? as usize);
        let data = p.get(at + 10..at + 10 + len)?;
        if kind == 1 {
            out.push(IpAddr::from(<[u8; 4]>::try_from(data).ok()?));
        }
        at += 10 + len;
    }
    Some(if out.is_empty() { Err(format!("no address (status {code})")) } else { Ok(out) })
}

/// The JSON form of DNS over HTTPS, which Cloudflare and Google both answer on their own address.
fn doh(ip: &str, path: &str, host: &str, until: Instant) -> Result<Vec<IpAddr>, String> {
    let addr = SocketAddr::new(ip.parse().map_err(|_| "bad address")?, 443);
    let sock = web::Sock::connect(addr, until).map_err(|e| e.to_string())?;
    let r = web::fetch(web::tls(sock, ip, &web::config())?, "GET", ip, &format!("{path}?type=A&name={host}"), &[("accept", "application/dns-json")], b"")?;
    parse_doh(&r.body)
}

fn parse_doh(raw: &[u8]) -> Result<Vec<IpAddr>, String> {
    let v: Value = serde_json::from_slice(raw).map_err(|_| "not a DNS answer")?;
    let found: Vec<IpAddr> = v["Answer"].as_array().into_iter().flatten()
        .filter(|a| a["type"] == 1).filter_map(|a| a["data"].as_str()?.parse().ok()).collect();
    if found.is_empty() { Err(format!("no address (status {})", v["Status"])) } else { Ok(found) }
}

enum News {
    Found(Vec<IpAddr>),
    Dialled(IpAddr, Box<Result<web::Tls, String>>),
}

/// Connects to host:port, TLS included: all sources are asked at once and the first address that proves to be the real server wins.
pub fn connect(host: &str, port: u16, sources: &[Source], config: &Arc<ClientConfig>, until: Instant, verbose: bool) -> Result<web::Tls, String> {
    let (tx, rx) = mpsc::channel();
    let over = Arc::new(AtomicBool::new(false)); // the losers stop quietly
    let ask_until = until.min(Instant::now() + Duration::from_secs(5));
    for s in sources.iter().cloned() {
        let (tx, over, host) = (tx.clone(), over.clone(), host.to_string());
        std::thread::spawn(move || {
            let start = Instant::now();
            let found = (s.find)(&host, ask_until);
            if verbose && !over.load(Ordering::Relaxed) {
                match &found {
                    Ok(ips) => log(&format!("lookup {}: {} ({} ms)", s.name, ips.iter().map(ToString::to_string).collect::<Vec<_>>().join(" "), start.elapsed().as_millis())),
                    Err(e) => log(&format!("lookup {}: {}", s.name, short(e))),
                }
            }
            let _ = tx.send(News::Found(found.unwrap_or_default()));
        });
    }
    let (mut asking, mut dialling) = (sources.len(), 0);
    let (mut seen, mut failures) = (Vec::new(), Vec::new());
    let result = loop {
        if asking == 0 && dialling == 0 {
            break Err(if failures.is_empty() { format!("no address found for {host} (DNS blocked?)") }
                else { format!("could not connect to {host}: {}", failures.join("; ")) });
        }
        match rx.recv_timeout(until.saturating_duration_since(Instant::now())) {
            Ok(News::Found(ips)) => {
                asking -= 1;
                for ip in ips {
                    if seen.contains(&ip) {
                        continue;
                    }
                    let wait = STAGGER * seen.len() as u32;
                    seen.push(ip);
                    dialling += 1;
                    let (tx, over, host, config) = (tx.clone(), over.clone(), host.to_string(), config.clone());
                    std::thread::spawn(move || {
                        std::thread::sleep(wait);
                        if over.load(Ordering::Relaxed) {
                            return;
                        }
                        let limit = until.min(Instant::now() + Duration::from_secs(8));
                        let r = web::Sock::connect(SocketAddr::new(ip, port), limit).map_err(|e| e.to_string())
                            .and_then(|s| web::tls(s, &host, &config));
                        let _ = tx.send(News::Dialled(ip, Box::new(r)));
                    });
                }
            }
            Ok(News::Dialled(ip, r)) => match *r {
                Ok(tls) => {
                    log(&format!("connected to {ip}"));
                    break Ok(web::extend(tls, until));
                }
                Err(e) => {
                    dialling -= 1;
                    failures.push(format!("{ip}: {}", short(e)));
                }
            },
            Err(_) => break Err(format!("timed out ({})", failures.join("; "))),
        }
    };
    over.store(true, Ordering::Relaxed);
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixed(name: &str, ips: &[&str]) -> Source {
        let ips: Vec<IpAddr> = ips.iter().map(|i| i.parse().unwrap()).collect();
        Source::new(name, move |_, _| Ok(ips.clone()))
    }

    fn at(secs: u64) -> Instant {
        Instant::now() + Duration::from_secs(secs)
    }

    /// Nothing found, or nothing reachable: an error that says why, not a hang.
    #[test]
    fn failure_says_why() {
        let c = Arc::new(web::config());
        let none = Source::new("none", |_, _| Err("blocked".into()));
        assert!(connect("example.com", 1, &[none], &c, at(5), true).err().unwrap().contains("no address found"));
        assert!(connect("example.com", 1, &[fixed("dead", &["127.0.0.9"])], &c, at(5), false).err().unwrap().contains("127.0.0.9"));
        // a lookup that never answers ends at the deadline
        let hang = Source::new("hang", |_, _| { std::thread::sleep(Duration::from_secs(60)); Err(String::new()) });
        let start = Instant::now();
        assert!(connect("example.com", 1, &[hang], &c, at(1), false).is_err());
        assert!(start.elapsed() < Duration::from_secs(3));
    }

    #[test]
    fn doh_answers() {
        let ips = parse_doh(br#"{"Status":0,"Answer":[{"type":5,"data":"x.example."},{"type":1,"data":"104.16.24.84"},{"type":1,"data":"104.16.192.82"}]}"#).unwrap();
        assert_eq!(ips, [IpAddr::from([104, 16, 24, 84]), IpAddr::from([104, 16, 192, 82])]);
        assert!(parse_doh(br#"{"Status":3}"#).is_err());
        assert!(parse_doh(b"<html>blocked</html>").is_err());
    }

    #[test]
    fn own_servers_come_first() {
        let s = sources(" 87.101.204.72, not-an-ip ,85.194.70.174");
        assert_eq!(s.len(), sources("").len() + 2);
        assert!(s[0].name.contains("87.101.204.72") && s[1].name.contains("85.194.70.174"));
    }

    /// A DNS server on this machine that answers with a CNAME, then an address.
    #[test]
    fn plain_dns() {
        let server = UdpSocket::bind("127.0.0.1:0").unwrap();
        let addr = server.local_addr().unwrap();
        std::thread::spawn(move || {
            let mut b = [0; 512];
            let (n, from) = server.recv_from(&mut b).unwrap();
            let mut a = b[..n].to_vec();
            (a[2], a[3], a[7]) = (0x81, 0x80, 2);
            a.extend_from_slice(&[0xc0, 12, 0, 5, 0, 1, 0, 0, 0, 9, 0, 2, 0xc0, 12]);
            a.extend_from_slice(&[0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 9, 0, 4, 10, 1, 2, 3]);
            server.send_to(&a, from).unwrap();
        });
        assert_eq!(dns_at(addr, "a.example", at(3)), Ok(vec![IpAddr::from([10, 1, 2, 3])]));
        assert!(parse_dns(&[0; 5]).is_none());
        assert!(parse_dns(&[0, 0, 0x81, 0x83, 0, 0, 0, 0, 0, 0, 0, 0]).unwrap().unwrap_err().contains("status 3"));
    }
}
