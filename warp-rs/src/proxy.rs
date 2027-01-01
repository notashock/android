//! What an app says to an HTTP proxy, and what the proxy passes on.

/// How much of what the client sends still belongs to the current request.
#[derive(Debug, PartialEq)]
pub enum Body {
    /// Nothing: the next byte starts a new request
    Head,
    Left(u64),
    /// Everything from here on, whatever it is
    Raw,
}

#[derive(Debug, PartialEq)]
pub struct Request {
    pub host: String,
    pub port: u16,
    /// CONNECT: the client wants a bare connection
    pub connect: bool,
    /// The head to send to the server (empty for CONNECT)
    pub head: Vec<u8>,
    pub body: Body,
}

/// Where the head at the start of `buf` ends, blank line included.
pub fn head_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n").map(|i| i + 4)
}

/// Reads one request head. The proxy's own headers are dropped; the rest, cookies and odd bytes included, passes unchanged.
pub fn parse(head: &[u8]) -> Option<Request> {
    let mut lines = head.strip_suffix(b"\r\n\r\n")?.split(|&b| b == b'\n').map(|l| l.strip_suffix(b"\r").unwrap_or(l));
    let first = std::str::from_utf8(lines.next()?).ok()?;
    let mut words = first.split(' ');
    let (method, target, version) = (words.next()?, words.next()?, words.next()?);
    if method == "CONNECT" {
        let (host, port) = host_port(target, 443)?;
        return Some(Request { host, port, connect: true, head: Vec::new(), body: Body::Raw });
    }
    let rest = target.get(..7).filter(|s| s.eq_ignore_ascii_case("http://")).and(target.get(7..))?;
    let (authority, path) = rest.split_at(rest.find(['/', '?']).unwrap_or(rest.len()));
    let (host, port) = host_port(authority.rsplit('@').next()?, 80)?;
    let slash = if path.starts_with('/') { "" } else { "/" };
    let mut out = format!("{method} {slash}{path} {version}\r\n").into_bytes();
    let mut body = Body::Head;
    let mut named = false;
    for line in lines {
        let colon = line.iter().position(|&b| b == b':')?;
        let name = line[..colon].to_ascii_lowercase();
        let value = String::from_utf8_lossy(&line[colon + 1..]).trim().to_ascii_lowercase();
        match name.as_slice() {
            b"connection" | b"keep-alive" | b"te" | b"upgrade" => continue,
            n if n.starts_with(b"proxy-") => continue,
            b"content-length" if body != Body::Raw => body = value.parse().map(|n| if n == 0 { Body::Head } else { Body::Left(n) }).ok()?,
            b"transfer-encoding" => body = Body::Raw,
            b"host" => named = true,
            _ => {}
        }
        out.extend_from_slice(line);
        out.extend_from_slice(b"\r\n");
    }
    if !named {
        out.extend_from_slice(format!("Host: {authority}\r\n").as_bytes());
    }
    // A chunked upload's end is not looked for, so its connection can't carry another request
    if body == Body::Raw {
        out.extend_from_slice(b"Connection: close\r\n");
    }
    out.extend_from_slice(b"\r\n");
    Some(Request { host, port, connect: false, head: out, body })
}

/// host, host:port or [v6]:port
fn host_port(s: &str, default: u16) -> Option<(String, u16)> {
    let (host, port) = match s.strip_prefix('[') {
        Some(v6) => {
            let (h, p) = v6.split_once(']')?;
            (h, p.strip_prefix(':'))
        }
        None => s.split_once(':').map_or((s, None), |(h, p)| (h, Some(p))),
    };
    if host.is_empty() {
        return None;
    }
    Some((host.to_ascii_lowercase(), port.filter(|p| !p.is_empty()).map_or(Some(default), |p| p.parse().ok())?))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connect() {
        let r = parse(b"CONNECT Example.com:8443 HTTP/1.1\r\nHost: x\r\n\r\n").unwrap();
        assert_eq!((r.host.as_str(), r.port, r.connect, r.body), ("example.com", 8443, true, Body::Raw));
        let r = parse(b"CONNECT [2606:4700::1]:443 HTTP/1.1\r\n\r\n").unwrap();
        assert_eq!((r.host.as_str(), r.port), ("2606:4700::1", 443));
        assert!(parse(b"CONNECT :443 HTTP/1.1\r\n\r\n").is_none());
        assert!(parse(b"CONNECT a:99999 HTTP/1.1\r\n\r\n").is_none());
    }

    #[test]
    fn plain_requests_lose_only_the_proxys_headers() {
        let r = parse(b"GET http://tv.example:8080/live/a.ts?u=1 HTTP/1.1\r\nHost: tv.example:8080\r\nProxy-Connection: keep-alive\r\nConnection: keep-alive\r\nCookie: \xff=1\r\n\r\n").unwrap();
        assert_eq!(r.head, b"GET /live/a.ts?u=1 HTTP/1.1\r\nHost: tv.example:8080\r\nCookie: \xff=1\r\n\r\n");
        assert_eq!((r.host.as_str(), r.port, r.connect, r.body), ("tv.example", 8080, false, Body::Head));
        assert_eq!(parse(b"GET http://a?x HTTP/1.1\r\n\r\n").unwrap().head, b"GET /?x HTTP/1.1\r\nHost: a\r\n\r\n");
    }

    #[test]
    fn bodies() {
        let body = |h: &str| parse(format!("POST http://a/ HTTP/1.1\r\n{h}\r\n\r\n").as_bytes()).map(|r| r.body);
        assert_eq!(body("Content-Length: 12"), Some(Body::Left(12)));
        assert_eq!(body("Content-Length: 0"), Some(Body::Head));
        assert_eq!(body("Transfer-Encoding: chunked"), Some(Body::Raw));
        assert_eq!(body("Content-Length: -1"), None);
    }

    #[test]
    fn nonsense() {
        for bad in ["GET / HTTP/1.1\r\n\r\n", "GET https://a/ HTTP/1.1\r\n\r\n", "\r\n\r\n", "GET\r\n\r\n", "GET http://a/ HTTP/1.1\r\nno colon\r\n\r\n"] {
            assert!(parse(bad.as_bytes()).is_none(), "{bad}");
        }
        assert_eq!(head_end(b"GET / HTTP/1.1\r\n\r\nrest"), Some(18));
    }
}
