package me.champdev.weblock;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds a title's stream on a site without showing the site: the second runner of the race (WebActivity), and the player's way to a
 * fresh address or another site when a film stops. It opens the title's page behind the screen, muted, presses Play the way the site
 * screen does, tests the first stream that shows up (Probe) and closes the page. Main thread, except where noted.
 */
final class Resolver {
    static final class Found {
        Intent from;             // the title on that site, as WebActivity opens it
        Sniffer.Hit hit;
        Map<String, String> headers;
        List<String> subs;
        String subLabels, pageUrl, pageTitle;
        Probe.Result test;
        long ms, at;             // how long it took, and when it was found (uptime)

        boolean fresh() { return SystemClock.uptimeMillis() - at < Race.SPARE_FRESH_MS; }
        String site() { return String.valueOf(from.getStringExtra("site")); }
        String key() { return keyOf(from); }
    }

    interface Done {
        void found(Found f);
        void failed(String why);
    }

    /** The pages open now: a site's service worker names no page with its requests. */
    private static final List<Resolver> open = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** The page this service worker's request belongs to, or null. Any thread. */
    static Resolver of(WebResourceRequest r) {
        for (Resolver x : open) if (!x.over && x.mine(r)) return x;
        return null;
    }


    final Activity screen;
    final ViewGroup root;
    final Intent from;
    final int season, episode;
    final boolean asIs;       // the very page (a fresh address for the stream that ran out), not the title's page
    final Done done;
    final long startedAt = SystemClock.uptimeMillis();
    final String siteUrl;
    WebView web;
    Sniffer sniffer;
    static final String PERSON = "asks for a person";
    boolean over, waitEpisode, extended, troubled, person;
    long loadedAt;
    int tests;   // running now
    volatile String query, pick;
    int[] press;
    int loads;
    // ---- a stream in this audio language only (PlayerActivity.hunt) ----
    String want;              // two letters; null: any stream will do
    boolean anime, trusted;   // trusted: a site from the list of sites in that language
    boolean asked, pressed;   // the page was asked for its language and server buttons; the one that names the language was pressed
    boolean several;          // a button that only says it has several was pressed: the stream itself has to name the language
    int others;               // playlists looked at beside the first
    Sniffer.Hit here;         // what the page plays, in another language or without a word of it
    Probe.Result hereTest;
    String stage = "opening";   // how far it is, for the pill over the film (PlayerActivity.searchPill)
    Runnable news;            // called when that changes
    final Map<String, String[]> choices = new java.util.LinkedHashMap<>();   // key -> {label, on, kind}

    Resolver(Activity screen, ViewGroup root, Intent from, int season, int episode, boolean asIs, Done done) {
        this.screen = screen;
        this.root = root;
        this.from = from;
        this.season = season;
        this.episode = episode;
        this.asIs = asIs;
        this.done = done;
        siteUrl = String.valueOf(from.getStringExtra("siteUrl"));
        query = pick = asIs ? null : from.getStringExtra("q");
    }

    static String keyOf(Intent site) { return Sites.name(Sites.hostOf(site.getStringExtra("siteUrl"))); }

    /** Two pages at once are too much for a device with little memory: there the sites take turns. */
    static boolean roomForTwo() {
        ActivityManager am = App.app.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(m);
        return !am.isLowRamDevice() && !m.lowMemory && m.totalMem > 1800L << 20;
    }

    /** How many pages may be looked at behind a playing film: a second one only where memory is plentiful. */
    static int roomBehind() {
        ActivityManager am = App.app.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(m);
        return !am.isLowRamDevice() && !m.lowMemory && m.totalMem > 5000L << 20 && m.availMem > 1500L << 20 ? 2 : 1;
    }

    // ---- sites that have a film without a language: not asked again for an hour. Main thread ----

    private static final Map<String, Long> without = new HashMap<>();

    private static String film(Intent site, int season, int episode, String code) { return site.getStringExtra("imdb") + " " + season + " " + episode + " " + code + " " + keyOf(site); }

    static boolean lacks(Intent site, int season, int episode, String code) {
        Long at = without.get(film(site, season, episode, code));
        return at != null && SystemClock.uptimeMillis() - at < 3600000;
    }

    static void remember(Intent site, int season, int episode, String code) {
        if (without.size() > 500) without.clear();
        without.put(film(site, season, episode, code), SystemClock.uptimeMillis());
        WebActivity.siteLacks(keyOf(site), code);
    }

    /** You asked by hand: every site is asked again. */
    static void forget() { without.clear(); }

    private void stage(String now) {
        if (over || now.equals(stage)) return;
        stage = now;
        if (news != null) news.run();
    }

    /** WARP is on or off for the whole web engine: a site that needs it the other way cannot load beside this one. */
    static boolean canRun(Intent site) {
        return Warp.state != Warp.State.ON || Warp.bypassed(WebActivity.siteOf(String.valueOf(Uri.parse(site.getStringExtra("siteUrl")).getHost()))) == Warp.direct;
    }

    void start() {
        open.add(this);
        sniffer = new Sniffer(() -> { }, this::stream);
        web = new WebView(new android.view.ContextThemeWrapper(App.app, R.style.AppTheme));
        WebActivity.settings(web, false);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(web, true);
        web.setWebViewClient(client);
        web.addJavascriptInterface(new Bridge(), "AnantPlay");
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, WebActivity.frameScript(App.app), Collections.singleton("*"));
        } catch (IOException ignored) { }
        // On screen as far as the web engine knows (a page that is not visible does not start its video), under everything else
        web.setAlpha(0.01f);
        web.setFocusable(false);
        web.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        web.onResume();
        web.resumeTimers();
        App.main.postDelayed(limit, Race.limit(asIs ? 0 : WebActivity.siteRanks().usualMs(keyOf(from)), query != null));
        String url = from.getStringExtra("url");
        if (asIs || episode <= 0 || !from.getBooleanExtra("series", false)) { load(url); return; }
        Catalog.Title t = WebActivity.titleOf(from);
        String audio = "en".equals(want) ? "dub" : "ja".equals(want) ? "sub" : WebActivity.subOrDub(WebActivity.siteOf(String.valueOf(Uri.parse(siteUrl).getHost())));
        App.io.execute(() -> {
            String link = WebActivity.episodeLink(t, siteUrl, Math.max(1, season), episode, audio);
            App.main.post(() -> {
                if (over) return;
                if (link != null) query = pick = null;
                else { waitEpisode = true; press = new int[]{Math.max(1, season), episode}; }
                load(link != null ? link : url);
            });
        });
    }

    private void load(String url) {
        if (url == null) { fail("no address"); return; }
        web.loadUrl(url);
    }

    // A stream that is being tested when the time is up gets to finish its test
    final Runnable limit = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis(), more = troubled ? 0 : Race.more(now - startedAt, loadedAt == 0 ? -1 : now - loadedAt);
            if (more > 0) App.main.postDelayed(this, more);
            else if ((tests > 0 || sniffer.has()) && !extended) { extended = true; App.main.postDelayed(this, Race.TEST_MS); }
            else if (here != null) missing();
            else fail(person ? PERSON : "no video in time");
        }
    };

    void fail(String why) {
        if (over) return;
        android.util.Log.i("resolver", from.getStringExtra("site") + ": " + why);
        cancel();
        done.failed(why);
    }

    /** Stops and closes the page; nothing is reported any more. */
    void cancel() {
        if (over) return;
        over = true;
        open.remove(this);
        App.main.removeCallbacks(limit);
        if (web == null) return;
        web.stopLoading();
        web.removeJavascriptInterface("AnantPlay");
        web.setWebViewClient(new WebViewClient());
        if (web.getParent() != null) ((ViewGroup) web.getParent()).removeView(web);
        web.destroy();
        web = null;
    }

    // A stream showed up on the page
    private void stream() {
        if (over || waitEpisode) return;
        Sniffer.Hit hit = sniffer.best();
        if (hit == null) return;
        if (WebActivity.pageOnly(hit.url)) { fail("only its own page plays it"); return; }
        Found f = new Found();
        f.from = from;
        f.hit = hit;
        f.pageUrl = String.valueOf(web.getUrl());
        f.pageTitle = String.valueOf(web.getTitle());
        String ua = web.getSettings().getUserAgentString(), page = web.getUrl();
        tests++;
        stage("testing");
        App.io.execute(() -> {
            Probe.Whole w = whole(sniffer, hit, ua, page);
            Probe.Result r = w.test;
            Sniffer.Hit film = f.hit = ((Sniffer.Hit) w.stream.tag).with(w.audio);
            f.headers = WebActivity.streamHeaders(film, ua, page);
            boolean half = r.silent() || r.soundOnly();
            // that the playlist names the language is not enough: its sound has to come
            boolean silent = want != null && !film.dash && r.verdict != Probe.Verdict.DEAD && r.langs.contains(want) && !Probe.voice(Net.probe(f.headers), film.url, want);
            android.util.Log.i("resolver", from.getStringExtra("site") + " " + r + (half ? r.silent() ? ", no sound" : ", no picture" : film.audio.isEmpty() ? "" : ", sound apart") + " " + film.url);
            App.main.post(() -> {
                tests--;
                if (over) return;
                if (r.verdict == Probe.Verdict.DEAD || half) {   // the page may try another server by itself
                    sniffer.drop(hit.url);
                    if (sniffer.has()) stream(); else sniffer.fresh();
                    return;
                }
                if (want != null && (silent || !r.speaks(want, pressed, trusted))) { if (film != hit) sniffer.drop(hit.url); for (String a : film.audio) sniffer.drop(a); notInIt(film, r); return; }
                finish(f, r);
            });
        });
    }

    /** Tests a page's stream, and finds its sound when that comes apart (Probe.whole). Not on the main thread. */
    static Probe.Whole whole(Sniffer sniffer, Sniffer.Hit hit, String ua, String page) {
        java.util.function.Function<Sniffer.Hit, Probe.Stream> as = h -> new Probe.Stream(h.url, h.dash, Net.probe(WebActivity.streamHeaders(h, ua, page)), h);
        return Probe.whole(as.apply(hit), hit.progressive, () -> {
            List<Probe.Stream> out = new ArrayList<>();
            for (Sniffer.Hit h : sniffer.others(hit.url)) out.add(as.apply(h));
            return out;
        }, Probe.SOUND_WAIT_MS);
    }

    private void finish(Found f, Probe.Result r) {
        f.test = r;
        f.subs = new ArrayList<>(sniffer.subtitles());
        f.subLabels = new JSONObject(sniffer.subLabels).toString();
        f.at = SystemClock.uptimeMillis();
        f.ms = f.at - startedAt;
        cancel();
        done.found(f);
    }

    /** A good stream, in another language or without a word of it. */
    private void notInIt(Sniffer.Hit hit, Probe.Result r) {
        if (here == null) { here = hit; hereTest = r; }
        sniffer.drop(hit.url);
        // one quality says nothing of the languages: the playlist that does may have been asked for too
        if (r.langs.isEmpty() && others++ < 3 && sniffer.has()) { stream(); return; }
        if (asked) { sniffer.fresh(); return; }
        // the page may have a button for the one wanted (assets/language.js)
        asked = true;
        stage("asking");
        App.main.removeCallbacks(limit);   // the page has shown that it works: its own time from here
        try {
            String short3 = new org.json.JSONArray(Lang.short3(want)).toString();
            web.evaluateJavascript("postMessage({ap:'lang',names:" + new org.json.JSONArray(Lang.names(want, anime)) + ",short:" + short3.toUpperCase(java.util.Locale.ROOT)
                + ",codes:" + new JSONObject().put("c", new org.json.JSONArray(short3).put(want)).getJSONArray("c") + "},'*')", null);
        } catch (org.json.JSONException ignored) { }
        App.main.postDelayed(this::noChoice, 16000);
    }

    private void noChoice() { if (!over && !pressed && !several) missing(); }

    /** The page has the film, and no way to the language. */
    private void missing() {
        remember(from, season, episode, want);
        fail("not in " + want);
    }

    /** The button that was found is pressed next, or plays already (`on`). */
    private void pressing(boolean on, boolean sure) {
        if (sure) pressed = true; else several = true;
        if (on && sure && here != null) {
            Found f = new Found();
            f.from = from;
            f.hit = here;
            f.pageUrl = String.valueOf(web.getUrl());
            f.pageTitle = String.valueOf(web.getTitle());
            f.headers = WebActivity.streamHeaders(here, web.getSettings().getUserAgentString(), web.getUrl());
            if (hereTest.speaks(want, true, trusted)) { finish(f, hereTest); return; }
            missing();
            return;
        }
        sniffer.switching();
        App.main.removeCallbacks(limit);
        App.main.postDelayed(() -> { if (!over) missing(); }, 20000);
        App.main.postDelayed(() -> { if (!over && !sniffer.has()) web.evaluateJavascript("postMessage({fp:'play'},'*')", null); }, 4000);
    }

    private void choose() {
        if (over || pressed || several || !asked) return;
        for (String kind : new String[]{"a", "s"}) for (Map.Entry<String, String[]> e : choices.entrySet()) {
            String[] v = e.getValue();
            if (!v[2].equals(kind) || !Lang.names(v[0], want, anime)) continue;
            android.util.Log.i("resolver", from.getStringExtra("site") + ": " + v[0]);
            pressing(!v[1].isEmpty(), true);
            if (!v[1].isEmpty() || over) return;   // it plays already
            web.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(e.getKey()) + ",kind:'" + kind + "',label:" + JSONObject.quote(v[0]) + "},'*')", null);
            return;
        }
    }

    private void press() {
        if (over || press == null) return;
        web.evaluateJavascript("postMessage({fp:'episode',s:" + press[0] + ",e:" + press[1] + "},'*')", null);
    }

    private final WebViewClient client = new WebViewClient() {
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            String url = r.getUrl().toString();
            String scheme = String.valueOf(r.getUrl().getScheme()).toLowerCase(java.util.Locale.ROOT);
            if (scheme.matches("about|data|blob|javascript")) return false;
            return !scheme.matches("https?") || r.isForMainFrame() && !r.isRedirect() && !WebActivity.sameSite(url, v.getUrl()) && !WebActivity.sameSite(url, siteUrl);
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {   // any WebView thread
            sniffer.request(r.getUrl().toString(), r.getRequestHeaders());
            String host = r.getUrl().getHost();
            if (host == null || r.isForMainFrame()) return null;
            return AdBlock.enabled() && AdBlock.blocked(host) && !WebActivity.sameSite("https://" + host, siteUrl)
                ? new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0])) : null;
        }

        @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { if (!over) sniffer.page(url); }

        @Override public void onPageFinished(WebView v, String url) {
            if (over || loads++ > 8) return;
            loadedAt = SystemClock.uptimeMillis();
            WebActivity.lateFrameScript(v);
            String title = String.valueOf(v.getTitle());
            if (title.startsWith("Just a moment") || title.startsWith("Attention Required")) {
                // it often passes by itself a few seconds later; the app does not touch it
                stage("check");
                person = troubled = true;
                App.main.removeCallbacks(limit);
                App.main.postDelayed(limit, Race.TROUBLE_MS);
                return;
            }
            if (person) {
                person = troubled = false;
                App.main.removeCallbacks(limit);
                App.main.postDelayed(limit, Race.limit(0, query != null));
            }
            stage("waiting");
            if (query != null) search(query, false);
            else if (pick != null) search(pick, true);
            else if (press != null) App.main.postDelayed(Resolver.this::press, 2500);
            else for (long at : new long[]{1500, 5000}) App.main.postDelayed(() -> { if (!over && !sniffer.has()) web.evaluateJavascript("postMessage({fp:'play'},'*')", null); }, at);
        }

        @Override public void onReceivedError(WebView v, WebResourceRequest r, android.webkit.WebResourceError e) {
            if (r.isForMainFrame() && !String.valueOf(e.getDescription()).contains("ERR_ABORTED")) fail("page did not load");
        }

        @Override public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
            if (r.isForMainFrame() && (e.getStatusCode() == 404 || e.getStatusCode() == 410 || e.getStatusCode() >= 500)) fail("page answered " + e.getStatusCode());
        }

        // The page's process died (memory): without this the whole app goes with it
        @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) { fail("page crashed"); return true; }
    };

    private void search(String q, boolean pickOnly) {
        try { web.evaluateJavascript(WebActivity.searchScript(App.app, q, from.getStringExtra("year"), pickOnly), null); } catch (IOException ignored) { }
    }

    /** What the page scripts (frame.js, autosearch.js) call: the part of WebActivity.Bridge that finds streams. JavaBridge thread. */
    public final class Bridge {
        @JavascriptInterface public void servers(String json, int gen) {
            App.main.post(() -> {
                try {
                    org.json.JSONArray a = new org.json.JSONArray(json);
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        choices.put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : "", o.optString("kind")});
                    }
                } catch (org.json.JSONException ignored) { }
                choose();
            });
        }
        // language.js found the button (`on`: that language plays already; `several`: it only says that there are more)
        @JavascriptInterface public void language(boolean on, boolean several) {
            App.main.post(() -> { if (!over && asked && !pressed && !Resolver.this.several) pressing(on, !several); });
        }
        // the page has none, and a player in a frame of it answers a moment later: then the longer look through its server lists
        @JavascriptInterface public void noLanguage() {
            App.main.postDelayed(() -> { if (!over && asked && !pressed && !several) web.evaluateJavascript("postMessage({fp:'servers',gen:1},'*')", null); }, 1500);
        }
        // and when that is through too, nothing is left to wait for
        @JavascriptInterface public void scanDone() { App.main.postDelayed(() -> { if (asked) noChoice(); }, 2000); }
        // the page says it cannot play this: 6 s more, in case it goes on to another server by itself
        @JavascriptInterface public void trouble(String what) {
            App.main.post(() -> {
                if (over || tests > 0 || sniffer.has() || asked || waitEpisode) return;
                android.util.Log.i("resolver", from.getStringExtra("site") + ": trouble on the page: " + what);
                troubled = true;
                App.main.removeCallbacks(limit);
                App.main.postDelayed(limit, Race.TROUBLE_MS);
            });
        }
        @JavascriptInterface public void videoPlaying() { }
        @JavascriptInterface public void clicked(String href) { }
        @JavascriptInterface public void poster(String src) { }
        @JavascriptInterface public boolean adultSite() { return false; }
        @JavascriptInterface public boolean lightPages() { return true; }
        @JavascriptInterface public boolean cleanVideo() { return false; }
        @JavascriptInterface public boolean pointer() { return false; }

        @JavascriptInterface public void subtitle(String url, String label, String page) { if (url.matches("(?i)https?://.+")) sniffer.subtitle(url, label); }
        @JavascriptInterface public void stream(String url, boolean dash, String referer, String origin) { sniffer.manifest(url, dash, headers(referer, origin)); }
        @JavascriptInterface public void file(String url, String referer, String origin) { sniffer.progressive(url, headers(referer, origin)); }

        @JavascriptInterface public void searched() { query = null; }

        // the title was pressed among the results: its page is next, then its episode or Play
        @JavascriptInterface public void picked() {
            pick = null;
            App.main.postDelayed(() -> {
                if (over) return;
                if (press != null) press(); else if (!sniffer.has()) web.evaluateJavascript("postMessage({fp:'play'},'*')", null);
            }, 4000);
        }

        @JavascriptInterface public void episodeFound() {
            App.main.post(() -> {
                if (over || !waitEpisode) return;
                waitEpisode = false;
                press = null;
                sniffer.switching();   // the first episode's stream is not the one
            });
        }

        private Map<String, String> headers(String referer, String origin) {
            Map<String, String> h = new HashMap<>();
            if (!referer.isEmpty()) h.put("Referer", referer);
            if (!origin.isEmpty()) h.put("Origin", origin);
            return h;
        }
    }

    /** A service worker's request belongs to this page when it says it came from it. Any thread. */
    boolean mine(WebResourceRequest r) {
        Map<String, String> h = r.getRequestHeaders();
        String ref = h == null ? null : WebActivity.header(h, "Referer");
        if (ref == null && h != null) ref = WebActivity.header(h, "Origin");
        return WebActivity.sameSite(ref, siteUrl);
    }
}
