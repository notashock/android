//! Just enough HTTPS for the helper's own three kinds of request (sign-up, DNS over HTTPS, the tunnel check): one request per
//! connection, small answers. It speaks HTTP/2 because Cloudflare answers the sign-up with 429 over plain HTTP/1.1.
use rustls::pki_types::ServerName;
use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::{Duration, Instant};

const LIMIT: usize = 1 << 16;

/// A TCP connection on which every read and write ends at a set time.
pub struct Sock {
    tcp: TcpStream,
    until: Instant,
}

impl Sock {
    pub fn connect(addr: SocketAddr, until: Instant) -> io::Result<Sock> {
        Ok(Sock { tcp: TcpStream::connect_timeout(&addr, left(until)?)?, until })
    }
}

fn left(until: Instant) -> io::Result<Duration> {
    until.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()).ok_or_else(|| io::ErrorKind::TimedOut.into())
}

impl Read for Sock {
    fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
        self.tcp.set_read_timeout(Some(left(self.until)?))?;
        self.tcp.read(b)
    }
}

impl Write for Sock {
    fn write(&mut self, b: &[u8]) -> io::Result<usize> {
        self.tcp.set_write_timeout(Some(left(self.until)?))?;
        self.tcp.write(b)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

pub type Tls = StreamOwned<ClientConnection, Sock>;

/// Moves the time by which everything on this connection must be over.
pub fn extend(mut tls: Tls, until: Instant) -> Tls {
    tls.sock.until = until;
    tls
}

pub fn config() -> ClientConfig {
    config_with(RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() })
}

#[allow(deprecated)] // for want of post-quantum key exchange; the provider that has it is several times the size
fn config_with(roots: RootCertStore) -> ClientConfig {
    let mut c = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions().expect("ring supports TLS 1.2 and 1.3")
        .with_root_certificates(roots).with_no_client_auth();
    c.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    c
}

/// Completes the TLS handshake, certificate check included.
pub fn tls(mut sock: Sock, host: &str, config: &ClientConfig) -> Result<Tls, String> {
    let name = ServerName::try_from(host.to_string()).map_err(|e| e.to_string())?;
    let mut conn = ClientConnection::new(Arc::new(config.clone()), name).map_err(|e| e.to_string())?;
    while conn.is_handshaking() {
        conn.complete_io(&mut sock).map_err(|e| e.to_string())?;
    }
    Ok(StreamOwned::new(conn, sock))
}

/// A connection to host:port through the HTTP proxy on this machine.
pub fn via_proxy(proxy: u16, host: &str, port: u16, until: Instant) -> Result<Sock, String> {
    let io = |e: io::Error| e.to_string();
    let mut s = Sock::connect(([127, 0, 0, 1], proxy).into(), until).map_err(io)?;
    s.write_all(format!("CONNECT {host}:{port} HTTP/1.1\r\nHost: {host}:{port}\r\n\r\n").as_bytes()).map_err(io)?;
    let mut head = Vec::new();
    while !head.ends_with(b"\r\n\r\n") {
        let mut b = [0];
        if s.read(&mut b).map_err(io)? == 0 || head.len() > 4096 {
            return Err("the proxy hung up".into());
        }
        head.push(b[0]);
    }
    let head = String::from_utf8_lossy(&head).into_owned();
    if head.split(' ').nth(1) == Some("200") { Ok(s) } else { Err(head.lines().next().unwrap_or_default().into()) }
}

#[derive(Debug)]
pub struct Response {
    pub status: u16,
    pub body: Vec<u8>,
}

/// One request, over whichever HTTP version the server picked. Header names must be lower case.
pub fn fetch(mut tls: Tls, method: &str, host: &str, path: &str, headers: &[(&str, &str)], body: &[u8]) -> Result<Response, String> {
    if tls.conn.alpn_protocol() == Some(b"h2") {
        h2(&mut tls, method, host, path, headers, body)
    } else {
        h1(&mut tls, method, host, path, headers, body)
    }
}

fn h1(s: &mut (impl Read + Write), method: &str, host: &str, path: &str, headers: &[(&str, &str)], body: &[u8]) -> Result<Response, String> {
    let mut req = format!("{method} {path} HTTP/1.1\r\nhost: {host}\r\nconnection: close\r\ncontent-length: {}\r\n", body.len());
    for (k, v) in headers {
        req += &format!("{k}: {v}\r\n");
    }
    let mut req = (req + "\r\n").into_bytes();
    req.extend_from_slice(body);
    s.write_all(&req).and_then(|()| s.flush()).map_err(|e| e.to_string())?;
    let (mut raw, mut buf) = (Vec::new(), [0; 4096]);
    while raw.len() < LIMIT {
        match s.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => raw.extend_from_slice(&buf[..n]),
            Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => break, // closed without TLS's goodbye
            Err(e) => return Err(e.to_string()),
        }
    }
    let end = raw.windows(4).position(|w| w == b"\r\n\r\n").ok_or("not an HTTP answer")?;
    let head = String::from_utf8_lossy(&raw[..end]).to_ascii_lowercase();
    let status = head.split(' ').nth(1).and_then(|s| s.get(..3)?.parse().ok()).ok_or("not an HTTP answer")?;
    let body = &raw[end + 4..];
    let chunked = head.lines().any(|l| l.starts_with("transfer-encoding:") && l.contains("chunked"));
    Ok(Response { status, body: if chunked { unchunk(body) } else { body.to_vec() } })
}

fn unchunk(mut b: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    while let Some(eol) = b.windows(2).position(|w| w == b"\r\n") {
        let size = std::str::from_utf8(&b[..eol]).ok().and_then(|s| usize::from_str_radix(s.split(';').next()?.trim(), 16).ok()).unwrap_or(0);
        let rest = &b[eol + 2..];
        if size == 0 || size > rest.len() {
            break;
        }
        out.extend_from_slice(&rest[..size]);
        b = rest.get(size + 2..).unwrap_or_default();
    }
    out
}

// HTTP/2 frame types and flags
const DATA: u8 = 0;
const HEADERS: u8 = 1;
const RST: u8 = 3;
const SETTINGS: u8 = 4;
const PING: u8 = 6;
const GOAWAY: u8 = 7;
const CONTINUATION: u8 = 9;
const END_STREAM: u8 = 1; // also ACK, on SETTINGS and PING
const END_HEADERS: u8 = 4;
const PADDED: u8 = 8;
const PRIORITY: u8 = 32;

fn frame(out: &mut Vec<u8>, kind: u8, flags: u8, stream: u32, payload: &[u8]) {
    out.extend_from_slice(&(payload.len() as u32).to_be_bytes()[1..]);
    out.extend_from_slice(&[kind, flags]);
    out.extend_from_slice(&stream.to_be_bytes());
    out.extend_from_slice(payload);
}

/// A header field sent as plain text, without HPACK's tables or Huffman coding.
fn field(out: &mut Vec<u8>, name: &str, value: &str) {
    out.push(0);
    for s in [name, value] {
        if s.len() < 127 {
            out.push(s.len() as u8);
        } else {
            out.push(127);
            let mut n = s.len() - 127;
            while n >= 128 {
                out.push(n as u8 | 128);
                n >>= 7;
            }
            out.push(n as u8);
        }
        out.extend_from_slice(s.as_bytes());
    }
}

fn h2(s: &mut (impl Read + Write), method: &str, host: &str, path: &str, headers: &[(&str, &str)], body: &[u8]) -> Result<Response, String> {
    let io = |e: io::Error| e.to_string();
    let mut fields = Vec::new();
    for (k, v) in [(":method", method), (":scheme", "https"), (":authority", host), (":path", path)].iter().chain(headers) {
        field(&mut fields, k, v);
    }
    if !body.is_empty() {
        field(&mut fields, "content-length", &body.len().to_string());
    }
    let mut out = b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".to_vec();
    frame(&mut out, SETTINGS, 0, 0, &[0, 2, 0, 0, 0, 0]); // no server push
    frame(&mut out, HEADERS, END_HEADERS | if body.is_empty() { END_STREAM } else { 0 }, 1, &fields);
    if !body.is_empty() {
        frame(&mut out, DATA, END_STREAM, 1, body); // a few hundred bytes: always within the first window
    }
    s.write_all(&out).and_then(|()| s.flush()).map_err(io)?;

    let (mut status, mut block, mut answer) = (None, Vec::new(), Vec::new());
    let mut ends = false; // END_STREAM came with headers that CONTINUATION frames still complete
    loop {
        let mut head = [0; 9];
        s.read_exact(&mut head).map_err(io)?;
        let len = u32::from_be_bytes([0, head[0], head[1], head[2]]) as usize;
        let (kind, flags) = (head[3], head[4]);
        let stream = u32::from_be_bytes([head[5], head[6], head[7], head[8]]) & 0x7fff_ffff;
        if len > LIMIT {
            return Err("oversized HTTP/2 frame".into());
        }
        let mut payload = vec![0; len];
        s.read_exact(&mut payload).map_err(io)?;
        let mut done = false;
        match kind {
            SETTINGS | PING if flags & END_STREAM == 0 => {
                let mut ack = Vec::new();
                frame(&mut ack, kind, END_STREAM, 0, if kind == PING { &payload } else { &[] });
                s.write_all(&ack).and_then(|()| s.flush()).map_err(io)?;
            }
            HEADERS if stream == 1 => {
                block = unpad(&payload, flags).ok_or("bad HTTP/2 frame")?.to_vec();
                if flags & PRIORITY != 0 {
                    block.drain(..5.min(block.len()));
                }
                ends = flags & END_STREAM != 0;
            }
            CONTINUATION if stream == 1 => block.extend_from_slice(&payload),
            DATA if stream == 1 => {
                answer.extend_from_slice(unpad(&payload, flags).ok_or("bad HTTP/2 frame")?);
                done = flags & END_STREAM != 0 || answer.len() >= LIMIT - 1; // the most the server may send without a window update
            }
            RST if stream == 1 => return Err("the server cancelled the request".into()),
            GOAWAY if payload.get(4..8) != Some(&[0; 4]) => return Err("the server closed the HTTP/2 connection".into()),
            _ => {}
        }
        if matches!(kind, HEADERS | CONTINUATION) && stream == 1 && flags & END_HEADERS != 0 {
            // Trailers have no status; a 1xx answer is followed by the real one
            status = status.filter(|s| *s >= 200).or(status_of(&block));
            done = ends;
        }
        if done {
            return Ok(Response { status: status.ok_or("no HTTP status")?, body: answer });
        }
    }
}

fn unpad(p: &[u8], flags: u8) -> Option<&[u8]> {
    if flags & PADDED == 0 {
        return Some(p);
    }
    p.get(1..p.len().checked_sub(*p.first()? as usize)?)
}

/// The :status of a header block. It always comes first, so the rest of HPACK is not needed.
fn status_of(mut b: &[u8]) -> Option<u16> {
    while b.first()? & 0xe0 == 0x20 { // a table size update, which may come before it
        let long = b[0] & 31 == 31;
        b = &b[1..];
        while long && b.first()? & 128 != 0 {
            b = &b[1..];
        }
        b = &b[long as usize..];
    }
    let first = b[0];
    if first & 128 != 0 {
        return [200, 204, 206, 304, 400, 404, 500].get((first & 127).checked_sub(8)? as usize).copied();
    }
    let index = if first & 0x40 != 0 { first & 63 } else { first & 15 };
    if !(8..=14).contains(&index) {
        return None;
    }
    let len = *b.get(1)?;
    let text = b.get(2..2 + (len & 127) as usize)?;
    if len & 128 == 0 {
        return std::str::from_utf8(text).ok()?.parse().ok();
    }
    // Huffman coded digits: 0 to 2 take five bits (0, 1, 2), 3 to 9 take six (25 to 31)
    let bits = text.iter().take(4).fold(0u64, |v, x| v << 8 | *x as u64) << (32 + 8 * (4 - text.len().min(4)));
    let (mut at, mut out) = (0, 0);
    for _ in 0..3 {
        let five = (bits << at >> 59) as u16;
        let six = (bits << at >> 58) as u16;
        let (digit, n) = if five < 3 { (five, 5) } else if (25..=31).contains(&six) { (six - 22, 6) } else { return None };
        out = out * 10 + digit;
        at += n;
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn status_codes() {
        assert_eq!(status_of(&[0x88]), Some(200));
        assert_eq!(status_of(&[0x3f, 0xe1, 0x1f, 0x8d]), Some(404));
        assert_eq!(status_of(&[0x20, 0x8c]), Some(400));
        assert_eq!(status_of(b"\x48\x03403"), Some(403));
        assert_eq!(status_of(&[0x48, 0x82, 0x64, 0x02]), Some(302)); // RFC 7541 C.4 and C.6
        assert_eq!(status_of(&[0x48, 0x83, 0x64, 0x0e, 0xff]), Some(307));
        assert_eq!(status_of(&[0x08, 0x83, 0x68, 0x4f, 0xff]), Some(429)); // sent without indexing
        assert_eq!(status_of(&[]), None);
        assert_eq!(status_of(&[0x48, 0x83]), None);
    }

    #[test]
    fn chunks() {
        assert_eq!(unchunk(b"4\r\nwarp\r\n3;x=y\r\n=on\r\n0\r\n\r\n"), b"warp=on");
        assert_eq!(unchunk(b"zz\r\n"), b"");
    }

    /// A stream that answers with fixed bytes and keeps what was sent.
    struct Fake(io::Cursor<Vec<u8>>, Vec<u8>);
    impl Read for Fake {
        fn read(&mut self, b: &mut [u8]) -> io::Result<usize> { self.0.read(b) }
    }
    impl Write for Fake {
        fn write(&mut self, b: &[u8]) -> io::Result<usize> { self.1.write(b) }
        fn flush(&mut self) -> io::Result<()> { Ok(()) }
    }

    #[test]
    fn http2_padding_continuation_and_settings() {
        let mut a = Vec::new();
        frame(&mut a, SETTINGS, 0, 0, &[]);
        frame(&mut a, HEADERS, PADDED, 1, &[2, 0x48, 0, 0]);
        frame(&mut a, CONTINUATION, END_HEADERS, 1, b"\x03429");
        frame(&mut a, DATA, PADDED, 1, b"\x01hi\0");
        frame(&mut a, DATA, END_STREAM, 1, b"!");
        let mut f = Fake(io::Cursor::new(a), Vec::new());
        let r = h2(&mut f, "GET", "x", "/", &[], b"").unwrap();
        assert_eq!((r.status, r.body.as_slice()), (429, &b"hi!"[..]));
        assert!(f.1.ends_with(&[0, 0, 0, 4, 1, 0, 0, 0, 0]), "settings must be acknowledged");
        assert!(h2(&mut Fake(io::Cursor::new(vec![0; 3]), Vec::new()), "GET", "x", "/", &[], b"").is_err());
    }
}
