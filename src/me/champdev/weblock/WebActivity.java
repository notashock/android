package me.champdev.weblock;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One streaming site, full screen, with downloads, uploads, permissions, ad and pop-up blocking. */
public class WebActivity extends Activity {
    static final int REQ_FILE = 1, REQ_STORAGE = 5, REQ_PLAY = 6;
    // The chip that takes you back to the native player after Back
    // The Native player button: on the site's own player (the biggest video, else the biggest frame), top left, scrolling with it;
    // a tab on the right edge when there is no player to sit on
    // It carries the app's icon (drawn inline, so a site's image rules can't block it) and the name AnantPlayer.
    static final String ICON_SVG = "<svg width=\"20\" height=\"20\" viewBox=\"0 0 108 108\" style=\"display:block\"><defs>"
        + "<linearGradient id=\"fpbg\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#2E1A44\"/><stop offset=\"1\" stop-color=\"#110D18\"/></linearGradient>"
        + "<linearGradient id=\"fppl\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#FF6A85\"/><stop offset=\"1\" stop-color=\"#FF2E58\"/></linearGradient></defs>"
        + "<rect width=\"108\" height=\"108\" rx=\"26\" fill=\"url(#fpbg)\"/><circle cx=\"54\" cy=\"54\" r=\"30\" fill=\"none\" stroke=\"#FF3B5C\" stroke-opacity=\".4\" stroke-width=\"2.5\"/>"
        + "<path d=\"M46 38V70L72 54Z\" fill=\"url(#fppl)\" stroke=\"#FF3B5C\" stroke-width=\"6\" stroke-linejoin=\"round\"/></svg>";
    static final String CHIP = "(()=>{if(document.getElementById('fp-native'))return;const b=document.createElement('button');b.id='fp-native';b.title='LetsPlayer';"
        + "try{b.innerHTML=" + JSONObject.quote(ICON_SVG) + "+'<span>LetsPlayer</span>'}catch(x){b.textContent='\\u25B6 LetsPlayer'}"
        + "b.style.cssText='z-index:2147483647;display:flex;align-items:center;gap:7px;padding:5px 11px 5px 6px;font:600 13px sans-serif;color:#fff;background:rgba(22,15,32,.92);border:1px solid #ff3b5c;border-radius:9px;box-shadow:0 2px 8px rgba(0,0,0,.45)';"
        + "const big=sel=>{let best=null,area=0;for(const e of document.querySelectorAll(sel)){const r=e.getBoundingClientRect();if(r.width>=160&&r.height>=90&&r.width*r.height>area){area=r.width*r.height;best=r}}return best};"
        + "const place=()=>{const r=big('video')||big('iframe');const s=b.style;"
        + "if(r){s.position='absolute';s.top=(r.top+scrollY+8)+'px';s.left=(r.left+scrollX+8)+'px';s.right='';s.transform='';s.borderRadius='8px'}"
        + "else{s.position='fixed';s.top='50%';s.left='';s.right='0';s.transform='translateY(-50%)';s.borderRadius='10px 0 0 10px'}};"
        + "place();const t=setInterval(()=>{if(!document.contains(b))clearInterval(t);else place()},1000);"
        + "b.onclick=e=>{e.stopPropagation();AnantPlay.openNative()};document.documentElement.appendChild(b)})()";
    // Remember <a download="name"> so blob downloads keep the page's filename
    static final String DL_HOOK = "if(!window.__wl){window.__wl=1;const c=HTMLAnchorElement.prototype.click;"
        + "HTMLAnchorElement.prototype.click=function(){window.__dl=this.download;return c.call(this)};"
        + "addEventListener('click',e=>{const a=e.target.closest&&e.target.closest('a[download]');if(a)window.__dl=a.download},true);"
        // On any click, report the TMDB artwork of what was clicked (its card, or the hero it sits in), because
        // player pages often only carry the site logo
        + "const tm=s=>/image\\.tmdb\\.org|\\/t\\/p\\//.test(s);addEventListener('click',e=>{let src='';"
        + "for(let el=e.target,i=0;el&&el.querySelector&&i<6&&!src;el=el.parentElement,i++){const im=[...el.querySelectorAll('img')].find(m=>tm(m.currentSrc||m.src));"
        + "if(im)src=im.currentSrc||im.src;else{const u=/url\\([\"']?([^\"')]+)/.exec(getComputedStyle(el).backgroundImage);if(u&&tm(u[1]))src=u[1]}}"
        + "if(!src){let best=0;for(const m of document.images){const r=m.getBoundingClientRect(),s2=m.currentSrc||m.src;"
        + "if(tm(s2)&&r.bottom>0&&r.top<innerHeight&&r.width*r.height>best){best=r.width*r.height;src=s2}}}"
        + "if(src)AnantPlay.poster(new URL(src,location.href).href)},true)}";
    // Page title and its poster for Continue watching: a TMDB poster/backdrop (what these sites use) wins,
    // then the biggest picture or CSS background on screen, then og:image
    static final String CAPTURE = "(()=>{const m=n=>(document.querySelector(`meta[property=\"${n}\"],meta[name=\"${n}\"]`)||{}).content||'';"
        + "let img='',best=0;const consider=(s,r)=>{if(!/^https?:/.test(s)||r.width<120||r.height<80)return;"
        + "const a=r.width*r.height*(/image\\.tmdb\\.org|\\/t\\/p\\//.test(s)?20:1);if(a>best){best=a;img=s}};"
        + "for(const i of document.images)consider(i.currentSrc||i.src,i.getBoundingClientRect());"
        + "for(const e of document.querySelectorAll('[style*=background]')){const u=/url\\([\"']?([^\"')]+)/.exec(e.style.backgroundImage||'');if(u)consider(new URL(u[1],location.href).href,e.getBoundingClientRect())}"
        + "const og=m('og:image')||m('twitter:image');if(og&&/tmdb/.test(og)&&!/tmdb/.test(img))img=og;"
        + "return JSON.stringify({title:document.title||m('og:title'),image:img||og})})()";

    // A picture quality ("1080p Full HD", "4K", "Auto"), never an audio language

    WebView web;
    ProgressBar progress;
    TextView status;
    String site, siteUrl;
    boolean adultSite;   // an 18+ site: the floating home button shows, and goes to the 18+ tab
    volatile String lastClicked, lastPoster, pagePoster;
    volatile long lastPosterAt;
    volatile long lastClickedAt;
    ValueCallback<Uri[]> fileCb;
    WebChromeClient.FileChooserParams fileParams;
    View fullscreen;
    WebChromeClient.CustomViewCallback fullscreenCb;
    String spatnav;
    Pointer pointer;
    final Sniffer sniffer = new Sniffer(this::onSeen, this::onStream);
    boolean resumed;
    // The native player lists these (found on the page when a stream starts) and asks us to press one
    static WebActivity active;
    final java.util.Map<String, String[]> servers = new java.util.LinkedHashMap<>(), qualities = new java.util.LinkedHashMap<>(), audios = new java.util.LinkedHashMap<>();
    String audiosAt;   // the page the Sub / Dub list belongs to
    String audioNoop = "";   // the language a press changed nothing for here: the site keeps it from episode to episode, so the next ones skip the press
    String audioTriedAt = "";   // the page address the remembered Sub / Dub pick was last applied on
    String pendingServer;
    int[] pendingEpisode;      // {season, episode} picked in the player's Episodes list, opened when the page is back
    View opening;              // the backdrop (poster, title, what the app is doing now) while it drives the page
    TextView openingText;
    GifView openingGif;        // the cats (Settings, Loading screen), null for the spinner
    boolean pageError;         // the page just loaded was an error page
    boolean okOnScreen;        // an OK press began while the backdrop was up: its release takes the backdrop down
    boolean dismissed;         // you looked at the page (or it gave up, or the player took over): the backdrop stays down until the app starts something new
    Runnable openingGiveUp = () -> { };   // never null: Handler.removeCallbacks(null) would drop every message without a callback
    int[] episodeAfterLoad;    // the episode to press on the page once it has loaded (a site without an episode address)
    boolean playAfterLoad;     // an episode page opened from the app: press its Play once it has loaded
    volatile boolean episodeFound;
    boolean holdForEpisode;    // the page plays its first episode by itself while ours is being picked: don't hand that one over
    Catalog.Title show;        // the series or anime being watched (from the catalog, or found by the player from the page's title)
    volatile boolean scanDone;
    // Title to type into the site's own search box (set when you tap Watch on a movie or episode); cleared once typed
    volatile String pendingQuery;
    volatile String pendingPick;   // searched for this title: press it among the results when they come (cleared once pressed)
    int searchTries;

    static Intent open(Context c, String site, String siteUrl, String url) {
        Intent i = new Intent(c, WebActivity.class).putExtra("site", site).putExtra("siteUrl", siteUrl).putExtra("url", url);
        if (Sites.adultSite(url) || Sites.adultSite(siteUrl)) i.putExtra("adult", true);   // the floating home button's way back to the 18+ tab
        return i;
    }

    /** What every page of a site gets, on screen or not. */
    static void settings(WebView web, boolean adult) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // Dark pages: API 29-32 force dark, 33+ algorithmic darkening (needs the dark AppTheme on the WebView's context, see below)
        if (android.os.Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(true);
        else if (android.os.Build.VERSION.SDK_INT >= 29) s.setForceDark(WebSettings.FORCE_DARK_ON);
        // Look like plain Chrome so sites don't block the embedded browser
        s.setUserAgentString(App.tv && adult ? "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"   // 18+ sites on a TV: their desktop pages
            : s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
    }

    /** assets/frame.js: pauses the page's players and finds its server list, in every frame. */
    static String frameScript(Context c) throws IOException {
        return "window.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(c.getAssets().open("frame.js")) + "\n" + Sites.readAll(c.getAssets().open("language.js"));
    }

    /** A web engine older than 2021 cannot put it into every frame before the page's own scripts: then at least into the page, once it has loaded. */
    static void lateFrameScript(WebView v) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        try { v.evaluateJavascript(frameScript(App.app), null); } catch (IOException ignored) { }
    }

    static String searchScript(Context c, String q, String year, boolean pickOnly) throws IOException {
        java.util.regex.Matcher y = java.util.regex.Pattern.compile("\\d{4}").matcher(String.valueOf(year));
        return Sites.readAll(c.getAssets().open("autosearch.js")) + "(" + JSONObject.quote(q) + "," + JSONObject.quote(y.find() ? y.group() : "") + "," + pickOnly + ")";
    }

    /** The catalog title a site was opened for, or null. */
    static Catalog.Title titleOf(Intent in) {
        String imdb = in.getStringExtra("imdb");
        if (imdb == null || imdb.isEmpty()) return null;
        Catalog.Title t = new Catalog.Title();
        t.id = imdb;
        t.type = in.getBooleanExtra("series", false) ? "series" : "movie";
        t.name = String.valueOf(in.getStringExtra("name"));
        t.tmdb = String.valueOf(in.getStringExtra("tmdb")).replace("null", "");
        t.anime = in.getBooleanExtra("anime", false);
        return t;
    }

    /** The site's own page for an episode, when its address pattern is known; else null. Not on the main thread. */
    static String episodeLink(Catalog.Title t, String siteUrl, int season, int episode, String audio) {
        if (t == null) return null;
        String link = null;
        Map<String, String> v = new HashMap<>();
        v.put("tmdb", t.tmdb);
        v.put("imdb", t.id.startsWith("tt") ? t.id : "");
        v.put("season", String.valueOf(season));
        v.put("episode", String.valueOf(episode));
        v.put("audio", audio);
        if (t.anime && Sites.hasLink(siteUrl, "anime")) {
            if (t.episodes.isEmpty()) Catalog.fill(t);
            v.putAll(Catalog.animeEntry(t, season, episode));   // the anime sites' own episode number replaces the season's
            link = Sites.link(siteUrl, "anime", v);
        }
        return link != null ? link : Sites.link(siteUrl, "episode", v);
    }

    /** What the WebView sent for the stream (Referer, Origin): the CDN trusts the page that embedded the player. */
    static Map<String, String> streamHeaders(Sniffer.Hit h, String ua, String pageUrl) {
        Map<String, String> hd = new HashMap<>();
        hd.put("User-Agent", ua);
        String ref = header(h.headers, "Referer"), origin = header(h.headers, "Origin");
        if (ref == null) ref = pageUrl;
        if (ref != null) hd.put("Referer", ref);
        if (origin == null && ref != null && !originOf(ref).equals(originOf(h.url))) origin = originOf(ref);
        if (origin != null) hd.put("Origin", origin);
        return hd;
    }

    final Runnable capture = () -> web.evaluateJavascript(CAPTURE, json -> {
        try {
            JSONObject o = new JSONObject(new JSONArray("[" + json + "]").getString(0));
            String image = o.optString("image");
            if (!History.isTmdb(image) && lastPoster != null && SystemClock.uptimeMillis() - lastPosterAt < 180000) image = lastPoster;
            // Opened from the catalog: its poster, while the page is that title (some sites have none of their own)
            String name = getIntent().getStringExtra("name"), poster = getIntent().getStringExtra("poster");
            if (!History.isTmdb(image) && name != null && poster != null && poster.startsWith("http")
                && History.same(History.titleOf(o.optString("title"), site)).equals(History.same(name))) image = poster;
            pagePoster = image;   // for Continue watching, which the player fills once it plays (a page alone, or an error page, is not watching)
        } catch (Exception ignored) { }
    });

    final WebChromeClient chrome = new WebChromeClient() {
        @Override public void onProgressChanged(WebView v, int p) {
            progress.setProgress(p);
            progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
        }

        @Override public void onReceivedTitle(WebView v, String title) {
            scheduleCapture();
        }

        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (fileCb != null) fileCb.onReceiveValue(null);
            fileCb = cb;
            fileParams = p;
            openChooser();
            return true;
        }

        // A streaming app has no use for location, camera or microphone: sites asking for them are told no
        @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
            cb.invoke(origin, false, false);
        }

        @Override public void onPermissionRequest(PermissionRequest r) {
            List<String> ok = new ArrayList<>();   // what needs no device permission, such as protected (DRM) video
            for (String res : r.getResources())
                if (!res.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && !res.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) ok.add(res);
            if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
        }

        // JS dialogs: with an application-context WebView the default ones can't show, so draw them here
        @Override public boolean onJsAlert(WebView v, String url, String message, JsResult r) {
            new Popup(WebActivity.this).setMessage(message)
                .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm()).setOnCancelListener(d -> r.cancel()).show();
            return true;
        }

        @Override public boolean onJsConfirm(WebView v, String url, String message, JsResult r) {
            new Popup(WebActivity.this).setMessage(message)
                .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm()).setNegativeButton(android.R.string.cancel, (d, w) -> r.cancel())
                .setOnCancelListener(d -> r.cancel()).show();
            return true;
        }

        @Override public boolean onJsPrompt(WebView v, String url, String message, String def, JsPromptResult r) {
            EditText in = field(WebActivity.this, "", InputType.TYPE_CLASS_TEXT);
            in.setText(def);
            new Popup(WebActivity.this).setMessage(message).setView(box(WebActivity.this, in))
                .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm(in.getText().toString())).setNegativeButton(android.R.string.cancel, (d, w) -> r.cancel())
                .setOnCancelListener(d -> r.cancel()).show();
            return true;
        }

        @Override public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult r) {
            r.confirm();
            return true;
        }

        // Pop-ups (sports sites open their channels this way): the new window's address is caught in a throwaway WebView,
        // then dropped when it looks like an ad (see popupIsAd) and otherwise opened in this view, so Back comes back here
        @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message msg) {
            String link = clickedLink();
            if (gesture && link != null && sameSite(link, v.getUrl())) { openHere(v, link); return false; }
            if (!gesture) { toast(App.t(R.string.web_popup_blocked)); return false; }
            long asked = SystemClock.uptimeMillis();
            WebView probe = new WebView(WebActivity.this);
            boolean[] state = {false, false};   // decided, destroyed
            Runnable dispose = () -> { if (!state[1]) { state[1] = true; probe.destroy(); } };
            probe.setWebViewClient(new WebViewClient() {
                void decide(String url) {
                    if (state[0] || url == null || url.startsWith("about:")) return;   // window.open() then a later address
                    state[0] = true;
                    App.main.post(dispose);
                    // Wait a moment: if the same click also moves this page, the pop-up was the ad
                    App.main.postDelayed(() -> {
                        if (isFinishing()) return;
                        boolean ad = popupIsAd(url, asked, link);
                        android.util.Log.i("web", "pop-up " + (ad ? "dropped " : "opened here ") + url);
                        if (!ad) { openHere(v, url); return; }
                        toast(App.t(R.string.web_popup_blocked));
                        // A pop-under also swallows the tap: open the link that was tapped (unless the page already went somewhere)
                        if (link != null && link.matches("(?i)https?://.+") && mainNavAt <= asked - 800 && !link.equals(v.getUrl())
                            && !(AdBlock.enabled() && AdBlock.blocked(String.valueOf(Uri.parse(link).getHost())))) {
                            android.util.Log.i("web", "tapped link opened instead " + link);
                            openHere(v, link);
                        }
                    }, Math.max(0, 700 - (SystemClock.uptimeMillis() - asked)));
                }

                @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) { decide(r.getUrl().toString()); return true; }

                @Override public void onPageStarted(WebView w, String url, Bitmap f) { decide(url); w.stopLoading(); }
            });
            // A window that never gets a real address (about:blank only) is dropped
            App.main.postDelayed(() -> { if (!state[0]) { state[0] = true; toast(App.t(R.string.web_popup_blocked)); } dispose.run(); }, 4000);
            ((WebView.WebViewTransport) msg.obj).setWebView(probe);
            msg.sendToTarget();
            return true;
        }

        // WebView draws a gray play-icon poster on <video> by default; Chrome shows nothing
        @Override public Bitmap getDefaultVideoPoster() {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        }

        @Override public void onShowCustomView(View v, CustomViewCallback cb) {
            if (fullscreen != null) { cb.onCustomViewHidden(); return; }
            fullscreen = v;
            fullscreenCb = cb;
            v.setBackgroundColor(Color.BLACK);
            decor().addView(v, new FrameLayout.LayoutParams(-1, -1));
            if (pointer != null) pointer.raise();
            decor().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        @Override public void onHideCustomView() {
            if (fullscreen == null) return;
            decor().removeView(fullscreen);
            fullscreen = null;
            decor().setSystemUiVisibility(0);
            fullscreenCb.onCustomViewHidden();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        active = this;
        nativeByDefault();
        watchServiceWorkers();
        site = getIntent().getStringExtra("site");
        siteUrl = getIntent().getStringExtra("siteUrl");
        adultSite = getIntent().getBooleanExtra("adult", false) || Sites.adultSite(siteUrl) || Sites.adultSite(getIntent().getStringExtra("url"));
        pendingQuery = getIntent().getStringExtra("q");
        pendingPick = pendingQuery;
        playAfterLoad = getIntent().getBooleanExtra("play", false);   // the title's own page, opened from the catalog
        show = titleOf(getIntent());
        if (show != null && show.series() && getIntent().getIntExtra("episode", 0) <= 0) playAfterLoad = true;
        startAttempt();

        FrameLayout root = stage = new FrameLayout(this);
        root.setBackgroundColor(Home.BG);
        // Application context on purpose: Android's UiModeManager (which Chromium asks for) keeps whatever context it
        // was created from alive forever, and an activity context would leak the whole screen on every site visit.
        // Dialogs the page triggers are shown by our own client below, on this activity.
        web = new WebView(new android.view.ContextThemeWrapper(getApplicationContext(), R.style.AppTheme));
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(-1, -1);
        // Settings, Address bar: the page's address on top; tap it (or click it with the cursor) to type another one
        if (App.prefs.getBoolean("urlbar", false)) {
            urlBar = new TextView(this);
            urlBar.setSingleLine(true);
            urlBar.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            urlBar.setTextColor(Home.TEXT);
            urlBar.setTextSize(App.tv ? 13 : 12);
            urlBar.setGravity(Gravity.CENTER_VERTICAL);
            int h = Home.dp(this, App.tv ? 30 : 28), pad = Home.dp(this, 10);   // slim: the page keeps the room
            urlBar.setPadding(pad, 0, pad, 0);
            urlBar.setBackgroundColor(Home.CARD);
            urlBar.setOnClickListener(v -> editAddress());
            urlBar.setText(getIntent().getStringExtra("url"));   // until the page reports where it really is
            root.addView(urlBar, new FrameLayout.LayoutParams(-1, h, Gravity.TOP));
            wl.topMargin = h;
        }
        root.addView(web, wl);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(Home.ACCENT));
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, Home.dp(this, 4), Gravity.TOP);
        pl.topMargin = wl.topMargin;   // under the address bar when there is one
        root.addView(progress, pl);
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        // The backdrop while the app drives the page (load, search, episode, play): the page flashing through its screens is not for watching
        LinearLayout wait = new LinearLayout(this);
        wait.setOrientation(LinearLayout.VERTICAL);
        wait.setGravity(Gravity.CENTER);
        wait.setBackgroundColor(film() ? Home.BG : (Home.BG & 0xFFFFFF) | 0xCC000000);   // a film plays in the app's player: its page is not for watching
        wait.setClickable(true);   // the touches don't reach the page meanwhile
        String name = getIntent().getStringExtra("name");
        TextView head = new TextView(this);
        head.setTextColor(Home.TEXT);
        head.setTextSize(App.tv ? 24 : 20);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        head.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), Home.dp(this, 20));
        head.setText(name == null || name.isEmpty() ? String.valueOf(site) : name);
        wait.addView(head);
        View spin = new Home.Spinner(this);   // until the picture of the state is here, or always without the cats
        wait.addView(spin, new LinearLayout.LayoutParams(Home.dp(this, 44), Home.dp(this, 44)));
        if (GifView.on()) {
            openingGif = new GifView(this, spin);
            int box = Home.dp(this, App.tv ? 190 : 140);   // every cat the same square, whatever the picture's shape
            wait.addView(openingGif, new LinearLayout.LayoutParams(box, box));
        }
        openingText = new TextView(this);
        openingText.setTextColor(Home.TEXT);
        openingText.setTextSize(App.tv ? 20 : 17);
        openingText.setGravity(Gravity.CENTER);
        openingText.setPadding(Home.dp(this, 24), Home.dp(this, 16), Home.dp(this, 24), Home.dp(this, 4));
        wait.addView(openingText);
        TextView hint = new TextView(this);
        hint.setTextColor(Home.MUTED);
        hint.setTextSize(App.tv ? 15 : 13);
        hint.setText(App.t(R.string.web_opening_hint));
        hint.setGravity(Gravity.CENTER);
        wait.addView(hint);
        openingHint = hint;
        openingChoices = new LinearLayout(this);
        openingChoices.setGravity(Gravity.CENTER);
        openingChoices.setPadding(0, Home.dp(this, 20), 0, 0);
        openingChoices.addView(choice(R.string.web_try_again, true, this::tryAgain));
        openingChoices.addView(choice(R.string.web_open_site, false, this::showSite));
        openingChoices.setVisibility(View.GONE);
        wait.addView(openingChoices);
        openingSpin = spin;
        wait.setVisibility(View.GONE);
        opening = wait;
        root.addView(wait, new FrameLayout.LayoutParams(-1, -1));
        // Anything the app drives from the start (the title's own page, a search for it, an episode) is behind the backdrop from the first frame
        if (film() || drives() && (playAfterLoad || pendingQuery != null || (show != null && show.series() && getIntent().getIntExtra("episode", 0) > 0)))
            step(App.t(Warp.state == Warp.State.CONNECTING ? R.string.web_connecting_warp : R.string.web_step_loading), null);
        if (!App.tv || App.mac || adultSite) addHomeButton(root);   // top right, where the player has it too; a TV has Menu, Back to home (a PC's mouse needs the button)
        setContentView(root);
        // 90/120 Hz phones would repaint an animated page twice as often for no visible gain: ask for 60 (less heat)
        android.view.WindowManager.LayoutParams wp = getWindow().getAttributes();
        wp.preferredRefreshRate = 60f;
        getWindow().setAttributes(wp);
        if (App.tv && !App.mac) pointer = new Pointer(this, new Pointer.Host() {   // not on a PC: it has its own mouse pointer
            @Override public View target() { return fullscreen != null ? fullscreen : web; }
            @Override public WebView web() { return web; }
            @Override public boolean deliver(KeyEvent e) { return WebActivity.super.dispatchKeyEvent(e); }
            @Override public boolean tapAt(float x, float y) {
                if (urlBar == null || fullscreen != null) return false;
                int[] at = new int[2];
                urlBar.getLocationInWindow(at);
                if (x < at[0] || y < at[1] || x > at[0] + urlBar.getWidth() || y > at[1] + urlBar.getHeight()) return false;
                editAddress();
                return true;
            }
        });
        if (pointer != null && pointer.on && !App.prefs.getBoolean("pointerHint", false)) {
            App.prefs.edit().putBoolean("pointerHint", true).apply();
            Toast.makeText(this, App.t(R.string.web_cursor_hint), Toast.LENGTH_LONG).show();
        } else if (pointer != null && !pointer.on && !App.prefs.getBoolean("focusHint", false)) {
            App.prefs.edit().putBoolean("focusHint", true).apply();
            Toast.makeText(this, App.t(R.string.web_focus_hint), Toast.LENGTH_LONG).show();
        }

        settings(web, adultSite);
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);   // under the player its page is the first thing to go when memory is short (onRenderProcessGone)
        // Only in the emulator test build (it is marked debuggable): lets Chrome DevTools attach to the page
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);

        web.setWebViewClient(new WebViewClient() {
            // Redirect ads: leaving the site needs a real click on a link to it; script jumps are blocked
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString(), link = clickedLink();
                String scheme = String.valueOf(r.getUrl().getScheme()).toLowerCase();
                if (scheme.matches("about|data|blob|javascript")) return false;
                if (scheme.matches("https?")) {
                    if (!r.isForMainFrame() || r.isRedirect() || sameSite(url, v.getUrl()) || sameSite(url, link)) return false;
                    toast(App.t(R.string.web_blocked, r.getUrl().getHost()));
                } else if (url.equals(link)) {
                    openExternal(url);
                } else {
                    toast(App.t(R.string.web_blocked_link, scheme));
                }
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                sniffer.request(r.getUrl().toString(), r.getRequestHeaders());
                String host = r.getUrl().getHost();
                if (host == null || r.isForMainFrame()) return null;
                if (AdBlock.enabled() && AdBlock.blocked(host) && !sameSite("https://" + host, siteUrl))
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                // the desktop runtimes cannot put an answer in place of the real one (an empty one only blocks the host)
                return light() && !App.mac ? lighter(r.getUrl(), r.getRequestHeaders()) : null;
            }

            @Override public void onPageStarted(WebView v, String url, Bitmap f) { mainNavAt = SystemClock.uptimeMillis(); pageError = false; }

            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                mainNavAt = SystemClock.uptimeMillis();
                if (!Sniffer.path(url).equals(Sniffer.path(String.valueOf(audiosAt)))) { audios.clear(); servers.clear(); qualities.clear(); }   // another episode or title
                audiosAt = url;
                if (urlBar != null) urlBar.setText(url);
                sniffer.page(url);
                scheduleCapture();
            }

            @Override public void onPageFinished(WebView v, String url) {
                if (pageError) return;
                cloudflareCheck(v);
                v.evaluateJavascript(DL_HOOK, null);
                lateFrameScript(v);
                loadedAt = SystemClock.uptimeMillis();
                if (spatnav != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) v.evaluateJavascript(spatnav, null);
                if (pointer != null && pointer.on) v.evaluateJavascript("window.__fpClear&&__fpClear()", null);
                String q = drives() ? pendingQuery : null;
                if (q != null && searchTries++ < 4) { step(App.t(R.string.web_step_search), null); autosearch(v, q, false); }
                else if (drives() && pendingPick != null && searchTries++ < 8) { step(App.t(R.string.web_step_search), null); autosearch(v, pendingPick, true); }   // a results page that loaded anew
                if (playAfterLoad && drives() && !String.valueOf(v.getTitle()).startsWith("Just a moment")) {
                    playAfterLoad = false;
                    step(App.t(R.string.web_step_play), sorry());
                    // twice: single-page players set themselves up a few seconds after the load; never once a stream is found
                    for (long at : new long[]{2500, 6000}) App.main.postDelayed(() -> { if (!sniffer.has() && !isFinishing()) v.evaluateJavascript("postMessage({fp:'play'},'*')", null); }, at);
                }
                if (episodeAfterLoad != null && pendingPick == null && drives()) {   // on the show's page, not the search
                    int[] ep = episodeAfterLoad;
                    episodeAfterLoad = null;
                    App.main.postDelayed(() -> pressEpisode(ep[0], ep[1]), 2500);   // single-page sites draw their episode list after the load
                }
                scheduleCapture();
            }

            // The page the app is driving did not load (no network, timed out, no route): say so now, not after 40 seconds. An abort is not an error (a redirect).
            @Override public void onReceivedError(WebView v, WebResourceRequest r, android.webkit.WebResourceError e) {
                if (String.valueOf(e.getDescription()).contains("ERR_ABORTED")) return;
                if (frame(r)) pageTrouble(r.getUrl().getHost() + " " + e.getDescription(), false);
                if (!r.isForMainFrame()) return;
                pageError = true;   // the error page that follows is "finished" too: it is not the page to press play on
                App.checkConnection();   // the internet itself may be out: then a toast says so
                if (!film() && opening != null && opening.getVisibility() == View.VISIBLE) fail(sorry());
                if (film() && !online()) nothingWorked(null);
                siteDown();
            }

            // The page's process died (memory, a crash): without this the whole app goes with it
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                android.util.Log.w("web", "the page's process is gone");
                if (isFinishing()) return true;
                pageGone = true;
                if (PlayerActivity.current != null) return true;   // the film goes on; the page is loaded anew should it be needed (onActivityResult)
                toast(App.t(R.string.web_site_no_video, site));
                if (hasNextSite() && triedSites < MAX_SITES && resumed) nextSite(true); else finish();
                return true;
            }

            // The site answered with an error page (502, 503, 521 from Cloudflare, 404 for a removed title): no use waiting 30 s for it
            @Override public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
                int code = e.getStatusCode();
                if (frame(r) && code >= 400) pageTrouble(r.getUrl().getHost() + " HTTP " + code, false);
                if (!r.isForMainFrame()) return;
                if (code == 404 || code == 410 || code >= 500) siteDown();
            }

            @Override public void onReceivedHttpAuthRequest(WebView v, HttpAuthHandler h, String host, String realm) {
                httpAuth(h, host, realm);
            }
        });
        web.setWebChromeClient(chrome);
        web.setDownloadListener(this::download);
        web.addJavascriptInterface(new Bridge(), "AnantPlay");

        // assets/frame.js: pauses the page's players and finds its server list, in every frame
        try {
            String frameHook = frameScript(this);
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, frameHook, Collections.singleton("*"));
        } catch (IOException ignored) { }
        if (App.tv) {
            try {
                // roles.js (what things are) goes first; spatnav.js (what to do about them) uses it
                spatnav = Sites.readAll(getAssets().open("roles.js")) + "\n" + Sites.readAll(getAssets().open("spatnav.js"));
            } catch (IOException ignored) { }
            if (spatnav != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, spatnav, Collections.singleton("*"));
        }

        // Don't let the first request leak out before the WARP tunnel is in place
        String url = getIntent().getStringExtra("url");
        if (Warp.state == Warp.State.CONNECTING) status.setText(App.t(R.string.web_connecting_warp));
        Warp.whenSettled(() -> {
            status.setVisibility(View.GONE);
            if (opening.getVisibility() == View.VISIBLE) step(App.t(R.string.web_step_loading), null);
            if (Warp.state == Warp.State.FAILED) toast(App.t(R.string.web_warp_failed));
            // The page loads once the route is really set (it is set here, not at app start)
            Warp.route(!Warp.bypassed(siteOf(String.valueOf(Uri.parse(siteUrl).getHost()))), () -> {
                if (isFinishing() || isDestroyed()) return;
                int sn = getIntent().getIntExtra("season", 0), en = getIntent().getIntExtra("episode", 0);
                if (show != null && show.series() && en > 0) openEpisode(Math.max(1, sn), en, url);
                else web.loadUrl(url);
                web.requestFocus();
            });
        });
    }

    /**
     * AnantPlayer on (Settings): the app drives the page (types the title in its search, presses Play and episodes, reads its servers)
     * and moves its video over, with the AnantPlayer button. Off: the page is the site's alone, as in a browser: none of that.
     */
    boolean drives() {
        return App.prefs.getBoolean("native", true) && !sitePlayerOnly(siteKey());
    }

    /** "Use the site's player" from the player: for that site only, so one site that needs its own player does not turn AnantPlayer off everywhere. */
    static boolean sitePlayerOnly(String key) {
        return App.prefs.getStringSet("sitePlayer", Collections.<String>emptySet()).contains(key);
    }

    static void sitePlayerOnly(String key, boolean on) {
        java.util.Set<String> keys = new java.util.HashSet<>(App.prefs.getStringSet("sitePlayer", Collections.<String>emptySet()));
        if (on ? keys.add(key) : keys.remove(key)) App.prefs.edit().putStringSet("sitePlayer", keys).apply();
    }

    /**
     * AnantPlayer is the default player. Once, after this update: turn it back on if a single tap on "Use the site's player" had turned
     * it off for every site, and forget which stream servers were left to their page (they get another try in this version).
     * Settings can still turn it off afterwards.
     */
    static void nativeByDefault() {
        if (App.prefs.getBoolean("nativeDefault1", false)) return;
        App.prefs.edit().putBoolean("nativeDefault1", true).putBoolean("native", true).remove("pageOnly").remove("pageOnlyAt").apply();
    }

    /**
     * A site that fetches its stream from a service worker: those requests never reach shouldInterceptRequest, so the player never
     * heard of the stream and the site's own player kept it. The worker's requests are looked at too (the page in front gets them).
     */
    static boolean workersWatched;

    static void watchServiceWorkers() {
        if (workersWatched) return;
        workersWatched = true;
        try {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(new android.webkit.ServiceWorkerClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest r) {
                    WebActivity a = active;
                    Resolver spare = Resolver.of(r);
                    if (spare != null) { spare.sniffer.request(r.getUrl().toString(), r.getRequestHeaders()); return null; }
                    if (a != null) a.sniffer.request(r.getUrl().toString(), r.getRequestHeaders());
                    String host = r.getUrl().getHost();
                    if (a != null && host != null && AdBlock.enabled() && AdBlock.blocked(host) && !a.sameSite("https://" + host, a.siteUrl))
                        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    return null;
                }
            });
        } catch (RuntimeException ignored) { }   // a WebView without service workers
    }

    // Sites fill in the poster (og:image) a few seconds after the title, so look twice
    void scheduleCapture() {
        App.main.removeCallbacks(capture);
        App.main.postDelayed(capture, 2500);
        App.main.postDelayed(capture, 9000);
    }

    // A stream started on the page: hand it to the native player unless the user turned that off
    // A stream just appeared: look for the page's server list now, while the page is still awake
    void onSeen() {
        if (!drives()) attemptWorked();
        if (!resumed || isFinishing() || !drives()) return;
        // the lists are not emptied here: a site that starts two streams (Bingr) emptied them after the first scan answered, and the
        // second answer came after the player had paused the page. The first answer to this scan replaces them instead (Bridge.servers)
        scanDone = false;
        scanGen++;
        web.evaluateJavascript(CHIP, null);   // a stream is here: the button stays until the player takes it, or for you to press
        web.evaluateJavascript("postMessage({fp:'servers',gen:" + scanGen + "},'*')", null);
    }

    // Hand the stream over, but let the server scan finish first (it needs the page awake; the player pauses it), at most 3 s (a Servers menu takes a second to open)
    void onStream() {
        if (!resumed || isFinishing()) return;
        Sniffer.Hit hit = sniffer.best();
        if (!drives()) { hideOpening(); return; }   // the site's own player keeps it, and no AnantPlayer button
        // its server is known to refuse AnantPlayer: another site may not, so the race goes on, and this page's own player is what is left after it
        if (hit != null && pageOnly(hit.url) && !raceOver && racing() && Resolver.roomForTwo() && (runner != null || spare != null || hasRunner(show.id))) {
            App.main.removeCallbacks(joinRace);
            joinRace();
            return;
        }
        if (hit != null && pageOnly(hit.url) && film()) { stuck(null); return; }   // not by itself: the last screen offers the site
        if (hit != null && pageOnly(hit.url) || String.valueOf(web.getUrl()).equals(backAt)) { attemptWorked(); hideOpening(); web.evaluateJavascript(CHIP, null); return; }
        if (holdForEpisode) return;   // picking the episode on the page: its stream comes next
        if (test(hit)) return;
        step("done", App.t(R.string.web_step_done), sorry());   // the stream is found: the player is next
        if (scanDone) playNative(); else { handoffWaiting = true; App.main.postDelayed(waitedHandoff, 3000); }
    }

    // (not Handler.hasCallbacks: it needs Android 10 and the app runs on 8 and 9)
    volatile boolean handoffWaiting;
    String backAt;   // the page whose own player was asked for: a stream it starts after that waits for the AnantPlayer button
    int scanGen, listsGen;   // the newest scan asked for, and the scan the Servers / Quality lists come from
    final Runnable waitedHandoff = () -> { handoffWaiting = false; if (resumed && !isFinishing() && !holdForEpisode && sniffer.best() != null && !test(sniffer.best())) playNative(); };

    // ---- Light pages (Settings, Sites): the heavy things a site loads that nobody watches ----

    static boolean light() {
        return App.prefs.getBoolean("lightPages", true);
    }

    static final byte[] BLANK_GIF = Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT);

    /**
     * Any WebView thread. GIFs become one clear pixel (the page keeps its layout, no broken picture), and a film picture asked for at
     * its full size from the movie database's image server (several MB each, a page shows dozens) comes 1280 wide. Null = as asked.
     * The rest of the engine is in frame.js: motion that ends at once, and background videos that never download.
     */
    static WebResourceResponse lighter(Uri u, Map<String, String> headers) {
        String path = String.valueOf(u.getPath()).toLowerCase(java.util.Locale.ROOT);
        // only a GIF the page shows as a picture (an <img> asks with "Accept: image/..."): stream servers name video pieces
        // .gif or .png too, and a player's script asks for those with "Accept: */*". The video itself is never touched here
        String accept = null;
        if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) if ("accept".equalsIgnoreCase(h.getKey())) accept = h.getValue();
        if (path.endsWith(".gif")) return accept != null && accept.startsWith("image/") ? new WebResourceResponse("image/gif", null, new ByteArrayInputStream(BLANK_GIF)) : null;
        if (!"image.tmdb.org".equals(u.getHost()) || !path.startsWith("/t/p/original/")) return null;
        try {
            java.net.HttpURLConnection c = Warp.connect(u.toString().replace("/t/p/original/", "/t/p/w1280/"), Warp.proxyFor(u.getHost()), 8000, 15000);
            if (c.getResponseCode() != 200) { c.disconnect(); return null; }
            String mime = c.getContentType() == null ? "image/jpeg" : c.getContentType().replaceAll(";.*", "").trim();
            return new WebResourceResponse(mime, null, 200, "OK",
                Collections.singletonMap("Access-Control-Allow-Origin", "*"), c.getInputStream());
        } catch (Exception e) {
            return null;   // the full size, then
        }
    }

    /**
     * Stream hosts that let only their own page play (a server that answers a browser and refuses any other player, or video packed
     * in a way this version cannot read): never handed over by itself. Kept per app version: the next one may have learned to play it.
     */
    static boolean pageOnly(String url) {
        String key = pageKey(url);
        if (!App.prefs.getStringSet("pageOnly", java.util.Collections.<String>emptySet()).contains(key)) return false;
        // not for good: a server that refused once (a busy night, a short block) gets AnantPlayer again after a day
        long at = pageOnlyAt().optLong(key, 0);
        return System.currentTimeMillis() - at < PAGE_ONLY_MS;
    }

    static final long PAGE_ONLY_MS = 24 * 3600 * 1000L;

    static org.json.JSONObject pageOnlyAt() {
        try { return new org.json.JSONObject(App.prefs.getString("pageOnlyAt", "{}")); } catch (org.json.JSONException e) { return new org.json.JSONObject(); }
    }

    /** By registrable domain, not host: these CDNs rotate hostnames per video (phncdn, xvideos-cdn numbered hosts), so a per-host memory never matches the next video. */
    static String pageKey(String url) {
        return domainOf(url) + "@" + Update.installed();
    }

    static String domainOf(String url) {
        String host = String.valueOf(Uri.parse(url).getHost());
        String[] parts = host.split("\\.");
        return parts.length >= 2 ? parts[parts.length - 2] + "." + parts[parts.length - 1] : host;
    }

    final java.util.Map<String, Integer> failCounts = new java.util.HashMap<>();   // expired signed streams per domain this visit: two in a row leave that domain to its page player

    /** Remember (or forget, once it played in the app's player) that a stream's host is for its own page only. */
    static void pageOnly(String url, boolean on) {
        java.util.Set<String> hosts = new java.util.HashSet<>(App.prefs.getStringSet("pageOnly", java.util.Collections.<String>emptySet()));
        hosts.removeIf(h -> !h.endsWith("@" + Update.installed()));   // what an older version could not play
        org.json.JSONObject at = pageOnlyAt();
        if (on) { hosts.add(pageKey(url)); try { at.put(pageKey(url), System.currentTimeMillis()); } catch (org.json.JSONException ignored) { } }
        else { hosts.remove(pageKey(url)); at.remove(pageKey(url)); }
        App.prefs.edit().putStringSet("pageOnly", hosts).putString("pageOnlyAt", at.toString()).apply();
    }

    void playNative() {
        Sniffer.Hit h = sniffer.lastSeen();   // also the stream held back by a switch that did not happen
        if (h == null) { toast(App.t(R.string.web_no_video)); return; }
        sniffer.handedOff(h);
        if (fullscreen != null) chrome.onHideCustomView();
        Map<String, String> hd = streamHeaders(h, web.getSettings().getUserAgentString(), web.getUrl());
        long took = attemptFound();
        hush();
        Intent in = getIntent();
        startActivityForResult(PlayerActivity.open(this, h.url, h.dash, hd, sniffer.subtitles(), String.valueOf(web.getTitle())).putExtra("subLabels", new org.json.JSONObject(sniffer.subLabels).toString())
            .putExtra("pageTitle", String.valueOf(web.getTitle())).putExtra("pageUrl", String.valueOf(web.getUrl())).putExtra("site", site).putExtra("adult", adultSite)
            .putExtra("siteUrl", siteUrl).putExtra("image", pagePoster == null || pagePoster.isEmpty() ? lastPoster : pagePoster).putExtra("live", in.getBooleanExtra("live", false))
            .putExtra("imdb", in.getStringExtra("imdb")).putExtra("series", in.getBooleanExtra("series", false))
            .putExtra("tmdb", in.getStringExtra("tmdb")).putExtra("anime", in.getBooleanExtra("anime", false)).putExtra("fromStart", in.getBooleanExtra("fromStart", false))
            .putExtra("season", in.getIntExtra("season", 0)).putExtra("episode", in.getIntExtra("episode", 0)).putExtra("progressive", h.progressive)
            .putStringArrayListExtra("audio", new ArrayList<>(h.audio))
            .putExtra("rankKey", show == null ? null : rankKey()).putExtra("foundMs", took), REQ_PLAY);
        in.removeExtra("fromStart");   // Restart was for the first play: a server or quality switch carries on from where it is
    }

    /** Keep the page's own player quiet underneath ours. */
    void hush() {
        web.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(m=>m.pause());var c=document.getElementById('fp-native');c&&c.remove()", null);
    }

    /** The Sub / Dub (or language) picked in the player's Servers list is remembered per site and used on the next pages. */
    void rememberAudio(String label) {
        audioNoop = "";
        App.prefs.edit().putString("siteAudio:" + siteKey(), label).apply();
    }

    /**
     * A site that offers Sub and Dub (a language to pick before the server) starts in its own default: if you picked another one
     * before, press it now, before the stream goes to the player. If the stream does not change in a few seconds, put it back.
     */
    boolean tryPreferredAudio() {
        boolean anime = show != null && show.anime;
        String picked = App.prefs.getString("siteAudio:" + siteKey(), ""), url = String.valueOf(web.getUrl()), set = PlayerActivity.setLanguage();
        // the audio language you set (Settings, or the player) comes before what was picked on this site some day; for anime the site's
        // own Sub / Dub pick does. Left on automatic, the device's language, where nothing was picked here
        if (!set.isEmpty() && !(anime && !picked.isEmpty()) || picked.isEmpty()) for (String[] v : audios.values()) if (PlayerActivity.preferredLanguage(v[0], anime)) { picked = v[0]; break; }
        // no language list, but servers that say which language they have ("Hindi", "Server 2 (Tamil)")
        java.util.Map<String, String[]> list = audios;
        if (!set.isEmpty() && !anime) {
            boolean listed = false;
            for (String[] v : audios.values()) listed |= Lang.names(v[0], set, false);
            String server = null;
            if (!listed) for (String[] v : servers.values()) if (Lang.names(v[0], set, false) && (server == null || !v[1].isEmpty())) server = v[0];
            if (server != null) { picked = server; list = servers; }
        }
        final String want = picked;
        if (want.isEmpty() || list.size() < 2 || url.equals(audioTriedAt) || want.equals(audioNoop) || PlayerActivity.current != null) return false;
        audioTriedAt = url;
        String wantKey = null, nowKey = null;
        for (Map.Entry<String, String[]> e : list.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(want)) wantKey = e.getKey();
            if (!e.getValue()[1].isEmpty()) nowKey = e.getKey();
        }
        if (wantKey == null || wantKey.equals(nowKey)) return false;
        App.main.removeCallbacks(waitedHandoff);
        handoffWaiting = false;
        sniffer.switching();
        web.evaluateJavascript(clickJs(wantKey), null);
        final String back = nowKey;
        App.main.postDelayed(() -> {
            if (!resumed || isFinishing() || sniffer.has()) return;
            // no new stream: it was playing already (a site whose buttons don't say which is on), the episode has no such
            // audio, or the press missed. Go back when we know where back is, and hand over what plays
            if (back != null) web.evaluateJavascript(clickJs(back), null);
            else audioNoop = want;
            sniffer.unswitch();
        }, 3500);   // a real switch brings its stream in about a second; a press that changes nothing (the page was in that language already) is not worth more waiting
        return true;
    }

    /**
     * One episode: the site's own page for it when its address pattern is known (deeplinks "episode", or "anime" with Sub / Dub),
     * else the page it is on (or `fallback`) and the episode pressed in its list. The stream that starts goes to the player as usual.
     */
    void openEpisode(int season, int episode, String fallback) {
        getIntent().putExtra("season", season).putExtra("episode", episode);
        if (fallback == null && show != null) {   // picked in the player: a race of its own (the first episode's began with the screen)
            if (show.id.equals(chainFor)) restartLine();
            startAttempt();
        }
        dismissed = false;   // a new episode: the backdrop again
        step(App.t(R.string.web_opening_episode, season, episode), App.t(R.string.web_pick_episode, season, episode));
        Catalog.Title t = show;
        String here = web.getUrl(), hereTitle = String.valueOf(web.getTitle());   // read here: the lookup below runs off the main thread
        String audio = subOrDub(siteKey());
        App.io.execute(() -> {
            String link = episodeLink(t, siteUrl, season, episode, audio);
            // No address from the catalog (a resumed title, or one it does not know as anime): the page's own address with the episode swapped
            if (link == null) link = History.episodeUrl(here, History.episodeNumber(here, hereTitle), episode);
            String go = link;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                sniffer.switching();
                if (go != null) {
                    pendingQuery = pendingPick = null;   // the episode's own page: no search for the name on it
                    playAfterLoad = true;
                    web.loadUrl(go);
                }
                else if (fallback != null) { holdForEpisode = true; episodeAfterLoad = new int[]{season, episode}; web.loadUrl(fallback); }
                else { holdForEpisode = true; pressEpisode(season, episode); }
            });
        });
    }

    /** Press the episode in the page's own list (assets/frame.js); say so when no frame found it. */
    void pressEpisode(int season, int episode) {
        if (isFinishing() || !drives()) return;
        episodeFound = false;
        web.evaluateJavascript("postMessage({fp:'episode',s:" + season + ",e:" + episode + "},'*')", null);
        App.main.postDelayed(() -> {
            if (episodeFound || isFinishing()) return;
            fail(App.t(R.string.web_pick_episode, season, episode));
            if (film()) return;   // what plays there is another episode
            holdForEpisode = false;
            if (sniffer.has()) onStream();   // hand over what plays now
        }, 30000);   // a player that first looks for a source (P-Stream) shows its Episodes button late
    }

    /** Press a listed choice on the page; its name and kind go along, so frame.js can find it again if the page was redrawn. */
    String clickJs(String key) {
        String[] v = audios.containsKey(key) ? audios.get(key) : servers.containsKey(key) ? servers.get(key) : qualities.get(key);
        String kind = audios.containsKey(key) ? "a" : qualities.containsKey(key) ? "q" : "s";
        return "postMessage({fp:'click',k:" + JSONObject.quote(key) + ",kind:'" + kind + "',label:" + JSONObject.quote(v == null ? "" : v[0]) + "},'*')";
    }

    /** From the native player's Servers list: leave the player, press that button on the page, and go native again when its stream starts. */
    void switchServer(String key) {
        pendingServer = key;
    }

    static String header(Map<String, String> m, String name) {
        for (Map.Entry<String, String> e : m.entrySet()) if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) return e.getValue();
        return null;
    }

    static String originOf(String url) {
        Uri u = Uri.parse(url);
        return u.getScheme() + "://" + u.getAuthority();
    }

    long mainNavAt;   // when this view last started or changed page
    String lastOpened;
    long lastOpenedAt;

    /** Loads a pop-up's address or a tapped link here, once (the link's own new window may ask for it too). */
    void openHere(WebView v, String url) {
        if (url.equals(lastOpened) && SystemClock.uptimeMillis() - lastOpenedAt < 3000) return;
        lastOpened = url;
        lastOpenedAt = SystemClock.uptimeMillis();
        v.loadUrl(url);
    }

    /**
     * A pop-up is an ad when it is not a web page, goes somewhere other than the link that was tapped (pop-under scripts open
     * their ad on any tap), its host is on the ad blocklist, or this page moved on after the same tap.
     */
    boolean popupIsAd(String url, long asked, String link) {
        Uri u = Uri.parse(url);
        if (!String.valueOf(u.getScheme()).matches("https?") || u.getHost() == null) return true;
        if (link != null && !sameSite(url, link)) return true;
        if (mainNavAt > asked - 800) return true;
        return AdBlock.enabled() && AdBlock.blocked(u.getHost());
    }

    String clickedLink() {
        if (lastClicked != null && SystemClock.uptimeMillis() - lastClickedAt < 3000) return lastClicked;
        WebView.HitTestResult h = web.getHitTestResult();
        return h.getType() == WebView.HitTestResult.SRC_ANCHOR_TYPE ? h.getExtra() : null;
    }

    // ponytail: "site" = last two host labels, so example.co.uk counts every *.co.uk as one site
    static boolean sameSite(String a, String b) {
        if (a == null || b == null) return false;
        String ha = Uri.parse(a).getHost(), hb = Uri.parse(b).getHost();
        return ha != null && hb != null && siteOf(ha).equals(siteOf(hb));
    }

    static String siteOf(String host) {
        if (host.matches("[\\d.:\\[\\]]+")) return host;
        String[] p = host.split("\\.");
        return p.length < 2 ? host : p[p.length - 2] + "." + p[p.length - 1];
    }

    // tel:, mailto:, intent://, market:// etc. go to the matching app, like Chrome does
    void openExternal(String url) {
        Intent i;
        try { i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME); } catch (Exception e) { return; }
        i.addCategory(Intent.CATEGORY_BROWSABLE);
        i.setComponent(null);
        i.setSelector(null);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            String fallback = i.getStringExtra("browser_fallback_url");
            if (fallback != null && fallback.matches("(?i)https?://.*")) web.loadUrl(fallback);
            else toast(App.t(R.string.web_no_app, url));
        }
    }

    void httpAuth(HttpAuthHandler h, String host, String realm) {
        WebViewDatabase db = WebViewDatabase.getInstance(this);
        String[] saved = db.getHttpAuthUsernamePassword(host, realm);
        if (saved != null && h.useHttpAuthUsernamePassword()) { h.proceed(saved[0], saved[1]); return; }
        EditText user = field(this, App.t(R.string.web_username), InputType.TYPE_CLASS_TEXT);
        EditText pass = field(this, App.t(R.string.web_password), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new Popup(this).setTitle(App.t(R.string.web_sign_in_to, host)).setView(box(this, user, pass))
            .setPositiveButton(App.t(R.string.web_sign_in), (d, w) -> {
                String u = user.getText().toString(), p = pass.getText().toString();
                db.setHttpAuthUsernamePassword(host, realm, u, p);
                h.proceed(u, p);
            })
            .setNegativeButton(android.R.string.cancel, (d, w) -> h.cancel())
            .setOnCancelListener(d -> h.cancel())
            .show();
    }

    void download(String url, String ua, String disposition, String mime, long length) {
        if (Build.VERSION.SDK_INT < 29 && !granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            toast(App.t(R.string.web_allow_storage));
            return;
        }
        String name = URLUtil.guessFileName(url, disposition, mime);
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // DownloadManager can't fetch these; read them in the page and hand bytes to Bridge.save
            web.evaluateJavascript("fetch(" + JSONObject.quote(url) + ").then(r=>r.blob()).then(b=>{const f=new FileReader();"
                + "f.onload=()=>{AnantPlay.save(f.result,window.__dl||" + JSONObject.quote(name) + ");window.__dl=''};f.readAsDataURL(b)})", null);
            return;
        }
        try {
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                .setMimeType(mime)
                .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
                .addRequestHeader("User-Agent", ua)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast(App.t(R.string.web_downloading, name));
        } catch (Exception e) {
            toast(App.t(R.string.web_download_failed, e.getMessage()));
        }
    }

    /** Types the title into the site's search box (assets/autosearch.js); the page calls AnantPlay.searched() once it has. */
    void autosearch(WebView v, String q, boolean pickOnly) {
        try {
            v.evaluateJavascript(searchScript(this, q, getIntent().getStringExtra("year"), pickOnly), null);
        } catch (IOException ignored) { }
    }

    public class Bridge {
        // A frame found server buttons: keep them for the native player's Servers list
        @JavascriptInterface public void servers(String json, int gen) {
            try {
                JSONArray a = new JSONArray(json);
                App.main.post(() -> {
                    try {
                        if (gen < listsGen) return;   // an answer to an older scan
                        if (gen > listsGen) { servers.clear(); qualities.clear(); listsGen = gen; }   // the first answer to a newer one starts the lists afresh
                        for (int i = 0; i < a.length(); i++) if ("a".equals(a.getJSONObject(i).optString("kind"))) { audios.clear(); break; }   // a fresh Sub / Dub list
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String kind = o.optString("kind");
                            if ("a".equals(kind) && !SubFetch.audioLabel(o.getString("label"))) continue;   // a server, button or quality read as a language
                            ("q".equals(kind) ? qualities : "a".equals(kind) ? audios : servers).put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                        }
                    } catch (Exception ignored) { }
                });
            } catch (Exception ignored) { }
        }

        // A frame's player has a subtitle file it has not downloaded (a <track>, its settings): offered like one it did (issue #37)
        @JavascriptInterface public void subtitle(String url, String label, String page) {
            if (url.matches("(?i)https?://.+")) sniffer.subtitle(url, label);
        }

        // A frame saw a playlist go by (found by its content): treat it like a .m3u8 / .mpd request
        @JavascriptInterface public void stream(String url, boolean dash, String referer, String origin) {
            Map<String, String> h = new HashMap<>();
            if (!referer.isEmpty()) h.put("Referer", referer);
            if (!origin.isEmpty()) h.put("Origin", origin);
            sniffer.manifest(url, dash, h);
        }

        // A frame's <video> plays a plain film file (no playlist): hand that address over like a playlist
        @JavascriptInterface public void file(String url, String referer, String origin) {
            Map<String, String> h = new HashMap<>();
            if (!referer.isEmpty()) h.put("Referer", referer);
            if (!origin.isEmpty()) h.put("Origin", origin);
            sniffer.progressive(url, h);
        }

        // The page's own frame has finished looking for servers
        @JavascriptInterface public void episodeFound() {
            episodeFound = true;
            runOnUiThread(() -> {
                step(App.t(R.string.web_step_play), sorry());
                if (!holdForEpisode) return;
                holdForEpisode = false;
                sniffer.switching();   // the first episode's stream is not the one: wait for the picked one's
            });
        }

        @JavascriptInterface public void scanDone() {
            App.main.postDelayed(() -> {
                scanDone = true;
                if (tryPreferredAudio()) return;   // the page restarts in your language: the hand-off follows with that stream
                if (handoffWaiting) { App.main.removeCallbacks(waitedHandoff); waitedHandoff.run(); }
            }, 250);
        }

        /** frame.js: the page's player shows an error, or the page says it has not got this video. */
        @JavascriptInterface public void trouble(String what) {
            App.main.post(() -> pageTrouble(what, true));
        }

        @JavascriptInterface public void openNative() {
            runOnUiThread(WebActivity.this::playNative);
        }

        @JavascriptInterface public void searched() {
            pendingQuery = null;
        }

        // The title was pressed among the results: its page is next (a single-page site shows it without a new load)
        @JavascriptInterface public void picked() {
            pendingPick = null;
            runOnUiThread(() -> {
                int[] ep = episodeAfterLoad;
                if (ep == null && film()) {
                    step(App.t(R.string.web_step_play), sorry());
                    App.main.postDelayed(() -> { if (!sniffer.has() && !isFinishing()) web.evaluateJavascript("postMessage({fp:'play'},'*')", null); }, 4000);
                    return;
                }
                if (ep == null) { hideOpening(); return; }   // the title's page: the rest is yours
                episodeAfterLoad = null;
                step(App.t(R.string.web_opening_episode, ep[0], ep[1]), App.t(R.string.web_pick_episode, ep[0], ep[1]));
                App.main.postDelayed(() -> pressEpisode(ep[0], ep[1]), 4000);
            });
        }

        // ponytail: whole file goes through a base64 string, very large blobs (100MB+) may OOM
        @JavascriptInterface public void save(String dataUrl, String name) {
            String safe = new File(name).getName();
            try {
                String mime = dataUrl.substring(5, dataUrl.indexOf(';'));
                byte[] bytes = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT);
                try (OutputStream out = openDownload(safe, mime.isEmpty() ? "application/octet-stream" : mime)) {
                    out.write(bytes);
                }
                runOnUiThread(() -> toast(App.t(R.string.web_saved, safe)));
            } catch (Exception e) {
                runOnUiThread(() -> toast(App.t(R.string.web_download_failed, e.getMessage())));
            }
        }

        @JavascriptInterface public void poster(String src) {
            lastPoster = src;
            lastPosterAt = SystemClock.uptimeMillis();
        }

        // Clean video mode: hide page layers over a playing video (a big stutter fix for 4K on weak TV chips)
        /** Called every second while a big video plays on the page (any frame). */
        @JavascriptInterface public void videoPlaying() {
            Pointer.videoAt = SystemClock.uptimeMillis();
        }

        /** An 18+ site: frame.js confirms its age gate, skips its ads and starts its video (on no other site). */
        @JavascriptInterface public boolean adultSite() {
            return adultSite;
        }

        @JavascriptInterface public boolean lightPages() {
            return light();
        }

        @JavascriptInterface public boolean cleanVideo() {
            return App.prefs.getBoolean("cleanvideo", true);
        }

        // Pointer mode: the page's remote-control highlight stays off
        @JavascriptInterface public boolean pointer() {
            return pointer != null && pointer.on;
        }

        // Remote-control clicks aren't touches, so the page tells us which link was clicked
        @JavascriptInterface public void clicked(String href) {
            lastClicked = href;
            lastClickedAt = SystemClock.uptimeMillis();
        }
    }

    OutputStream openDownload(String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            return getContentResolver().openOutputStream(getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv));
        }
        return new FileOutputStream(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name));
    }

    void openChooser() {
        try { startActivityForResult(Intent.createChooser(fileParams.createIntent(), null), REQ_FILE); } catch (ActivityNotFoundException e) { finishFile(null); }
    }

    void finishFile(Uri[] out) {
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_PLAY) {
            // Back, or the film's end: to the screen of the app the site was opened from, not to the site. Only a server or an episode
            // picked in the player still needs the page
            if (res == RESULT_CANCELED && pendingServer == null && pendingEpisode == null) {
                finish();
                return;
            }
            if (pageGone) {
                if (pendingEpisode != null) getIntent().putExtra("season", pendingEpisode[0]).putExtra("episode", pendingEpisode[1]);
                if (res == PlayerActivity.RESULT_FAILED && hasNextSite() && triedSites < MAX_SITES) nextSite(true); else recreate();
                return;
            }
            // The episode the catalog opened may not be the one picked on the site from here on
            // "Use the site's player": the page's player wakes and may load another stream, which must not open ours again. The next
            // page, or the AnantPlayer button, hands over as before
            backAt = res != PlayerActivity.RESULT_FAILED && pendingServer == null && pendingEpisode == null ? String.valueOf(web.getUrl()) : null;
            if (pendingEpisode == null && res != PlayerActivity.RESULT_FAILED) {
                getIntent().removeExtra("season");
                getIntent().removeExtra("episode");
            }
            if (!drives()) hideOpening();
            if (drives()) web.evaluateJavascript(CHIP, null);   // not after "Use the site's player" turned it off
            // The player has been through the other sites that load beside this one (PlayerActivity.recover). One that needs the
            // screen to itself may be left; without one, or with switching off, this page's own player carries on
            if (res == PlayerActivity.RESULT_FAILED && hasNextSite() && App.prefs.getBoolean("autoSwitch", true) && triedSites < MAX_SITES) {
                nextSite(true);
                return;
            }
            if (res == PlayerActivity.RESULT_FAILED || res == PlayerActivity.RESULT_SITE) {
                // The player could not play it, or was turned off: the site's own player carries on (it was held still for ours),
                // from where ours stopped; a stream whose server refused ours is left to the page from now on
                Sniffer.Hit h = sniffer.lastSeen();
                if (h != null && data != null && data.getBooleanExtra("refused", false)) pageOnly(h.url, true);
                else if (h != null && data != null && data.getBooleanExtra("expired", false)) {
                    // the signed address died (410: minted for another network address, or out of time): forget just it and watch for the next one the page fetches
                    sniffer.drop(h.url);
                    sniffer.fresh();
                    String domain = domainOf(h.url);
                    if (failCounts.merge(domain, 1, Integer::sum) >= 2) pageOnly(h.url, true);
                }
                if (film()) { attemptDone = true; App.main.post(() -> stuck(null)); return; }
                long at = res == PlayerActivity.RESULT_SITE && data != null ? data.getLongExtra("at", 0) / 1000 : 0;
                web.evaluateJavascript("postMessage({fp:'play',at:" + at + "},'*')", null);
            } else {
                Sniffer.Hit h = sniffer.lastSeen();
                if (h != null) failCounts.remove(domainOf(h.url));   // it played: the domain is fine again
                if (pendingServer == null) web.evaluateJavascript("postMessage({fp:'pause'},'*')", null);
            }
            return;
        }
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK) {
            ClipData clip = data == null ? null : data.getClipData();
            if (clip != null) {
                out = new Uri[clip.getItemCount()];
                for (int i = 0; i < out.length; i++) out[i] = clip.getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) out = new Uri[]{data.getData()};
        }
        finishFile(out);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Home.holdBack(this, e)) return true;
        int k = e.getKeyCode();
        // OK on the remote while the "Opening" screen is up shows the page (and is not pressed on the page behind it). Only a press that
        // started on the screen counts: the release of the OK that pressed Next episode in the player arrives here after the player
        // closed, and must not take the screen down the moment it goes up
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            boolean up = e.getAction() == KeyEvent.ACTION_UP;
            if (opening != null && opening.getVisibility() == View.VISIBLE) {
                if (film()) return gaveUp ? super.dispatchKeyEvent(e) : true;
                if (!up && e.getRepeatCount() == 0) okOnScreen = true;
                if (up && okOnScreen) hideOpening();
                if (up) okOnScreen = false;
                return true;
            }
            if (up && okOnScreen) { okOnScreen = false; return true; }
        }
        if ((k == KeyEvent.KEYCODE_MEDIA_PLAY || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) && sniffer.has()) {
            if (e.getAction() == KeyEvent.ACTION_UP) playNative();
            return true;
        }
        if (gaveUp) return super.dispatchKeyEvent(e);   // the buttons of our own screen, not the page's pointer
        return pointer != null ? pointer.dispatch(e) : super.dispatchKeyEvent(e);
    }

    // Menu on the remote: reload, WARP for this site, pointer / focus mode
    @Override public boolean onKeyUp(int k, KeyEvent e) {
        if (k != KeyEvent.KEYCODE_MENU) return super.onKeyUp(k, e);
        String key = siteKey();
        boolean off = Warp.bypassed(key);
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        items.add(App.t(R.string.web_reload));
        acts.add(web::reload);
        if (sniffer.has()) { items.add(App.t(R.string.web_play_native)); acts.add(this::playNative); }
        if (hasNextSite()) { items.add(App.t(R.string.web_next_site)); acts.add(() -> nextSite(false)); }
        boolean nat = App.prefs.getBoolean("native", true);
        items.add(App.t(nat ? R.string.web_native_auto : R.string.web_native_off));
        acts.add(() -> {
            App.prefs.edit().putBoolean("native", !nat).apply();
            if (nat) web.evaluateJavascript("var c=document.getElementById('fp-native');c&&c.remove()", null);
            toast(App.t(nat ? R.string.web_native_off_toast : R.string.web_native_on_toast));
        });
        if (nat) {   // this site alone (what "Use the site's player" in the player turns off)
            boolean here = !sitePlayerOnly(key);
            items.add(App.t(here ? R.string.web_native_site_on : R.string.web_native_site_off, key));
            acts.add(() -> {
                sitePlayerOnly(key, here);
                if (here) web.evaluateJavascript("var c=document.getElementById('fp-native');c&&c.remove()", null);
                else if (sniffer.has()) playNative();
                toast(App.t(here ? R.string.web_native_site_off_toast : R.string.web_native_site_on_toast, key));
            });
        }
        items.add(App.t(off ? R.string.web_use_warp : R.string.web_no_warp, key));
        acts.add(() -> { Warp.setBypassed(key, !off); Warp.route(off, web::reload); toast(App.t(off ? R.string.web_warp_on_site : R.string.web_site_direct)); });
        if (pointer != null) {
            items.add(App.t(pointer.on ? R.string.web_to_focus : R.string.web_to_pointer));
            acts.add(() -> { pointer.okSwitched = false; pointer.switchMode(); });
        }
        boolean lite = light();
        items.add(App.t(R.string.home_light_pages) + ": " + App.t(lite ? R.string.home_on : R.string.home_off));
        acts.add(() -> { App.prefs.edit().putBoolean("lightPages", !lite).apply(); web.reload(); });
        boolean clean = App.prefs.getBoolean("cleanvideo", true);
        items.add(App.t(clean ? R.string.web_smooth_on : R.string.web_smooth_off));
        acts.add(() -> { App.prefs.edit().putBoolean("cleanvideo", !clean).apply(); toast(App.t(clean ? R.string.web_smooth_off_toast : R.string.web_smooth_on_toast)); });
        items.add(App.t(R.string.web_back_home));
        acts.add(() -> Home.goHome(this));
        new Popup(this).setTitle(site)
            .setItems(items.toArray(new String[0]), (d, i) -> acts.get(i).run()).show();
        return true;
    }

    // ---- Site ranking and switching (SiteRank): a catalog title that shows no video moves on to the next best site ----

    /** The other sites for the title being opened, best first (TitleActivity.watch fills it), for `chainFor`; `nextSites` are those not tried yet. */
    static final List<Intent> nextSites = new ArrayList<>(), allSites = new ArrayList<>();
    static String chainFor;
    static int triedSites;
    static final int MAX_SITES = 8;
    /** A stream the race found on another site and did not need: the player goes there first when its own stops. */
    static Resolver.Found warm;
    /** What the line is for, and its best sites (more than the race uses): where the player looks for another audio language. */
    static Catalog.Title lineTitle;
    static int[] lineEpisode = {0, 0};
    static List<Sites.Site> lineSites = new ArrayList<>();
    static final int LANGUAGE_SITES = 24;
    private static final java.util.List<String> INDIAN = java.util.Arrays.asList("hi", "ta", "te", "ml", "kn", "bn", "mr", "gu", "pa", "ur");

    /**
     * The title on the sites to try for an audio language: first those that had it before, then those listed under that language (marked
     * "trusted": sure to have it), then all the others, also those you skipped and those that failed. Sites that often ask for a person
     * come last: out of sight nobody can answer, but it may pass by itself.
     */
    static List<Intent> languageLine(Context c, String id, String lang, String except) {
        List<Intent> out = new ArrayList<>();
        Catalog.Title t = lineTitle;
        if (t == null || id == null || !id.equals(chainFor) || !id.equals(t.id)) return out;
        java.util.Set<String> seen = new java.util.HashSet<>(Collections.singleton(except == null ? "" : except));
        SiteRank ranks = siteRanks();
        ranks.language = lang;
        List<Sites.Site> own = new ArrayList<>(), known = new ArrayList<>(), all = new ArrayList<>(), last = new ArrayList<>();
        java.util.Set<String> sure = new java.util.HashSet<>();
        for (Map.Entry<String, List<Sites.Site>> e : Sites.languages().entrySet()) {
            boolean named = Lang.names(e.getKey(), lang, false);
            if (!named && !(e.getKey().contains("Indian") && INDIAN.contains(lang))) continue;   // one list for all languages of India
            for (Sites.Site s : e.getValue()) {
                if (s.adult) continue;
                own.add(s);
                if (named || Lang.names(s.name, lang, false) || Lang.names(String.join(" ", s.tagList), lang, false)) sure.add(s.key());
            }
        }
        Map<Sites.Site, Double> worth = new java.util.IdentityHashMap<>();
        for (Sites.Site s : own) {
            double has = ranks.has(s.key());
            worth.put(s, (has >= 0 ? has : sure.contains(s.key()) ? 0.7 : 0.3) + (Sites.deeplink(s.url, t) != null ? 1 : 0));
        }
        own.sort((a, b) -> Double.compare(worth.get(b), worth.get(a)));
        for (Sites.Site s : lineSites) if (ranks.has(s.key()) >= 0.5) known.add(s);
        all.addAll(known);
        all.addAll(own.subList(0, Math.min(6, own.size())));
        all.addAll(lineSites);
        all.addAll(own);
        for (Sites.Site s : all) if (Sites.cloudflare(s.url)) last.add(s);
        all.removeAll(last);
        all.addAll(last);
        for (Sites.Site s : all) {
            if (out.size() >= LANGUAGE_SITES || !seen.add(s.key())) continue;
            Intent in = TitleActivity.withTitle(t, TitleActivity.titleIntent(c, t, s, s.url))
                .putExtra("season", lineEpisode[0]).putExtra("episode", lineEpisode[1]).putExtra("trusted", sure.contains(s.key()));
            if (Resolver.canRun(in)) out.add(in);
        }
        return out;
    }

    long attemptStart, attemptDeadline, loadedAt;
    boolean attemptDone = true, switching;
    boolean raceOver = true;    // something plays, or the page is yours
    boolean gone;               // this site had its chance: the first other site with a stream plays
    Resolver runner;            // the other site being tried behind this one
    Resolver.Found spare;       // and its stream, once found
    String testing, tested;     // the stream looked at right now (Probe), and the last one that passed
    FrameLayout stage;          // where the other site's page lives, under this one
    final Runnable attemptCheck = this::checkAttempt, joinRace = this::joinRace;

    static void lineUp(String id, List<Intent> others) {
        allSites.clear();
        allSites.addAll(others);
        chainFor = id;
        restartLine();
    }

    static void restartLine() {
        nextSites.clear();
        nextSites.addAll(allSites);
        triedSites = 1;
        warm = null;
    }

    static synchronized void recordSite(String key, SiteRank.Outcome o, long ms) {
        SiteRank r = SiteRank.fromText(App.prefs.getString("siteStats", ""));
        r.record(key, o, ms, System.currentTimeMillis() / 1000);
        App.prefs.edit().putString("siteStats", r.toText()).apply();
    }

    /** A film of this site has sound in this many languages. */
    static synchronized void siteSpeaks(String key, int languages) {
        SiteRank r = siteRanks();
        r.speaks(key, languages);
        App.prefs.edit().putString("siteStats", r.toText()).apply();
    }

    /** A film of this site was heard in these languages. */
    static synchronized void siteHeard(String key, java.util.Collection<String> languages) {
        SiteRank r = siteRanks();
        r.heard(key, languages);
        App.prefs.edit().putString("siteStats", r.toText()).apply();
    }

    /** The site has the film, and not in this language. */
    static synchronized void siteLacks(String key, String language) {
        SiteRank r = siteRanks();
        r.lacks(key, language);
        App.prefs.edit().putString("siteStats", r.toText()).apply();
    }

    static synchronized SiteRank siteRanks() {
        SiteRank r = SiteRank.fromText(App.prefs.getString("siteStats", ""));
        r.language = PlayerActivity.setLanguage();
        return r;
    }

    /** What an anime site's episode pages are opened in: the language you set says it, else what you picked on the site before. */
    static String subOrDub(String site) {
        String set = PlayerActivity.setLanguage();
        if (set.equals("en") || set.equals("ja")) return set.equals("en") ? "dub" : "sub";
        return App.prefs.getString("siteAudio:" + site, "").toLowerCase(java.util.Locale.ROOT).contains("dub") ? "dub" : "sub";
    }

    String rankKey() {
        return Sites.name(Sites.hostOf(siteUrl));
    }

    /** A catalog title: this site runs alone for a while, then the next best one joins in; no video within 20 s (Race.limit) and it failed. */
    void startAttempt() {
        stopRace();
        if (show == null) return;
        attemptStart = SystemClock.uptimeMillis();
        attemptDeadline = attemptStart + Race.limit(siteRanks().usualMs(rankKey()), pendingQuery != null);
        attemptDone = raceOver = gone = false;
        loadedAt = 0;
        testing = tested = null;
        App.main.removeCallbacks(attemptCheck);
        App.main.postDelayed(attemptCheck, attemptDeadline - attemptStart);
        App.main.postDelayed(joinRace, Race.delay(siteRanks().usualMs(rankKey())));
    }

    void checkAttempt() {
        if (attemptDone || isFinishing()) return;
        long now = SystemClock.uptimeMillis();
        if ((testing != null || sniffer.has()) && now < attemptDeadline + Race.TEST_MS) { App.main.postDelayed(attemptCheck, 1000); return; }   // its stream is here, or being tested
        if (now < attemptDeadline) { App.main.postDelayed(attemptCheck, attemptDeadline - now); return; }
        long more = trouble != null ? 0 : Race.more(now - attemptStart, loadedAt == 0 ? -1 : now - loadedAt);
        if (more > 0) { App.main.postDelayed(attemptCheck, more); return; }
        siteFailed();
    }

    /** The device has a network with internet: with none, every site fails alike and switching would only use them up. */
    static boolean online() {
        try {
            android.net.ConnectivityManager cm = App.app.getSystemService(android.net.ConnectivityManager.class);
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc != null && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** The site itself did not answer (no connection to it, or an error page): no use waiting for it. */
    void siteDown() {
        if (show == null || attemptDone || switching || isFinishing() || !online()) return;
        App.main.postDelayed(() -> { if (!isFinishing() && !attemptDone) siteFailed(); }, spare == null && runner == null && !film() ? 1500 : 0);   // the toast about the error shows first
    }

    /** This site had its chance. The race goes on without it; where there is no race, the next site opens in its place. */
    void siteFailed() {
        android.util.Log.i("web", site + " failed after " + (SystemClock.uptimeMillis() - attemptStart) + " ms");
        attemptDone = true;
        App.main.removeCallbacks(attemptCheck);
        recordSite(rankKey(), SiteRank.Outcome.FAILED, 0);
        gone = true;
        if (spare != null) { playSpare(); return; }
        if (runner != null) { step(App.t(R.string.web_site_next, site, runner.from.getStringExtra("site")), null); return; }
        if (film()) { stuck(null); return; }
        if (!racing() || !Resolver.roomForTwo()) { nextSite(true); return; }
        joinRace();
    }

    boolean racing() {
        return show != null && show.id.equals(chainFor) && drives() && App.prefs.getBoolean("autoSwitch", true);
    }

    /** The next site not tried yet that can load beside this one; null when none is left. */
    static Intent nextRunner(String id) {
        if (id == null || !id.equals(chainFor) || triedSites >= MAX_SITES || !App.prefs.getBoolean("autoSwitch", true)) return null;
        for (Intent i : nextSites) if (Resolver.canRun(i)) { nextSites.remove(i); triedSites++; return i; }
        return null;
    }

    /** A site whose page was closed before it could show anything keeps its turn. */
    static void backInLine(Intent i) { nextSites.add(0, i); triedSites--; }

    static boolean hasRunner(String id) {
        if (id == null || !id.equals(chainFor) || triedSites >= MAX_SITES || !App.prefs.getBoolean("autoSwitch", true)) return false;
        for (Intent i : nextSites) if (Resolver.canRun(i)) return true;
        return false;
    }

    /** The best site is slower than usual, or out: the next best one is opened behind it. */
    void joinRace() {
        if (raceOver || isFinishing() || !resumed || runner != null || spare != null || !racing() || !online() || !Resolver.roomForTwo()) return;
        Intent next = nextRunner(show.id);
        if (next == null) {
            if (!gone) return;
            if (hasNextSite() && triedSites < MAX_SITES) { nextSite(true); return; }   // one that needs the screen to itself
            raceOver = true;
            fail(App.t(R.string.web_site_no_video, site));   // the page is what is left
            return;
        }
        String name = String.valueOf(next.getStringExtra("site"));
        if (opening.getVisibility() == View.VISIBLE) step(gone ? App.t(R.string.web_site_next, site, name) : App.t(R.string.web_also_trying, name), null);
        runner = new Resolver(this, stage, next, getIntent().getIntExtra("season", 0), getIntent().getIntExtra("episode", 0), false, new Resolver.Done() {
            @Override public void found(Resolver.Found f) {
                runner = null;
                spare = f;
                // yours is the page while you look at it: then the other stream waits
                if (!raceOver && (gone || opening.getVisibility() == View.VISIBLE)) playSpare();
            }

            @Override public void failed(String why) {
                runner = null;
                recordSite(Resolver.keyOf(next), SiteRank.Outcome.ABANDONED, 0);   // half: behind the screen a site has it harder
                App.main.post(joinRace);
            }
        });
        runner.start();
    }

    /** The race ends here: a site still being tried goes back in line, a stream already found stays ready for the player. */
    void stopRace() {
        raceOver = true;
        App.main.removeCallbacks(joinRace);
        if (runner != null) {
            runner.cancel();
            nextSites.add(0, runner.from);
            triedSites--;
            runner = null;
        }
        if (spare != null) { warm = spare; spare = null; }
    }

    /** The other site was first: its stream goes to the player. */
    void playSpare() {
        Resolver.Found f = spare;
        spare = null;
        if (f == null || !resumed || isFinishing()) { spare = f; return; }
        if (!attemptDone) recordSite(rankKey(), SiteRank.Outcome.OUTRUN, SystemClock.uptimeMillis() - attemptStart);
        attemptDone = true;
        App.main.removeCallbacks(attemptCheck);
        stopRace();
        if (!gone) {   // only slower: first in line should that stream break off
            nextSites.add(0, new Intent(getIntent()));
            triedSites--;
        }
        servers.clear();   // this page's lists are not that stream's
        qualities.clear();
        audios.clear();
        hush();
        toast(App.t(R.string.web_playing_from, f.site()));
        startActivityForResult(PlayerActivity.open(this, f), REQ_PLAY);
    }

    /** This site's stream goes to the player, which scores the site once it has really played. */
    long attemptFound() {
        long ms = attemptDone ? 0 : SystemClock.uptimeMillis() - attemptStart;   // 0: played again later, its time means nothing
        attemptDone = true;
        App.main.removeCallbacks(attemptCheck);
        stopRace();
        return ms;
    }

    /** The site's own player has the video (it plays there, not in ours): that is all there is to see of it. */
    void attemptWorked() {
        if (attemptDone) return;
        recordSite(rankKey(), SiteRank.Outcome.WORKED, attemptFound());
    }

    /** Left before the attempt ended: half a failure, unless it was within 8 s (a change of mind says nothing about the site). */
    void endAttempt() {
        stopRace();
        App.main.removeCallbacks(attemptCheck);
        if (attemptDone) return;
        attemptDone = true;
        if (SystemClock.uptimeMillis() - attemptStart > 8000) recordSite(rankKey(), SiteRank.Outcome.ABANDONED, 0);
    }

    /**
     * A catalog title's stream is looked at before the player opens (Probe), while the page's server list is read. A dead one is
     * dropped and the page watched for the next; true when the hand-off has to wait for the answer.
     */
    boolean test(Sniffer.Hit hit) {
        if (show == null || raceOver || hit == null || hit.url.equals(tested)) return false;
        if (testing != null) return true;
        testing = hit.url;
        String ua = web.getSettings().getUserAgentString(), at = web.getUrl();
        App.io.execute(() -> {
            Probe.Whole w = Resolver.whole(sniffer, hit, ua, at);
            Probe.Result r = w.test;
            Sniffer.Hit film = ((Sniffer.Hit) w.stream.tag).with(w.audio);
            boolean half = r.silent() || r.soundOnly();
            android.util.Log.i("web", "stream test " + r + (half ? r.silent() ? ", no sound" : ", no picture" : film.audio.isEmpty() ? "" : ", sound apart") + " " + film.url);
            App.main.post(() -> {
                if (!hit.url.equals(testing)) return;   // another attempt began meanwhile
                testing = null;
                if (isFinishing() || raceOver) return;
                // half a film is for when no other site is left
                if (r.verdict != Probe.Verdict.DEAD && !(half && (runner != null || spare != null || hasRunner(show.id)))) {
                    tested = film.url;
                    sniffer.choose(film);
                    onStream();
                    return;
                }
                sniffer.drop(hit.url);
                if (sniffer.has()) { onStream(); return; }
                if (r.refused() && runner == null && spare == null && !hasRunner(show.id)) {   // its server answers its own page only, and there is nowhere else to go
                    pageOnly(hit.url, true);
                    if (film()) { stuck(null); return; }
                    attemptWorked();
                    hideOpening();
                    return;
                }
                sniffer.fresh();
                if (gone) joinRace(); else { App.main.removeCallbacks(joinRace); joinRace(); }   // no point in waiting out the head start
            });
        });
        return true;
    }

    // Choosing a server or pressing Play on the page: the limit moves to 45 s after the last press (at most 3 min in all)
    @Override public void onUserInteraction() {
        super.onUserInteraction();
        if (!attemptDone) attemptDeadline = Math.max(attemptDeadline, Math.min(SystemClock.uptimeMillis() + 45000, attemptStart + 180000));
    }

    boolean hasNextSite() {
        return show != null && show.id.equals(chainFor) && !nextSites.isEmpty();
    }

    /** Opens the title on the next best site in this one's place: from the menu, or by itself (`auto`) where two pages do not fit. */
    void nextSite(boolean auto) {
        endAttempt();
        if (auto && !App.prefs.getBoolean("autoSwitch", true)) { toast(App.t(R.string.web_site_no_video, site)); return; }
        if (!hasNextSite() || auto && triedSites >= MAX_SITES) { toast(App.t(auto ? R.string.web_site_no_video : R.string.web_no_next_site, site)); return; }
        Intent next = nextSites.remove(0);
        triedSites++;
        toast(App.t(R.string.web_site_next, site, String.valueOf(next.getStringExtra("site"))));
        switching = true;
        startActivity(next);
        finish();
    }

    String siteKey() {
        return siteOf(String.valueOf(Uri.parse(siteUrl).getHost()));
    }

    // Cloudflare's "Attention Required" is a hard block of WARP's shared address: retry this site direct, once, and remember it
    void cloudflareCheck(WebView v) {
        String title = String.valueOf(v.getTitle());
        String key = siteKey();
        if (title.startsWith("Attention Required") && !Warp.bypassed(key) && Warp.state == Warp.State.ON) {
            Warp.setBypassed(key, true);
            toast(App.t(R.string.web_cf_blocked, key));
            Warp.route(false, v::reload);
        } else if (title.startsWith("Just a moment")) {
            Sites.markCloudflare(siteUrl);   // listed last from now on
            if (film()) {   // often it lets the page through by itself; a box to tick is for you, and another site may need none
                trouble = App.t(R.string.web_needs_person, site);
                pageTrouble(title, false);
            } else toast(App.t(App.tv ? R.string.web_cf_check_tv : R.string.web_cf_check));
        }
    }

    @Override public void onBackPressed() {
        if (fullscreen != null) {   // the site's own player: back to the app, as from ours
            chrome.onHideCustomView();
            finish();
        }
        else if (opening.getVisibility() == View.VISIBLE) { if (film()) finish(); else hideOpening(); }
        else closePopupOrGoBack();
    }

    /**
     * The backdrop goes up (or says the next thing the app is doing) and the 40 s wait starts over; if nothing moves on it comes down
     * by itself, with `giveUp` as a note. Not after you looked at the page, until the app starts something new.
     */
    void step(String text, String giveUp) {
        step("load", text, giveUp);
    }

    /** `gif`: the cat for this moment, load | done (ignored without the cats). */
    void step(String gif, String text, String giveUp) {
        if (dismissed && !film() || opening == null || !drives()) return;
        if (gaveUp) {
            gaveUp = false;
            openingChoices.setVisibility(View.GONE);
            openingHint.setText(App.t(R.string.web_opening_hint));
            openingSpin.setVisibility(openingGif == null ? View.VISIBLE : View.GONE);
        }
        if (openingGif != null && !gif.equals(openingGif.want)) openingGif.play(gif);
        openingText.setText(text);
        opening.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(openingGiveUp);
        openingGiveUp = () -> fail(giveUp);
        App.main.postDelayed(openingGiveUp, 40000);
    }

    /** Stuck: the backdrop says so for a few seconds, then the page is yours (the note is also a toast when no backdrop is up). */
    void fail(String note) {
        if (isFinishing()) return;
        if (film()) { stuck(note); return; }
        if (opening.getVisibility() != View.VISIBLE) { if (note != null) toast(note); return; }
        if (openingGif != null) openingGif.play("fail");
        openingText.setText(note != null ? note : App.t(R.string.web_step_failed));
        App.main.removeCallbacks(openingGiveUp);
        openingGiveUp = this::hideOpening;
        App.main.postDelayed(openingGiveUp, 4000);
    }

    boolean yours;              // "Open the site": the page is yours from then on
    boolean pageGone;           // the system closed the page's process under the player
    boolean gaveUp;             // the screen says that nothing worked, with its two buttons
    TextView openingHint;
    View openingSpin;
    LinearLayout openingChoices;
    String trouble;             // what this page said was wrong, for that screen

    /** Something to watch, opened from the app: it plays in the app's player, and until it does this screen says what is going on, never the site. */
    boolean film() {
        return !yours && drives() && (show != null || getIntent().getBooleanExtra("live", false) && getIntent().getBooleanExtra("play", false));
    }

    View choice(int label, boolean main, Runnable run) {
        TextView b = new TextView(this);
        b.setText(App.t(label));
        b.setTextSize(App.tv ? 17 : 15);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setTextColor(main ? Home.BG : Home.TEXT);
        b.setPadding(Home.dp(this, 20), Home.dp(this, 11), Home.dp(this, 20), Home.dp(this, 11));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(Home.dp(this, 24));
        bg.setColor(main ? Home.TEXT : Home.CARD);
        b.setBackground(bg);
        b.setFocusable(true);
        b.setOnFocusChangeListener((v, on) -> { bg.setStroke(on ? Home.dp(this, 3) : 0, Home.ACCENT); v.setScaleX(on ? 1.05f : 1); v.setScaleY(on ? 1.05f : 1); });
        b.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(Home.dp(this, 6), 0, Home.dp(this, 6), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** This page brought nothing that plays in the app: the next site, as long as there is one, else the screen says so. */
    void stuck(String note) {
        if (isFinishing() || gaveUp) return;
        if (!attemptDone) { siteFailed(); return; }
        gone = true;
        if (spare != null) { raceOver = false; playSpare(); return; }
        if (runner != null) { step(App.t(R.string.web_site_next, site, runner.from.getStringExtra("site")), null); return; }
        if (racing() && Resolver.roomForTwo() && hasRunner(show.id) && resumed && online()) { raceOver = false; joinRace(); return; }
        if (hasNextSite() && App.prefs.getBoolean("autoSwitch", true) && triedSites < MAX_SITES && online()) { nextSite(true); return; }
        nothingWorked(note);
    }

    void nothingWorked(String note) {
        raceOver = gaveUp = true;
        App.main.removeCallbacks(openingGiveUp);
        hush();
        openingText.setText(!online() ? App.t(R.string.player_no_network) : triedSites > 1 ? App.t(R.string.web_none_worked, triedSites) : App.t(R.string.web_site_no_video, site));
        openingHint.setText(note != null ? note : trouble != null ? trouble : App.t(R.string.web_none_hint));
        if (openingGif != null) openingGif.play("fail");
        openingSpin.setVisibility(View.GONE);
        openingChoices.setVisibility(View.VISIBLE);
        opening.setVisibility(View.VISIBLE);
        openingChoices.getChildAt(0).requestFocus();
    }

    /** From the beginning: this site and the ones after it once more. */
    void tryAgain() {
        if (show != null && show.id.equals(chainFor)) restartLine();
        recreate();
    }

    /** Asked for in so many words: a check only a person can answer, or a stream that only its own page plays. */
    void showSite() {
        boolean refused = sniffer.lastSeen() != null;
        yours = true;
        gaveUp = false;
        backAt = refused ? String.valueOf(web.getUrl()) : null;   // a stream it starts after a check still goes to the app's player
        hideOpening();
        web.requestFocus();
        web.evaluateJavascript("postMessage({fp:'" + (refused ? "play" : "release") + "'},'*')", null);
    }

    /**
     * The page itself says it cannot play this (its player's error, "video not found"; frame.js), or its player's frame did not load:
     * the next site starts now. `sure`: and this one gets 6 s more, in case it goes on to another server by itself.
     */
    void pageTrouble(String what, boolean sure) {
        android.util.Log.i("web", "trouble on the page: " + what);
        if (!film() || attemptDone || isFinishing() || sniffer.has() || testing != null) return;
        App.main.removeCallbacks(joinRace);
        joinRace();
        if (!sure) return;
        if (trouble == null) trouble = App.t(R.string.web_says, site, what);
        attemptDeadline = Math.min(attemptDeadline, SystemClock.uptimeMillis() + Race.TROUBLE_MS);
        App.main.removeCallbacks(attemptCheck);
        App.main.post(attemptCheck);
    }

    /** An <iframe>'s own page, not one of the files it loads. */
    static boolean frame(WebResourceRequest r) {
        if (r.isForMainFrame() || r.getRequestHeaders() == null) return false;
        String accept = header(r.getRequestHeaders(), "Accept");
        return accept != null && accept.startsWith("text/html") && !AdBlock.blocked(String.valueOf(r.getUrl().getHost()));
    }

    /** What to tell when playing never started: the episode to pick by hand, if one was asked for. */
    String sorry() {
        int e = getIntent().getIntExtra("episode", 0);
        return e > 0 ? App.t(R.string.web_pick_episode, Math.max(1, getIntent().getIntExtra("season", 0)), e) : null;
    }

    void hideOpening() {
        dismissed = true;
        if (opening != null) opening.setVisibility(View.GONE);
        App.main.removeCallbacks(openingGiveUp);
    }

    /** A round Home button over the page (phones), top right where the player has it too. */
    void addHomeButton(FrameLayout root) {
        int size = Home.dp(this, 40);
        ImageView b = new ImageView(this);
        b.setImageResource(R.drawable.ic_p_home);
        b.setColorFilter(Home.ACCENT);   // the player's house is the same
        b.setPadding(size / 6, size / 6, size / 6, size / 6);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x99000000);   // darker than the player's: pages are bright
        b.setBackground(bg);
        b.setContentDescription(App.t(R.string.player_home));
        b.setOnClickListener(v -> { if (adultSite) Home.goMature(this); else Home.goHome(this); });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, Home.dp(this, 10) + (urlBar == null ? 0 : urlBar.getLayoutParams().height), Home.dp(this, 16), 0);
        root.addView(b, lp);
    }

    // An open pop-up on the page gets closed first (the page script knows); otherwise Back leaves as usual.
    // The answer comes back asynchronously, so a stuck page can't make Back dead: after 400 ms we go back anyway.
    void closePopupOrGoBack() {
        if (spatnav == null) { goBackOrFinish(); return; }
        final boolean[] answered = {false};
        web.evaluateJavascript("window.__fpBack ? __fpBack() : false", v -> {
            if (answered[0]) return;
            answered[0] = true;
            if (!"true".equals(v)) goBackOrFinish();
        });
        App.main.postDelayed(() -> {
            if (answered[0]) return;
            answered[0] = true;
            goBackOrFinish();
        }, 400);
    }

    void goBackOrFinish() {
        // a film or a match opened from the app plays here: its page is the player, and what is behind it is the site
        boolean player = (show != null || getIntent().getBooleanExtra("live", false)) && sniffer.lastSeen() != null;
        if (web.canGoBack() && !player) web.goBack(); else finish();
    }

    @Override protected void onStop() {
        if (film()) App.main.removeCallbacks(openingGiveUp); else hideOpening();   // the player is on screen now
        super.onStop();
    }

    @Override protected void onPause() {
        resumed = false;
        boolean racingOn = !raceOver;
        stopRace();              // its page would stand still with this one
        raceOver = !racingOn;    // back on this screen it goes on
        App.main.removeCallbacks(capture);
        capture.run();
        super.onPause();
        web.onPause();
        web.pauseTimers();       // a page that isn't on screen must not keep running its scripts and ads
        CookieManager.getInstance().flush();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (film() && !gaveUp && opening.getVisibility() == View.VISIBLE) { App.main.removeCallbacks(openingGiveUp); App.main.postDelayed(openingGiveUp, 40000); }
        if (!raceOver) App.main.postDelayed(joinRace, Math.max(0, attemptStart + Race.delay(siteRanks().usualMs(rankKey())) - SystemClock.uptimeMillis()));
        // the player asked for another server or episode: the page's own player may play again (it was held while the app's played)
        if (pendingEpisode != null || pendingServer != null) web.evaluateJavascript("postMessage({fp:'release'},'*')", null);
        if (pendingEpisode != null) {
            int[] ep = pendingEpisode;
            pendingEpisode = null;
            openEpisode(ep[0], ep[1], null);
        }
        if (pendingServer != null) {
            String k = pendingServer;
            pendingServer = null;
            dismissed = false;
            step(App.t(R.string.web_step_play), null);
            sniffer.fresh();
            web.evaluateJavascript(clickJs(k), null);
        }
        web.onResume();
        web.resumeTimers();
    }

    // A WebView still attached to the window can't be destroyed: Chromium keeps it, and with it this activity.
    // Detach first, drop every callback that points back here, then destroy.
    @Override protected void onDestroy() {
        if (active == this) active = null;
        endAttempt();
        Warp.route(true);
        App.main.removeCallbacks(capture);
        App.main.removeCallbacks(openingGiveUp);
        if (fileCb != null) { fileCb.onReceiveValue(null); fileCb = null; }
        if (fullscreen != null) chrome.onHideCustomView();
        if (pointer != null) pointer.release();
        web.stopLoading();
        web.removeJavascriptInterface("AnantPlay");
        web.setWebChromeClient(null);
        web.setWebViewClient(new WebViewClient());
        web.setDownloadListener(null);
        ViewGroup parent = (ViewGroup) web.getParent();
        if (parent != null) parent.removeView(web);
        web.removeAllViews();
        web.destroy();
        super.onDestroy();
    }

    boolean granted(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    FrameLayout decor() {
        return (FrameLayout) getWindow().getDecorView();
    }

    TextView urlBar;   // null unless Settings, Address bar is on

    /** Type an address (or words to search for) and go there. */
    void editAddress() {
        EditText in = field(this, App.t(R.string.web_address), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        in.setText(web.getUrl());
        in.selectAll();
        new Popup(this).setTitle(App.t(R.string.web_go_to)).setView(box(this, in))
            .setPositiveButton(App.t(R.string.web_go), (d, w) -> {
                String s = in.getText().toString().trim();
                if (s.isEmpty()) return;
                if (!s.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) s = s.contains(".") && !s.contains(" ") ? "https://" + s : "https://duckduckgo.com/?q=" + Uri.encode(s);
                web.loadUrl(s);
            })
            .setNegativeButton(android.R.string.cancel, null).show();
        in.requestFocus();
    }

    static EditText field(Context c, String hint, int type) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setInputType(type);
        e.setTypeface(Typeface.DEFAULT);
        return e;
    }

    static LinearLayout box(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = Home.dp(c, 20);
        l.setPadding(pad, pad / 2, pad, 0);
        for (View v : views) l.addView(v);
        return l;
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
