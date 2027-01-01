//! User-space Cloudflare WARP (WireGuard) behind a local HTTP proxy: only the app's own traffic goes through it, and no
//! VPN permission is needed. `account` signs up, `resolve` and `web` reach the sign-up address, `tunnel` carries the traffic.
pub mod account;
pub mod proxy;
pub mod resolve;
pub mod tunnel;
pub mod web;

use std::io::Write;

/// A line for the app, which reads this process's output. A closed pipe means the app is gone; `watch_parent` ends us then.
pub fn say(line: &str) {
    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "{}", line.replace('\n', " "));
    let _ = out.flush();
}

/// Log lines go to the app's WARP log; only READY and FAIL lines mean anything to it.
pub fn log(msg: &str) {
    say(&format!("LOG {msg}"));
}

/// Keeps the log readable: the end of a long error text.
pub fn short(msg: impl ToString) -> String {
    let s = msg.to_string();
    let n = s.chars().count();
    if n > 110 { format!("...{}", s.chars().skip(n - 107).collect::<String>()) } else { s }
}
