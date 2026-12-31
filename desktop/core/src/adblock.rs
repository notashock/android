//! Domain blocklist for site pages (port of `AdBlock.java`): HaGeZi Pro mini + pop-up ads, refreshed weekly.

use std::collections::HashSet;

/// Where the list is kept: its author's GitLab copy, then GitHub (which has taken the account down more than once).
pub const MIRRORS: [&str; 2] = [
    "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/",
    "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/",
];
pub const LISTS: [&str; 2] = ["pro.mini-onlydomains.txt", "popupads-onlydomains.txt"];
/// Fewer lines than this is an error page or half a list.
pub const ENOUGH: usize = 10_000;
pub const WEEK_SECS: u64 = 7 * 24 * 3600;

#[derive(Default)]
pub struct Blocklist {
    hosts: HashSet<String>,
}

impl Blocklist {
    /// Reads one domain per line; `#` starts a note.
    pub fn add_text(&mut self, text: &str) {
        for line in text.lines().map(str::trim) {
            if !line.is_empty() && !line.starts_with('#') {
                self.hosts.insert(line.to_ascii_lowercase());
            }
        }
    }

    pub fn len(&self) -> usize {
        self.hosts.len()
    }

    pub fn is_empty(&self) -> bool {
        self.hosts.is_empty()
    }

    pub fn to_text(&self) -> String {
        self.hosts.iter().map(String::as_str).collect::<Vec<_>>().join("\n")
    }

    /// True for the host or any parent domain on the list (`a.ads.com` is blocked by `ads.com`).
    pub fn blocked(&self, host: &str) -> bool {
        let mut h = host;
        loop {
            if self.hosts.contains(h) {
                return true;
            }
            match h.find('.') {
                Some(i) => h = &h[i + 1..],
                None => return false,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parent_domains() {
        let mut b = Blocklist::default();
        b.add_text("# list\nads.com\n\npop.net\n");
        assert!(b.blocked("ads.com"));
        assert!(b.blocked("x.y.ads.com"));
        assert!(!b.blocked("myads.com"));
        assert!(!b.blocked("com"));
        assert_eq!(b.len(), 2);
    }
}
