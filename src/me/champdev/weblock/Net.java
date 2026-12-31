package me.champdev.weblock;

import android.webkit.CookieManager;

import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * The connections streams are fetched over: one OkHttp client for the player and the stream test, so the test leaves a warm
 * connection behind and a server with HTTP/2 sends all pieces over one. Follows WARP like the page (Warp.proxyFor).
 */
final class Net {
    static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36";

    static final OkHttpClient http = new OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .proxySelector(new ProxySelector() {
            @Override public List<Proxy> select(URI u) { return Collections.singletonList(Warp.proxyFor(u.getHost())); }
            @Override public void connectFailed(URI u, SocketAddress a, IOException e) { }
        }).build();

    /** For the stream test: short waits, a stream that needs longer is no good anyway. */
    private static final OkHttpClient quick = http.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build();

    static Probe.Http probe(Map<String, String> headers) {
        return (url, from, max) -> {
            Request.Builder r = new Request.Builder().url(url);
            for (Map.Entry<String, String> h : headers.entrySet()) try { r.header(h.getKey(), h.getValue()); } catch (IllegalArgumentException ignored) { }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.isEmpty()) r.header("Cookie", cookie);
            if (from > 0) r.header("Range", "bytes=" + from + "-");
            long at = System.nanoTime();
            try (Response a = quick.newCall(r.build()).execute()) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[1 << 14];
                InputStream in = a.body().byteStream();
                for (int n; out.size() < max && (n = in.read(b, 0, Math.min(b.length, max - out.size()))) > 0; ) out.write(b, 0, n);
                return new Probe.Answer(a.code(), out.toByteArray(), Math.max(1, (System.nanoTime() - at) / 1000000), a.request().url().toString());
            } catch (IllegalArgumentException e) { throw new IOException(e); }
        };
    }

    private Net() { }
}
