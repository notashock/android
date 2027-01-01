package main

// The Rust helper (warp-rs) against an independent WireGuard: wireguard-go plays Cloudflare on this machine, with a DNS and a
// web server inside the tunnel. Run it with
//   cargo build --release --example peer --manifest-path ../warp-rs/Cargo.toml
//   WARP_PEER=<path to that example> go test -run Peer -v .
// WARP_PEER=go runs the same checks on this Go helper's own proxy, to compare.

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"io"
	mrand "math/rand"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"strings"
	"sync"
	"testing"
	"time"

	"golang.org/x/crypto/curve25519"
	"golang.org/x/net/dns/dnsmessage"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

func keyPair() (priv, pub []byte) {
	priv = make([]byte, 32)
	rand.Read(priv)
	pub, _ = curve25519.X25519(priv, curve25519.Basepoint)
	return
}

// relay sits between the two and adds a delay, and loses some packets, both ways.
func relay(t *testing.T, to int, delay time.Duration, loss float64) int {
	in, _ := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	out, _ := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: to})
	in.SetReadBuffer(4 << 20)
	out.SetReadBuffer(4 << 20)
	t.Cleanup(func() { in.Close(); out.Close() })
	var client *net.UDPAddr
	var mu sync.Mutex
	type pkt struct {
		b  []byte
		at time.Time
	}
	pipe := func(read func([]byte) (int, error), write func([]byte)) {
		q := make(chan pkt, 1<<16)
		go func() {
			for p := range q {
				time.Sleep(time.Until(p.at))
				write(p.b)
			}
		}()
		for {
			b := make([]byte, 2048)
			n, err := read(b)
			if err != nil {
				close(q)
				return
			}
			if mrand.Float64() >= loss {
				q <- pkt{b[:n], time.Now().Add(delay)}
			}
		}
	}
	go pipe(func(b []byte) (int, error) {
		n, a, err := in.ReadFromUDP(b)
		mu.Lock()
		client = a
		mu.Unlock()
		return n, err
	}, func(b []byte) { out.Write(b) })
	go pipe(func(b []byte) (int, error) { return out.Read(b) }, func(b []byte) {
		mu.Lock()
		a := client
		mu.Unlock()
		in.WriteToUDP(b, a)
	})
	return in.LocalAddr().(*net.UDPAddr).Port
}

func answerDNS(c net.PacketConn) {
	b := make([]byte, 1500)
	for {
		n, from, err := c.ReadFrom(b)
		if err != nil {
			return
		}
		var m dnsmessage.Message
		if m.Unpack(b[:n]) != nil {
			continue
		}
		q := m.Questions[0]
		m.Response, m.RecursionAvailable = true, true
		h := dnsmessage.ResourceHeader{Name: q.Name, Type: q.Type, Class: q.Class, TTL: 60}
		switch {
		case q.Name.String() == "missing.test.":
			m.RCode = dnsmessage.RCodeNameError
		case q.Name.String() == "v6.test." && q.Type == dnsmessage.TypeAAAA:
			m.Answers = []dnsmessage.Resource{{Header: h, Body: &dnsmessage.AAAAResource{AAAA: netip.MustParseAddr("fd00::80").As16()}}}
		case q.Name.String() != "v6.test." && q.Type == dnsmessage.TypeA:
			m.Answers = []dnsmessage.Resource{{Header: h, Body: &dnsmessage.AResource{A: [4]byte{10, 0, 0, 80}}}}
		}
		out, _ := m.Pack()
		c.WriteTo(out, from)
	}
}

func startPeer(t *testing.T, delay time.Duration, loss float64) (proxyURL *url.URL) {
	bin := os.Getenv("WARP_PEER")
	if bin == "" {
		t.Skip("set WARP_PEER")
	}
	srvPriv, srvPub := keyPair()
	cliPriv, cliPub := keyPair()
	tun, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("10.0.0.80"), netip.MustParseAddr("fd00::80")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	dev := device.NewDevice(tun, conn.NewStdNetBind(), device.NewLogger(device.LogLevelError, "server "))
	l, _ := net.ListenPacket("udp4", "127.0.0.1:0")
	port := l.LocalAddr().(*net.UDPAddr).Port
	l.Close()
	if err := dev.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\npublic_key=%s\nallowed_ip=172.16.0.2/32\nallowed_ip=fd00::2/128\n",
		hex.EncodeToString(srvPriv), port, hex.EncodeToString(cliPub))); err != nil {
		t.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(dev.Close)
	dns, err := tnet.ListenUDP(&net.UDPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 53})
	if err != nil {
		t.Fatal(err)
	}
	go answerDNS(dns)
	mux := http.NewServeMux()
	mux.HandleFunc("/hello", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "%s %s from %s, proxy headers: %d", r.Method, r.Host, r.RemoteAddr, len(r.Header["Proxy-Connection"]))
	})
	mux.HandleFunc("/bytes", func(w http.ResponseWriter, r *http.Request) {
		var n int64
		fmt.Sscan(r.URL.Query().Get("n"), &n)
		w.Header().Set("Content-Length", fmt.Sprint(n))
		io.CopyN(w, mrand.New(mrand.NewSource(n)), n)
	})
	mux.HandleFunc("/sum", func(w http.ResponseWriter, r *http.Request) {
		h := sha256.New()
		n, _ := io.Copy(h, r.Body)
		fmt.Fprintf(w, "%d %x", n, h.Sum(nil))
	})
	for _, a := range []string{"10.0.0.80:80", "[fd00::80]:80", "10.0.0.80:8080"} {
		web, err := tnet.ListenTCPAddrPort(netip.MustParseAddrPort(a))
		if err != nil {
			t.Fatal(err)
		}
		go http.Serve(web, mux)
	}
	acc := &account{PrivateKey: base64.StdEncoding.EncodeToString(cliPriv), PeerKey: base64.StdEncoding.EncodeToString(srvPub),
		V4: "172.16.0.2", V6: "fd00::2", Endpoint: fmt.Sprintf("127.0.0.1:%d", relay(t, port, delay, loss))}
	if bin == "go" {
		return goProxy(t, acc)
	}
	state := t.TempDir() + "/warp.json"
	save(state, acc)
	cmd := exec.Command(bin, state)
	cmd.Stderr = os.Stderr
	out, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		cmd.Process.Kill()
		cmd.Wait()
		t.Logf("helper used %v of CPU time", cmd.ProcessState.UserTime()+cmd.ProcessState.SystemTime())
	})
	line, _ := bufio.NewReader(out).ReadString('\n')
	u, _ := url.Parse("http://127.0.0.1:" + strings.TrimSpace(strings.TrimPrefix(line, "READY ")))
	return u
}

func goProxy(t *testing.T, a *account) *url.URL {
	tun, tnet, _ := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(a.V4), netip.MustParseAddr(a.V6)}, []netip.Addr{netip.MustParseAddr("1.1.1.1")}, 1280)
	dev := device.NewDevice(tun, conn.NewStdNetBind(), device.NewLogger(device.LogLevelSilent, ""))
	priv, _ := base64.StdEncoding.DecodeString(a.PrivateKey)
	peer, _ := base64.StdEncoding.DecodeString(a.PeerKey)
	dev.IpcSet(fmt.Sprintf("private_key=%s\npublic_key=%s\nendpoint=%s\nallowed_ip=0.0.0.0/0\nallowed_ip=::/0\n", hex.EncodeToString(priv), hex.EncodeToString(peer), a.Endpoint))
	dev.Up()
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	tr := &http.Transport{DialContext: tnet.DialContext, MaxIdleConnsPerHost: 8}
	go http.Serve(ln, &proxy{tnet: tnet, rp: &httputil.ReverseProxy{Director: func(*http.Request) {}, Transport: tr, FlushInterval: -1}})
	t.Cleanup(func() { ln.Close(); dev.Close() })
	u, _ := url.Parse("http://" + ln.Addr().String())
	return u
}

func plain(u *url.URL) *http.Client {
	return &http.Client{Timeout: 60 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(u)}}
}

// bare uses CONNECT, as for https sites
func bare(u *url.URL) *http.Client {
	return &http.Client{Timeout: 60 * time.Second, Transport: &http.Transport{DialContext: func(ctx context.Context, _, addr string) (net.Conn, error) {
		c, err := net.Dial("tcp", u.Host)
		if err != nil {
			return nil, err
		}
		fmt.Fprintf(c, "CONNECT %s HTTP/1.1\r\nHost: %s\r\n\r\n", addr, addr)
		line := make([]byte, 0, 200)
		for b := make([]byte, 1); !bytes.HasSuffix(line, []byte("\r\n\r\n")); line = append(line, b[0]) {
			if _, err := c.Read(b); err != nil {
				return nil, err
			}
		}
		if !strings.Contains(string(line[:15]), " 200") {
			c.Close()
			return nil, fmt.Errorf("proxy: %q", line)
		}
		return c, nil
	}}}
}

func get(c *http.Client, url string) (int, []byte, error) {
	r, err := c.Get(url)
	if err != nil {
		return 0, nil, err
	}
	defer r.Body.Close()
	b, err := io.ReadAll(r.Body)
	return r.StatusCode, b, err
}

func TestPeer(t *testing.T) {
	u := startPeer(t, 5*time.Millisecond, 0)
	for name, c := range map[string]*http.Client{"plain": plain(u), "connect": bare(u)} {
		t.Run(name, func(t *testing.T) {
			var from string
			for _, host := range []string{"a.test", "a.test", "b.test:8080", "10.0.0.80", "v6.test", "[fd00::80]"} {
				code, b, err := get(c, "http://"+host+"/hello")
				if err != nil || code != 200 || !strings.HasPrefix(string(b), "GET "+host+" from") || !strings.HasSuffix(string(b), "headers: 0") {
					t.Fatalf("%s: %d %q %v", host, code, b, err)
				}
				if f := strings.Fields(string(b))[3]; host == "a.test" && from != "" && f != from {
					t.Errorf("the connection was not used again: %s, %s", from, f)
				} else if host == "a.test" {
					from = f
				}
			}
			// Uploads: with a length, and chunked (length not known)
			data := make([]byte, 3<<20)
			mrand.New(mrand.NewSource(1)).Read(data)
			want := fmt.Sprintf("%d %x", len(data), sha256.Sum256(data))
			for _, body := range []io.Reader{bytes.NewReader(data), io.MultiReader(bytes.NewReader(data))} {
				r, err := c.Post("http://a.test/sum", "x/y", body)
				if err != nil {
					t.Fatal(err)
				}
				b, _ := io.ReadAll(r.Body)
				if string(b) != want {
					t.Errorf("upload: %s, want %s", b, want)
				}
			}
			// Many at once, each checked byte for byte
			var wg sync.WaitGroup
			for i := 0; i < 60; i++ {
				wg.Add(1)
				go func() {
					defer wg.Done()
					n := int64(200_000 + i)
					want := make([]byte, n)
					mrand.New(mrand.NewSource(n)).Read(want)
					if _, b, err := get(c, fmt.Sprintf("http://a.test/bytes?n=%d", n)); err != nil || !bytes.Equal(b, want) {
						t.Errorf("download %d: got %d bytes, %v", i, len(b), err)
					}
				}()
			}
			wg.Wait()
			if code, b, err := get(c, "http://missing.test/"); err == nil && code != 502 {
				t.Errorf("missing name: %d %q", code, b)
			}
			if code, b, err := get(c, "http://10.0.0.80:81/"); err == nil && code != 502 {
				t.Errorf("closed port: %d %q", code, b)
			}
		})
	}
	// A client that leaves in the middle must not hold up the others; a head that arrives in pieces is still a head
	for i := 0; i < 20; i++ {
		c, _ := net.Dial("tcp", u.Host)
		fmt.Fprintf(c, "GET http://a.test/bytes?n=50000000 HTTP/1.1\r\n\r\n")
		io.ReadFull(c, make([]byte, 1000))
		c.Close()
	}
	c, _ := net.Dial("tcp", u.Host)
	for _, s := range []string{"GET http://a.te", "st/hello HTTP/1.1\r\nHost: a", ".test\r\n\r", "\n"} {
		io.WriteString(c, s)
		time.Sleep(20 * time.Millisecond)
	}
	c.SetDeadline(time.Now().Add(5 * time.Second))
	b := make([]byte, 15)
	if io.ReadFull(c, b); string(b) != "HTTP/1.1 200 OK" {
		t.Errorf("head in pieces: %q", b)
	}
	if code, _, err := get(plain(u), "http://a.test/hello"); code != 200 {
		t.Error(code, err)
	}
}

func TestPeerSpeed(t *testing.T) {
	for _, line := range []struct {
		name  string
		delay time.Duration
		loss  float64
		n     int64
	}{{"fast line", 0, 0, 200 << 20}, {"40 ms", 20 * time.Millisecond, 0, 60 << 20}, {"40 ms, 1% lost", 20 * time.Millisecond, 0.01, 3 << 20}} {
		t.Run(line.name, func(t *testing.T) {
			u := startPeer(t, line.delay, line.loss)
			c := bare(u)
			for i := 0; i < 5; i++ { // the first packets may be the lost ones
				if _, _, err := get(c, "http://a.test/hello"); err == nil {
					break
				}
			}
			start := time.Now()
			r, err := c.Get(fmt.Sprintf("http://a.test/bytes?n=%d", line.n))
			if err != nil {
				t.Fatal(err)
			}
			n, err := io.Copy(io.Discard, r.Body)
			if n != line.n {
				t.Error(n, err)
			}
			t.Logf("%.0f Mbit/s down", float64(n)*8/1e6/time.Since(start).Seconds())
		})
	}
}
