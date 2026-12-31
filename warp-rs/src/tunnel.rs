//! The tunnel and the proxy in front of it, on one thread: WireGuard (boringtun) packs the packets of a user-space TCP/IP stack
//! (smoltcp), and every connection to the local port gets a TCP connection inside. Nothing is copied to another thread, and
//! with no traffic the loop wakes about once a second.
use crate::account::{key, Account};
use crate::log;
use crate::proxy::{self, Body};
use boringtun::noise::{Tunn, TunnResult};
use boringtun::x25519::{PublicKey, StaticSecret};
use polling::{Event, Events, Poller};
use smoltcp::iface::{Config, Interface, SocketHandle, SocketSet};
use smoltcp::phy::{Device, DeviceCapabilities, Medium, RxToken, TxToken};
use smoltcp::socket::{dns, tcp};
use smoltcp::time::{Duration as Span, Instant as Stamp};
use smoltcp::wire::{DnsQueryType, HardwareAddress, IpAddress, IpCidr};
use std::collections::{HashMap, VecDeque};
use std::io::{ErrorKind, Read, Write};
use std::net::{Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

const MTU: usize = 1280;
/// What a server may send ahead: 1 MB keeps a 100 ms path at 80 Mbit/s. The memory is only used once data really queues up.
const RECEIVE: usize = 1 << 20;
const SEND: usize = 1 << 18;
/// Packets handled before the connections get their turn
const BATCH: usize = 256;
const QUEUE: usize = 1024;
const DIAL: Duration = Duration::from_secs(15);
/// Once either side has hung up, how long the other may stay silent
const LINGER: Duration = Duration::from_secs(60);

const UDP: usize = 0;
const LISTENER: usize = 1;

pub struct Tunnel {
    pub port: u16,
    poller: Arc<Poller>,
    endpoint: mpsc::Sender<SocketAddr>,
    thread: std::thread::JoinHandle<String>,
}

impl Tunnel {
    /// Starts over with another WARP address.
    pub fn endpoint(&self, addr: SocketAddr) {
        let _ = self.endpoint.send(addr);
        let _ = self.poller.notify();
    }

    /// Waits for as long as the tunnel runs; returns why it ended.
    pub fn wait(self) -> String {
        self.thread.join().unwrap_or_else(|_| "tunnel crashed".into())
    }
}

/// Opens the local proxy port. Nothing gets through before `endpoint` names a server.
pub fn start(acc: &Account) -> Result<Tunnel, String> {
    let io = |e: std::io::Error| e.to_string();
    let udp = socket2::Socket::new(socket2::Domain::IPV4, socket2::Type::DGRAM, None).map_err(io)?;
    let _ = udp.set_recv_buffer_size(4 << 20); // the system may allow less
    let _ = udp.set_send_buffer_size(1 << 20);
    udp.bind(&SocketAddr::from(([0, 0, 0, 0], 0)).into()).map_err(io)?;
    udp.set_nonblocking(true).map_err(io)?;
    let listener = TcpListener::bind("127.0.0.1:0").map_err(io)?;
    listener.set_nonblocking(true).map_err(io)?;
    let port = listener.local_addr().map_err(io)?.port();

    let mut dev = Queues::default();
    let mut config = Config::new(HardwareAddress::Ip);
    config.random_seed = random();
    let mut iface = Interface::new(config, &mut dev, Stamp::ZERO);
    let v4: Ipv4Addr = acc.v4.split('/').next().unwrap_or_default().parse().map_err(|_| "the account has no address")?;
    let v6: Option<Ipv6Addr> = acc.v6.split('/').next().unwrap_or_default().parse().ok();
    iface.update_ip_addrs(|a| {
        let _ = a.push(IpCidr::new(v4.into(), 32));
        if let Some(v6) = v6 {
            let _ = a.push(IpCidr::new(v6.into(), 128));
        }
    });
    let _ = iface.routes_mut().add_default_ipv4_route(v4);
    if let Some(v6) = v6 {
        let _ = iface.routes_mut().add_default_ipv6_route(v6);
    }
    let mut sockets = SocketSet::new(Vec::new());
    let dns = sockets.add(dns::Socket::new(&[IpAddress::v4(1, 1, 1, 1), IpAddress::v4(1, 0, 0, 1)], Vec::new()));

    let poller = Arc::new(Poller::new().map_err(io)?);
    let (tx, rx) = mpsc::channel();
    let run = Loop {
        poller: poller.clone(), endpoints: rx, udp: udp.into(), listener,
        keys: (key(&acc.private_key).ok_or("bad private key")?, key(&acc.peer_key).ok_or("bad peer key")?),
        wg: None, index: random() as u32 >> 8, pending: None, dev, epoch: Instant::now(), local_port: random() as u16,
        net: Net { iface, sockets, dns }, conns: HashMap::new(), closing: Vec::new(), next: LISTENER + 1,
    };
    let thread = std::thread::Builder::new().name("tunnel".into()).spawn(move || match run.run() {
        Ok(never) => never,
        Err(e) => format!("tunnel: {e}"),
    }).map_err(io)?;
    Ok(Tunnel { port, poller, endpoint: tx, thread })
}

fn random() -> u64 {
    let mut b = [0; 8];
    let _ = ring::rand::SecureRandom::fill(&ring::rand::SystemRandom::new(), &mut b);
    u64::from_le_bytes(b)
}

/// The network card of the TCP/IP stack: two queues of plain IP packets.
#[derive(Default)]
struct Queues {
    rx: VecDeque<Vec<u8>>,
    tx: VecDeque<Vec<u8>>,
}

struct Rx(Vec<u8>);
struct Tx<'a>(&'a mut VecDeque<Vec<u8>>);

impl RxToken for Rx {
    fn consume<R, F: FnOnce(&[u8]) -> R>(self, f: F) -> R {
        f(&self.0)
    }
}

impl TxToken for Tx<'_> {
    fn consume<R, F: FnOnce(&mut [u8]) -> R>(self, len: usize, f: F) -> R {
        let mut b = vec![0; len];
        let r = f(&mut b);
        self.0.push_back(b);
        r
    }
}

impl Device for Queues {
    type RxToken<'a> = Rx;
    type TxToken<'a> = Tx<'a>;
    fn receive(&mut self, _: Stamp) -> Option<(Rx, Tx<'_>)> {
        Some((Rx(self.rx.pop_front()?), Tx(&mut self.tx)))
    }
    fn transmit(&mut self, _: Stamp) -> Option<Tx<'_>> {
        (self.tx.len() < QUEUE).then_some(Tx(&mut self.tx))
    }
    fn capabilities(&self) -> DeviceCapabilities {
        let mut c = DeviceCapabilities::default();
        c.medium = Medium::Ip;
        c.max_transmission_unit = MTU;
        c
    }
}

struct Net {
    iface: Interface,
    sockets: SocketSet<'static>,
    dns: SocketHandle,
}

/// The far end of a client's connection.
enum Remote {
    None,
    Lookup(dns::QueryHandle, bool), // true: asking for IPv6 addresses, as there were no IPv4 ones
    Dial(SocketHandle, Vec<IpAddress>, Instant),
    Open(SocketHandle),
}

struct Conn {
    sock: TcpStream,
    // What the last read or write said; the poller says when that changes
    readable: bool,
    writable: bool,
    armed: (bool, bool),
    /// Bytes from the client not looked at yet
    input: Vec<u8>,
    /// Bytes for the server and for the client that wait for room
    up: Vec<u8>,
    down: Vec<u8>,
    body: Body,
    connect: bool,
    target: (String, u16),
    remote: Remote,
    client_done: bool,
    /// When this connection is given up, if anything is awaited
    until: Option<Instant>,
}

#[derive(PartialEq)]
enum Next {
    Wait,
    /// Has more to do right away
    Again,
    Close,
}

struct Loop {
    poller: Arc<Poller>,
    endpoints: mpsc::Receiver<SocketAddr>,
    udp: UdpSocket,
    listener: TcpListener,
    keys: ([u8; 32], [u8; 32]),
    wg: Option<(Tunn, SocketAddr)>,
    index: u32,
    /// A packet the system had no room for
    pending: Option<Vec<u8>>,
    dev: Queues,
    epoch: Instant,
    local_port: u16,
    net: Net,
    conns: HashMap<usize, Conn>,
    /// Tunnel sockets whose client is gone, until their goodbye is through
    closing: Vec<(SocketHandle, Instant)>,
    next: usize,
}

impl Loop {
    fn stamp(&self) -> Stamp {
        Stamp::from_micros(self.epoch.elapsed().as_micros() as i64)
    }

    fn run(mut self) -> std::io::Result<String> {
        // SAFETY: both sockets live as long as the poller's use of them (they are owned by self, next to it)
        unsafe {
            self.poller.add(&self.udp, Event::readable(UDP))?;
            self.poller.add(&self.listener, Event::readable(LISTENER))?;
        }
        let mut events = Events::new();
        let mut buf = vec![0; 1 << 16];
        let (mut tick, mut busy) = (Instant::now(), Instant::now());
        let mut again = false;
        loop {
            // WireGuard's own timers: handshakes, keepalives
            let every = Duration::from_millis(if busy.elapsed() < Duration::from_secs(10) { 250 } else { 1000 });
            let stamp = self.stamp();
            let mut wait = every.saturating_sub(tick.elapsed());
            if let Some(d) = self.net.iface.poll_delay(stamp, &self.net.sockets) {
                wait = wait.min(d.into());
            }
            if again {
                wait = Duration::ZERO;
            }
            events.clear();
            if let Err(e) = self.poller.wait(&mut events, Some(wait)) {
                if e.kind() != ErrorKind::Interrupted {
                    return Err(e);
                }
            }
            while let Ok(addr) = self.endpoints.try_recv() {
                self.index = self.index.wrapping_add(1) & 0xff_ffff;
                let wg = Tunn::new(StaticSecret::from(self.keys.0), PublicKey::from(self.keys.1), None, Some(25), self.index, None);
                self.wg = Some((wg, addr));
                self.pending = None;
            }
            let (mut udp_event, mut listener_event) = (false, false);
            for e in events.iter() {
                match e.key {
                    UDP => udp_event = true,
                    LISTENER => listener_event = true,
                    k => if let Some(c) = self.conns.get_mut(&k) {
                        c.readable |= e.readable;
                        c.writable |= e.writable;
                        c.armed = (false, false); // events come once
                    },
                }
            }
            if listener_event {
                self.accept()?;
            }
            if tick.elapsed() >= every {
                tick = Instant::now();
                if let Some((wg, to)) = &mut self.wg {
                    if let TunnResult::WriteToNetwork(p) = wg.update_timers(&mut buf) {
                        let _ = self.udp.send_to(p, *to);
                    }
                }
            }
            let got = self.receive(&mut buf);
            if got > 0 {
                busy = Instant::now();
            }
            let stamp = self.stamp();
            self.net.iface.poll(stamp, &mut self.dev, &mut self.net.sockets);
            again = self.serve() || got == BATCH;
            let stamp = self.stamp();
            self.net.iface.poll(stamp, &mut self.dev, &mut self.net.sockets);
            self.reap();
            if !self.dev.tx.is_empty() {
                busy = Instant::now();
            }
            self.send(&mut buf);
            if udp_event || self.pending.is_some() {
                self.poller.modify(&self.udp, Event::new(UDP, true, self.pending.is_some()))?;
            }
        }
    }

    fn accept(&mut self) -> std::io::Result<()> {
        loop {
            match self.listener.accept() {
                Ok((sock, _)) => {
                    let _ = sock.set_nodelay(true);
                    let id = self.next;
                    self.next += 1;
                    // SAFETY: serve() takes the socket out of the poller before it drops it
                    if sock.set_nonblocking(true).is_err() || unsafe { self.poller.add(&sock, Event::none(id)) }.is_err() {
                        continue;
                    }
                    self.conns.insert(id, Conn {
                        sock, readable: true, writable: true, armed: (false, false), input: Vec::new(), up: Vec::new(), down: Vec::new(),
                        body: Body::Head, connect: false, target: Default::default(), remote: Remote::None, client_done: false, until: None,
                    });
                }
                Err(e) if e.kind() == ErrorKind::WouldBlock => break,
                Err(e) if matches!(e.kind(), ErrorKind::Interrupted | ErrorKind::ConnectionAborted | ErrorKind::ConnectionReset) => {}
                Err(e) => {
                    log(&format!("accept: {e}")); // most likely out of file descriptors: let some connections end first
                    std::thread::sleep(Duration::from_millis(100));
                    break;
                }
            }
        }
        self.poller.modify(&self.listener, Event::readable(LISTENER))
    }

    /// Unpacks what arrived from WARP. Returns how many datagrams there were.
    fn receive(&mut self, buf: &mut [u8]) -> usize {
        let mut plain = [0; 2048];
        for n in 0..BATCH {
            let len = match self.udp.recv_from(buf) {
                Ok((len, _)) => len,
                Err(e) if e.kind() == ErrorKind::WouldBlock => return n,
                Err(_) => continue, // Windows reports an earlier send's ICMP error here
            };
            let Some((wg, to)) = &mut self.wg else { continue };
            let mut input = &buf[..len];
            loop {
                match wg.decapsulate(None, input, &mut plain) {
                    TunnResult::WriteToNetwork(p) => {
                        let _ = self.udp.send_to(p, *to);
                        input = &[]; // asks for the packets that waited for the handshake
                    }
                    TunnResult::WriteToTunnelV4(p, _) | TunnResult::WriteToTunnelV6(p, _) => {
                        self.dev.rx.push_back(p.to_vec());
                        break;
                    }
                    TunnResult::Done | TunnResult::Err(_) => break,
                }
            }
        }
        BATCH
    }

    /// Packs and sends what the TCP/IP stack has queued.
    fn send(&mut self, buf: &mut [u8]) {
        let Some((wg, to)) = &mut self.wg else { return self.dev.tx.clear() };
        loop {
            if let Some(p) = &self.pending {
                match self.udp.send_to(p, *to) {
                    Err(e) if e.kind() == ErrorKind::WouldBlock => return,
                    _ => self.pending = None, // sent, or no network just now: TCP sends it again
                }
            }
            let Some(plain) = self.dev.tx.pop_front() else { return };
            if let TunnResult::WriteToNetwork(p) = wg.encapsulate(&plain, buf) {
                match self.udp.send_to(p, *to) {
                    Err(e) if e.kind() == ErrorKind::WouldBlock => self.pending = Some(p.to_vec()),
                    _ => {}
                }
            }
        }
    }

    /// Moves every connection along. True if one has more to do at once.
    fn serve(&mut self) -> bool {
        let mut again = false;
        let now = Instant::now();
        let mut gone = Vec::new();
        for (&id, c) in &mut self.conns {
            let mut next = c.step(&mut self.net, &mut self.local_port, &mut self.closing, now);
            let want = (!c.readable && c.wants_input(&self.net), !c.writable && c.has_output(&self.net));
            if next != Next::Close && c.armed != want {
                c.armed = want;
                if self.poller.modify(&c.sock, Event::new(id, want.0, want.1)).is_err() {
                    next = Next::Close;
                }
            }
            match next {
                Next::Wait => {}
                Next::Again => again = true,
                Next::Close => gone.push(id),
            }
        }
        for id in gone {
            if let Some(mut c) = self.conns.remove(&id) {
                c.hang_up(&mut self.net, &mut self.closing);
                let _ = self.poller.delete(&c.sock);
            }
        }
        again
    }

    /// Frees the tunnel sockets that are finished with.
    fn reap(&mut self) {
        let sockets = &mut self.net.sockets;
        self.closing.retain(|&(h, since)| {
            let s = sockets.get_mut::<tcp::Socket>(h);
            match s.state() {
                tcp::State::Closed | tcp::State::TimeWait => {
                    sockets.remove(h);
                    false
                }
                _ => {
                    if since.elapsed() > DIAL {
                        s.abort();
                    }
                    true
                }
            }
        });
    }
}

impl Conn {
    fn wants_input(&self, net: &Net) -> bool {
        !self.client_done && self.up.is_empty() && match self.remote {
            Remote::None => true,
            Remote::Open(h) => { let s = net.sockets.get::<tcp::Socket>(h); s.may_send() && s.can_send() }
            _ => false,
        }
    }

    fn has_output(&self, net: &Net) -> bool {
        !self.down.is_empty() || matches!(self.remote, Remote::Open(h) if net.sockets.get::<tcp::Socket>(h).can_recv())
    }

    /// Lets go of the far end: a connection says goodbye, a half made one is dropped.
    fn hang_up(&mut self, net: &mut Net, closing: &mut Vec<(SocketHandle, Instant)>) {
        match std::mem::replace(&mut self.remote, Remote::None) {
            Remote::None => {}
            Remote::Lookup(q, _) => net.sockets.get_mut::<dns::Socket>(net.dns).cancel_query(q),
            Remote::Dial(h, ..) => {
                net.sockets.get_mut::<tcp::Socket>(h).abort();
                closing.push((h, Instant::now()));
            }
            Remote::Open(h) => {
                let s = net.sockets.get_mut::<tcp::Socket>(h);
                // Data nobody will read: a reset stops the server from sending the rest
                if s.may_recv() { s.abort() } else { s.close() }
                closing.push((h, Instant::now()));
            }
        }
    }

    fn step(&mut self, net: &mut Net, local_port: &mut u16, closing: &mut Vec<(SocketHandle, Instant)>, now: Instant) -> Next {
        if self.until.is_some_and(|t| now >= t) {
            if matches!(self.remote, Remote::Lookup(..) | Remote::Dial(..)) {
                return self.refuse("504 Gateway Timeout", "no answer through WARP");
            }
            return Next::Close;
        }
        // Requests: at the start, and between the plain ones that share a connection
        loop {
            if self.readable && !self.connect && self.wants_input(net) && self.input.len() < 1 << 16 {
                let mut b = [0; 16384];
                match self.sock.read(&mut b) {
                    Ok(0) => self.client_done = true,
                    Ok(n) => self.input.extend_from_slice(&b[..n]),
                    Err(e) if e.kind() == ErrorKind::WouldBlock => self.readable = false,
                    Err(e) if e.kind() == ErrorKind::Interrupted => {}
                    Err(_) => return Next::Close,
                }
            }
            if let Err(end) = self.requests(net, closing, now) {
                return end;
            }
            match self.reach(net, local_port, now) {
                Some(Next::Again) => {}
                Some(end) => return end,
                None => break,
            }
        }
        let Remote::Open(h) = self.remote else {
            return if self.client_done { Next::Close } else if self.readable && self.wants_input(net) { Next::Again } else { Next::Wait };
        };
        let next = self.carry(net.sockets.get_mut(h), now);
        // Plain requests are read a piece at a time: go on until the client's side is empty, only then does the poller watch it
        if next == Next::Wait && !self.connect && self.readable && self.wants_input(net) { Next::Again } else { next }
    }

    /// Splits what the client sent into requests, and passes them on to `up`.
    fn requests(&mut self, net: &mut Net, closing: &mut Vec<(SocketHandle, Instant)>, now: Instant) -> Result<(), Next> {
        while !self.input.is_empty() && !matches!(self.remote, Remote::Lookup(..) | Remote::Dial(..)) {
            match &mut self.body {
                Body::Raw => self.up.append(&mut self.input),
                Body::Left(n) => {
                    let take = self.input.len().min(usize::try_from(*n).unwrap_or(usize::MAX));
                    *n -= take as u64;
                    if *n == 0 {
                        self.body = Body::Head;
                    }
                    self.up.extend(self.input.drain(..take));
                }
                Body::Head => {
                    let Some(end) = proxy::head_end(&self.input) else {
                        return if self.input.len() >= 1 << 16 { Err(self.refuse("431 Request Header Fields Too Large", "")) } else { Ok(()) };
                    };
                    let Some(r) = proxy::parse(&self.input[..end]) else {
                        return Err(self.refuse("400 Bad Request", "not a proxy request"));
                    };
                    let target = (r.host, r.port);
                    // Another server, or a bare connection: a client asks for that only once it has the whole previous answer
                    if r.connect || target != self.target || matches!(self.remote, Remote::None) {
                        self.hang_up(net, closing);
                        self.target = target;
                        self.until = Some(now + DIAL);
                    }
                    self.input.drain(..end);
                    self.up.extend_from_slice(&r.head);
                    self.connect = r.connect;
                    self.body = r.body;
                    if matches!(self.remote, Remote::None) {
                        return Ok(());
                    }
                }
            }
        }
        Ok(())
    }

    /// Finds the server's address and connects to it. None: nothing to do now; Again: open, or a new step to look at.
    fn reach(&mut self, net: &mut Net, local_port: &mut u16, now: Instant) -> Option<Next> {
        let mut found = match &mut self.remote {
            Remote::None => {
                self.until?; // no request yet
                match self.target.0.parse::<std::net::IpAddr>() {
                    Ok(ip) => vec![ip.into()],
                    Err(_) => return Some(self.lookup(net, false)),
                }
            }
            Remote::Lookup(q, v6) => {
                let v6 = *v6;
                match net.sockets.get_mut::<dns::Socket>(net.dns).get_query_result(*q) {
                    Err(dns::GetQueryResultError::Pending) => return None,
                    Ok(ips) if !ips.is_empty() => ips.to_vec(),
                    _ if !v6 => return Some(self.lookup(net, true)),
                    _ => {
                        self.remote = Remote::None; // the query is over
                        return Some(self.refuse("502 Bad Gateway", "name not found"));
                    }
                }
            }
            Remote::Dial(h, rest, since) => {
                let s = net.sockets.get_mut::<tcp::Socket>(*h);
                if s.may_send() {
                    self.remote = Remote::Open(*h);
                    self.until = None;
                    if self.connect {
                        self.down.extend_from_slice(b"HTTP/1.1 200 Connection established\r\n\r\n");
                    }
                    return Some(Next::Again);
                }
                let late = !rest.is_empty() && now.duration_since(*since) > Duration::from_secs(5);
                if s.state() != tcp::State::Closed && !late {
                    return None;
                }
                net.sockets.remove(*h);
                std::mem::take(rest)
            }
            Remote::Open(_) => return None,
        };
        self.remote = Remote::None;
        while !found.is_empty() {
            let ip = found.remove(0);
            let mut s = tcp::Socket::new(tcp::SocketBuffer::new(vec![0; RECEIVE]), tcp::SocketBuffer::new(vec![0; SEND]));
            s.set_nagle_enabled(false);
            s.set_congestion_control(tcp::CongestionControl::Cubic);
            s.set_keep_alive(Some(Span::from_secs(45)));
            s.set_timeout(Some(Span::from_secs(120)));
            *local_port = if *local_port < 10_000 || *local_port == u16::MAX { 10_000 } else { *local_port + 1 };
            // Fails for an IPv6 address when WARP gave us none
            if s.connect(net.iface.context(), (ip, self.target.1), *local_port).is_ok() {
                self.remote = Remote::Dial(net.sockets.add(s), found, now);
                return None;
            }
        }
        Some(self.refuse("502 Bad Gateway", "could not connect"))
    }

    fn lookup(&mut self, net: &mut Net, v6: bool) -> Next {
        let kind = if v6 { DnsQueryType::Aaaa } else { DnsQueryType::A };
        match net.sockets.get_mut::<dns::Socket>(net.dns).start_query(net.iface.context(), &self.target.0, kind) {
            Ok(q) => {
                self.remote = Remote::Lookup(q, v6);
                Next::Wait
            }
            Err(_) => {
                self.remote = Remote::None;
                self.refuse("502 Bad Gateway", "bad name")
            }
        }
    }

    /// Answers the client itself, and is done with it.
    fn refuse(&mut self, status: &str, why: &str) -> Next {
        let _ = self.sock.write_all(format!("HTTP/1.1 {status}\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{why}", why.len()).as_bytes());
        let _ = self.sock.shutdown(Shutdown::Write);
        Next::Close
    }

    /// Carries bytes both ways, without a copy in between where nothing waits.
    fn carry(&mut self, s: &mut tcp::Socket, now: Instant) -> Next {
        let mut moved = false;
        // Client to server
        if !self.up.is_empty() {
            match s.send_slice(&self.up) {
                Ok(n) => {
                    self.up.drain(..n);
                    moved |= n > 0;
                }
                Err(_) => self.up.clear(), // the server is not listening any more; it may still be answering
            }
        }
        let mut budget = SEND;
        while self.connect && self.readable && !self.client_done && self.up.is_empty() && s.can_send() && budget > 0 {
            match s.send(|b| match self.sock.read(b) { Ok(n) => (n, Ok(n)), Err(e) => (0, Err(e)) }) {
                Ok(Ok(0)) => self.client_done = true,
                Ok(Ok(n)) => {
                    moved = true;
                    budget = budget.saturating_sub(n);
                }
                Ok(Err(e)) if e.kind() == ErrorKind::WouldBlock => self.readable = false,
                Ok(Err(e)) if e.kind() == ErrorKind::Interrupted => {}
                _ => return Next::Close,
            }
        }
        if self.client_done && self.up.is_empty() && s.may_send() {
            s.close(); // our half; the server may still finish its answer
        }
        // Server to client
        while self.writable {
            let r = if !self.down.is_empty() {
                self.sock.write(&self.down).map(|n| drop(self.down.drain(..n)))
            } else if s.can_recv() {
                match s.recv(|b| match self.sock.write(b) { Ok(n) => (n, Ok(())), Err(e) => (0, Err(e)) }) {
                    Ok(r) => r,
                    Err(_) => break,
                }
            } else {
                break;
            };
            match r {
                Ok(()) => moved = true,
                Err(e) if e.kind() == ErrorKind::WouldBlock => self.writable = false,
                Err(e) if e.kind() == ErrorKind::Interrupted => {}
                Err(_) => return Next::Close,
            }
        }
        if !s.may_recv() && !s.can_recv() && self.down.is_empty() {
            let _ = self.sock.shutdown(Shutdown::Write);
            return Next::Close;
        }
        if self.client_done && (moved || self.until.is_none()) {
            self.until = Some(now + LINGER);
        }
        if budget == 0 { Next::Again } else { Next::Wait }
    }
}
