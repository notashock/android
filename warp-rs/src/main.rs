//! Usage: warp <stateDir>
//! Prints "READY <port>" once traffic flows through WARP, or "FAIL <reason>" and exits. Ends with the app that started it.
use std::path::Path;
use std::time::{Duration, Instant};
use warp::{account::Account, log, resolve, say, tunnel, web};

/// WARP answers on many UDP ports; ISPs that block 2408 usually miss the others.
const ENDPOINTS: [&str; 8] = [
    "162.159.192.1:2408", "162.159.192.1:500", "162.159.192.1:1701", "162.159.192.1:4500",
    "162.159.195.1:2408", "162.159.193.1:854", "162.159.192.1:894", "162.159.195.1:908",
];

fn main() {
    watch_parent();
    if let Err(e) = run() {
        say(&format!("FAIL {e}"));
        std::process::exit(1);
    }
}

fn run() -> Result<(), String> {
    let dir = std::env::args().nth(1).ok_or("usage: warp <stateDir>")?;
    let path = Path::new(&dir).join("warp.json");
    let mut acc = match Account::load(&path) {
        Some(a) => a,
        None => {
            // DNS servers the user typed in Settings (their ISP's, from the router) are asked first
            let a = Account::register_retry(&resolve::sources(&std::env::var("WARP_DNS").unwrap_or_default()))
                .map_err(|e| format!("register: {e}"))?;
            a.save(&path);
            a
        }
    };
    log("account ok, starting tunnel");
    let tunnel = tunnel::start(&acc)?;

    // The endpoint that worked last time first, then the others until traffic flows
    let last = Some(acc.endpoint.clone()).filter(|e| !e.is_empty());
    for ep in last.iter().map(String::as_str).chain(ENDPOINTS) {
        let Ok(addr) = ep.parse() else { continue };
        tunnel.endpoint(addr);
        match works(tunnel.port) {
            Ok(()) => {
                if acc.endpoint != ep {
                    acc.endpoint = ep.to_string();
                    acc.save(&path);
                }
                say(&format!("READY {}", tunnel.port));
                return Err(tunnel.wait()); // runs until the app ends it
            }
            Err(e) => log(&format!("check {ep}: {}", warp::short(e))),
        }
    }
    Err("no WARP endpoint reachable".into())
}

/// Asks Cloudflare, through the tunnel, whether the request arrived over WARP.
fn works(port: u16) -> Result<(), String> {
    let host = "www.cloudflare.com";
    let sock = web::via_proxy(port, host, 443, Instant::now() + Duration::from_secs(6))?;
    let r = web::fetch(web::tls(sock, host, &web::config())?, "GET", host, "/cdn-cgi/trace", &[], b"")?;
    if String::from_utf8_lossy(&r.body).contains("warp=on") { Ok(()) } else { Err("not routed through WARP".into()) }
}

/// Ends with the app: the parent changes once the app is gone. Not by watching stdin: some devices (issue #20) hand it over
/// closed or unreadable, and the helper quit at once without a word.
#[cfg(unix)]
fn watch_parent() {
    let parent = std::os::unix::process::parent_id();
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_secs(2));
        if std::os::unix::process::parent_id() != parent {
            std::process::exit(0);
        }
    });
}

/// A Windows parent's id stays after it ends: its closed stdin says it instead.
#[cfg(not(unix))]
fn watch_parent() {
    std::thread::spawn(|| {
        let _ = std::io::copy(&mut std::io::stdin(), &mut std::io::sink());
        std::process::exit(0);
    });
}
