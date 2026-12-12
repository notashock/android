//! Small URL helpers shared by the other modules (the Android app gets these from `android.net.Uri`).

/// The host of an address, lower-cased, without a leading `www.`; empty when it is not a URL.
pub fn host_of(url: &str) -> String {
    url::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
        .map(|h| h.strip_prefix("www.").map(str::to_string).unwrap_or(h))
        .unwrap_or_default()
}

/// A host without its ending: `7movies` for `7movies.ws`. Sites move between endings often, so the app keys them by this.
pub fn site_name(host: &str) -> String {
    match host.rfind('.') {
        Some(i) => host[..i].to_string(),
        None => host.to_string(),
    }
}

/// The registrable part of a host, roughly: `player.site.co.uk` → `site.co.uk`, `cdn.site.to` → `site.to`.
/// Good enough to tell "same site" from "another site" for the pop-up guard, without a public-suffix list.
pub fn base_domain(host: &str) -> String {
    let h = host.trim_end_matches('.').to_ascii_lowercase();
    if h.parse::<std::net::IpAddr>().is_ok() {
        return h;
    }
    let parts: Vec<&str> = h.split('.').collect();
    let n = parts.len();
    if n <= 2 {
        return h;
    }
    // two-level endings: co.uk, com.br, net.in, org.au, … (a short second label under a two-letter country code)
    let two_level = parts[n - 1].len() == 2 && matches!(parts[n - 2], "co" | "com" | "net" | "org" | "gov" | "edu" | "ac" | "or" | "ne" | "go");
    let keep = if two_level { 3 } else { 2 };
    parts[n - keep.min(n)..].join(".")
}

/// True for `http://…` and `https://…` addresses (case-insensitive), the only ones a list may carry.
pub fn is_http(url: &str) -> bool {
    let l = url.trim().to_ascii_lowercase();
    (l.starts_with("http://") || l.starts_with("https://")) && l.len() > 8
}

/// The address without its query and fragment.
pub fn plain(url: &str) -> &str {
    let end = url.find(['?', '#']).unwrap_or(url.len());
    &url[..end]
}

/// Percent-encodes a value for use in a URL path or query.
pub fn encode(v: &str) -> String {
    percent_encoding::utf8_percent_encode(v, percent_encoding::NON_ALPHANUMERIC).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base_domains() {
        assert_eq!(base_domain("www.bingr.to"), "bingr.to");
        assert_eq!(base_domain("a.b.cdn.site.com"), "site.com");
        assert_eq!(base_domain("player.site.co.uk"), "site.co.uk");
        assert_eq!(base_domain("x.site.com.br"), "site.com.br");
        assert_eq!(base_domain("site.in"), "site.in");
        assert_eq!(base_domain("127.0.0.1"), "127.0.0.1");
    }

    #[test]
    fn hosts() {
        assert_eq!(host_of("https://www.Example.com/a?b"), "example.com");
        assert_eq!(site_name("7movies.ws"), "7movies");
        assert_eq!(plain("https://a.b/c.m3u8?x=1#y"), "https://a.b/c.m3u8");
        assert!(is_http("HTTPS://x.y"));
        assert!(!is_http("ftp://x.y"));
    }
}
