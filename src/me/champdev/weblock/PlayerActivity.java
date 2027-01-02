package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONObject;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Plays the stream a site started in a real ExoPlayer (hardware decoder, no web page painted over it). Remote: OK pause, left/right seek, up controls, down settings. */
public class PlayerActivity extends Activity {
    static final String TAG = "player";
    // Where each stream was left, so Back to the page and "Play natively" again picks up there (until the app is closed)
    static final Map<String, Long> resume = new HashMap<>();
    // A server/quality switch happens on the page and starts a new stream: keep the position across it
    static long carryMs, carryAt;
    static PlayerActivity current;   // the open player, for casts to this TV (Cast)
    static final int REQ_CAST = 7;
    String casting;                  // the TV this video was sent to, while the phone is its remote
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    static final int GESTURE_BAR_DP = 140;

    ExoPlayer player;
    SurfaceView surface;
    android.view.TextureView texture;   // Crop and Stretch draw here (see fit)
    boolean onTexture;
    TextView subtitle, title, time, notice;
    boolean timeLeft;    // the time shows what is left
    View spinner;
    boolean pictured;     // this stream's first picture is on the screen: until then the ring turns
    TextView speedLine;   // under the spinner while it buffers: how fast the video comes in
    final java.util.concurrent.atomic.AtomicLong netBytes = new java.util.concurrent.atomic.AtomicLong();   // every byte the player downloaded
    long speedBytes, speedAt;
    ImageView playPause;
    SeekBar seek;
    View controls;
    String base;
    ProxySelector previousProxy;
    boolean dragging;
    long pending = -1; // where the last seek key press is heading; the real seek happens once the key rests
    float videoRatio;
    long hideAt;
    LinearLayout topRow, timeRow, chipRow, centerRow, titles;   // at the top, over the seek bar, under it; play and its neighbours; the title
    final List<LinearLayout> chips = new ArrayList<>();
    LinearLayout chipCast, chipRotate, chipEpisodes, chipPrev, chipNext, chipDub, chipServers, chipQuality, chipSubs, chipSpeed, chipDownload, chipMore, chipHome, chipLock, chipZoom;
    boolean downloadInMore;   // phone: the row is narrow, so Download (picked now and then) is in More; Quality stays in the row
    boolean audioFromPage;   // the language button lists the page's languages (Sub / Dub, English / Hindi), not the stream's audio tracks
    Catalog.Title seriesInfo;   // the series playing, with its episodes (for Episodes and Next)
    View panel;                 // the Episodes list, over the video
    boolean shelfOpen;          // the panel is the strip of cards along the bottom (the controls stay on with it)
    TextView skipBtn;           // Skip intro / Skip recap / Next episode, over the picture
    ImageView adultHome;        // the floating home button in an adult stream: always on screen, top right
    TextView tip;               // the name of the button the remote is on (icons only otherwise)
    View tipFor;                // the button the label above is showing the name of
    final SpeechMeter meter = new SpeechMeter();   // how loud the dialogue is, every 0.1 s (subtitle auto-sync)
    List<long[]> syncCues;      // the shown subtitle file's lines (as the file times them), to line up with the speech
    int syncTries;
    long syncSet;               // the timing auto-sync last set (a different one means you set it yourself: then it stops)
    List<Skips.Part> skips = new ArrayList<>();
    final java.util.Set<Skips.Part> skipDone = new java.util.HashSet<>();   // skipped, or the next episode was refused by seeking back
    Skips.Part skipShown;
    boolean skipsAsked;
    Skips.Part tail;            // the last 30 s, when no credits are known for this copy
    int cutTop, cutRight;       // the camera cutout's room at the top and right (the Episodes list keeps clear of it)
    String chipLayoutKey = "";
    LinearLayout topBar, bottomBar;      // padded for notches
    View rew, fwd;                       // the -10 / +10 buttons beside play
    TextView epLine;                     // "Season 1 · Episode 3" under the title
    LinearLayout gesture;                // brightness / volume swipe indicator
    ImageView gestureIcon;
    View gestureFill;                    // the filled part of the indicator's vertical bar
    TextView gestureText;
    int zoom = 0;   // Fit at the start of every playback (the choice is not remembered)
    float pinch = 1;  // Fit only: how much two fingers made it bigger

    String zoomName(int z) {
        if (z == 0 && pinch > 1) return Math.round(pinch * 100) + "%";
        return Picture.NAMES[z] != null ? Picture.NAMES[z] : App.t(Picture.MODES[z] == Picture.FIT ? R.string.player_zoom_fit : Picture.MODES[z] == Picture.FILL ? R.string.player_zoom_fill : R.string.player_zoom_stretch);
    }

    android.media.audiofx.LoudnessEnhancer booster;   // Volume boost, on the player's audio session
    android.media.audiofx.Equalizer voices;           // Dialog boost, same session
    // Every video starts with the Settings defaults; the Audio button changes them for this video only
    int boost = boostDb();
    int voice = dialogLevel();
    boolean subsTried;   // the remembered or automatic subtitles were looked at for this video
    MediaItem.Builder mediaItem;   // kept so an OpenSubtitles pick can be added to the playing stream
    List<MediaItem.SubtitleConfiguration> subList;

    private float shownFps;

    long startedAt;   // where this video was resumed (0: from the start)
    int saveTicks;
    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (controls.getVisibility() == View.VISIBLE) update();   // nothing to draw while only the picture shows
            checkSkip();
            watchHealth();
            if (++saveTicks >= 20) { saveTicks = 0; if (player != null && player.isPlaying()) savePosition(); }   // every 10 s: a killed app still has the place
            if (Math.round(measuredFps) != Math.round(shownFps)) { shownFps = measuredFps; refreshChips(); }
            App.main.postDelayed(this, 500);
        }
    };

    static android.content.Intent open(android.content.Context c, String url, boolean dash, Map<String, String> headers, List<String> subs, String title) {
        return new android.content.Intent(c, PlayerActivity.class).putExtra("url", url).putExtra("dash", dash)
            .putExtra("headers", new JSONObject(headers).toString()).putStringArrayListExtra("subs", new ArrayList<>(subs)).putExtra("title", title);
    }

    /** A stream the race found on another site (WebActivity.playSpare). */
    static android.content.Intent open(android.content.Context c, Resolver.Found f) {
        android.content.Intent from = f.from;
        return open(c, f.hit.url, f.hit.dash, f.headers, f.subs, f.pageTitle).putExtra("subLabels", f.subLabels)
            .putExtra("pageTitle", f.pageTitle).putExtra("pageUrl", f.pageUrl).putExtra("site", f.site()).putExtra("siteUrl", from.getStringExtra("siteUrl"))
            .putExtra("image", from.getStringExtra("poster")).putExtra("imdb", from.getStringExtra("imdb")).putExtra("series", from.getBooleanExtra("series", false))
            .putExtra("tmdb", from.getStringExtra("tmdb")).putExtra("anime", from.getBooleanExtra("anime", false))
            .putExtra("season", from.getIntExtra("season", 0)).putExtra("episode", from.getIntExtra("episode", 0))
            .putExtra("progressive", f.hit.progressive).putStringArrayListExtra("audio", new ArrayList<>(f.hit.audio)).putExtra("rankKey", f.key()).putExtra("foundMs", f.ms);
    }

    /** The IPTV channel's own address for its records; a Stalker channel plays from a link made for this one play. */
    String channel() {
        String c = getIntent().getStringExtra("channel");
        return c != null ? c : getIntent().getStringExtra("url");
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String url = getIntent().getStringExtra("url");
        if (url == null) { finish(); return; }
        base = Sniffer.path(url);
        Subs.delayMs = 0;   // timing belongs to one video
        // The manifest says fullUser: a phone opens the player the way it is held (no landscape flash), a TV is landscape anyway.
        // The Full screen button turns a phone by hand.
        if (getIntent().hasExtra("mime")) {   // a channel: the row or filtered grid it was picked from, else its category's neighbours
            List<Iptv.Channel> from = Iptv.pickedFrom;
            boolean in = false;
            if (from != null) for (Iptv.Channel c : from) in |= c.url.equals(channel());
            sibs = in && from.size() > 1 ? from : Iptv.siblings(channel());
        }
        buildUi();
        routeThroughWarp();
        startPlayer(url);
    }

    List<Iptv.Channel> sibs = new ArrayList<>();   // a live channel's category and then the country's other ones, for Channels and the +/- keys

    /** The channel `dir` places on in its category (wraps round); null when this is not a listed channel. */
    Iptv.Channel channelStep(int dir) {
        for (int i = 0; i < sibs.size() && sibs.size() > 1; i++)
            if (sibs.get(i).url.equals(channel())) return sibs.get(((i + dir) % sibs.size() + sibs.size()) % sibs.size());
        return null;
    }

    void playChannel(Iptv.Channel c) {
        if (c == null) return;
        say(c.name);
        Iptv.play(this, c);
        finish();
    }

    /** The channels of this one's category, then the country's other categories, as a strip of cards along the bottom (a window of them around the one playing). */
    void channelsShelf() {
        int at = 0;
        for (int i = 0; i < sibs.size(); i++) if (sibs.get(i).url.equals(channel())) at = i;
        int from = Math.max(0, at - 20);
        List<Iptv.Channel> list = sibs.subList(from, sibs.size());   // this category, then the country's other ones; the strip adds cards as it is scrolled
        Iptv.Channel me = sibs.get(at);
        shelf(App.t(R.string.player_channels) + "  \u00B7  " + Home.groupName(me.cats[0]) + (me.country.isEmpty() ? "" : "  \u00B7  " + me.country), list.size(), 0,
            i -> new String[]{list.get(i).name, list.get(i).logo}, i -> { if (list.get(i) != me) playChannel(list.get(i)); }, at - from);
    }

    /**
     * More like this: AIOMetadata's similar titles (the title page's row), else Recs (same language and genres), as a strip;
     * a movie with none gets the popular ones. Picking one opens its page.
     */
    void moreShelf() {
        String imdb = getIntent().getStringExtra("imdb"), type = getIntent().getBooleanExtra("series", false) ? "series" : "movie";
        say(App.t(R.string.home_loading));
        App.io.execute(() -> {
            List<Catalog.Title> like = Aio.catalog(type, "aiom.similar") != null ? Catalog.list(type, Aio.ROW + type + "/aiom.similar/similar=" + imdb) : null;
            if (like == null || like.isEmpty()) like = Recs.like(imdb, type);
            List<Catalog.Title> found = like;
            runOnUiThread(() -> {
                if (isFinishing() || player == null) return;
                if (!found.isEmpty()) moreShelf(found, App.t(R.string.player_more_like));
                else if (seriesInfo == null) popularShelf();
                else say(App.t(R.string.home_nothing_here));
            });
        });
    }

    /** Other movies to go to (the viewer's country's when there are, else the new ones), as the same strip. */
    void popularShelf() {
        String region = App.region();
        List<Catalog.Title> hit = Catalog.languages(region).length > 0 ? Catalog.cached("movie", "local=" + region) : null;
        if (hit == null || hit.isEmpty()) hit = Catalog.cached("movie", "genre=" + Catalog.NEW);
        if (hit == null || hit.isEmpty()) hit = Catalog.cached("movie", "");
        if (hit == null || hit.isEmpty()) {   // nothing on disk (a first run, or the lists ran out): ask, then open
            say(App.t(R.string.home_loading));
            App.io.execute(() -> {
                List<Catalog.Title> got = Catalog.list("movie", "");
                runOnUiThread(() -> { if (isFinishing()) return; if (got == null || got.isEmpty()) say(App.t(R.string.home_catalog_offline)); else moreShelf(got, App.t(R.string.player_more_watch)); });
            });
            return;
        }
        moreShelf(hit, App.t(R.string.player_more_watch));
    }

    void moreShelf(List<Catalog.Title> l, String heading) {
        String playing = String.valueOf(getIntent().getStringExtra("imdb"));
        List<Catalog.Title> list = new ArrayList<>();
        for (Catalog.Title t : l) if (!t.id.equals(playing) && list.size() < 40) list.add(t);
        shelf(heading, list.size(), 1, i -> new String[]{list.get(i).name, list.get(i).poster}, i -> {
            Catalog.Title t = list.get(i);
            startActivity(new Intent(this, TitleActivity.class).putExtra("id", t.id).putExtra("type", t.type).putExtra("name", t.name)
                .putExtra("year", t.year).putExtra("poster", t.poster).putExtra("tmdb", t.tmdb).putExtra("anime", t.anime));
            finish();
        }, -1);
    }

    /**
     * A strip of cards along the bottom, over the picture (the video keeps playing): `n` cards, each {name, picture} from `item`;
     * `kind`: 0 = wide tiles with a logo, 1 = upright posters, 2 = wide pictures. The buttons move up and sit above it. Left/Right move, OK picks, Back or a tap outside closes. `current` is marked.
     */
    void shelf(String title, int n, int kind, java.util.function.IntFunction<String[]> item, java.util.function.IntConsumer pick, int current) {
        boolean posters = kind == 1;
        FrameLayout root = (FrameLayout) controls.getParent();
        if (panel != null) root.removeView(panel);
        // The title and the buttons (Previous, Next...) stay on screen: they move up and the strip takes the bottom edge
        showControls();
        rowFocus(false);
        controls.setVisibility(View.VISIBLE);
        tip.setVisibility(View.GONE);
        hideAt = Long.MAX_VALUE;
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setClickable(true);   // a tap on the strip is not a tap on the picture
        p.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x73000000, 0x99000000}));   // see-through: the picture shows behind the cards
        p.setPadding(0, dp(8), 0, dp(12));
        p.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> bottomBar.setTranslationY(t - b));   // the buttons ride on top of it
        // One shade from the buttons down: the bar's fade ends where the strip's begins (no darker band between them)
        barShade(true);
        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(Color.WHITE);
        head.setTextSize(15);
        head.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        head.setPadding(dp(24), 0, dp(24), dp(6));
        head.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        View bar = Popup.head(this, head, this::closePanel);
        bar.setPadding(dp(20), 0, dp(24), 0);
        p.addView(bar);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setPadding(dp(20), dp(6), dp(20), dp(4));
        int w = dp(posters ? 92 : 128), h = dp(posters ? 138 : 72);
        View[] start = {null};
        int[] built = {0};
        java.util.function.IntConsumer[] grow = new java.util.function.IntConsumer[1];
        // The cards are built a batch at a time: the next batch is added when the remote gets near the last one (a long list stays light)
        grow[0] = to -> {
            for (int i = built[0]; i < to; i++) {
                final int at = i;
                String[] it = item.apply(i);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                FrameLayout art = new FrameLayout(this);
                art.setBackground(Home.rounded(0xFF26262D, dp(10)));
                art.setClipToOutline(true);
                ImageView img = new ImageView(this);
                img.setScaleType(kind == 0 ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
                if (kind == 0) img.setPadding(dp(14), dp(10), dp(14), dp(10));
                art.addView(img, new FrameLayout.LayoutParams(-1, -1));
                if (it[1] != null && it[1].startsWith("http")) loadStill(img, it[1], w);
                card.addView(art, new LinearLayout.LayoutParams(w, h));
                TextView name = new TextView(this);
                name.setText(it[0]);
                name.setTextColor(i == current ? Home.ACCENT : Color.WHITE);
                name.setTextSize(12);
                name.setSingleLine();
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setPadding(dp(2), dp(5), dp(2), 0);
                name.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);   // readable over a bright picture
                card.addView(name, new LinearLayout.LayoutParams(w, -2));
                GradientDrawable ring = Home.rounded(0, dp(10));
                ring.setStroke(dp(i == current ? 2 : 3), i == current ? Home.ACCENT : Color.WHITE);
                if (i == current) art.setForeground(ring);
                card.setFocusable(true);
                card.setFocusableInTouchMode(App.tv);
                card.setDefaultFocusHighlightEnabled(false);
                GradientDrawable white = Home.rounded(0, dp(10));
                white.setStroke(dp(3), Color.WHITE);
                card.setOnFocusChangeListener((v, has) -> {
                    art.setForeground(has ? white : at == current ? ring : null);
                    if (has) hs.smoothScrollTo(Math.max(0, v.getLeft() - hs.getWidth() / 2 + w / 2), 0);
                    if (has && at >= built[0] - 8 && built[0] < n) grow[0].accept(Math.min(n, built[0] + 60));
                });
                card.setOnClickListener(v -> { closePanel(); pick.accept(at); });
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
                cp.rightMargin = dp(10);
                row.addView(card, cp);
                if (start[0] == null || i == current) start[0] = card;
            }
            built[0] = to;
        };
        grow[0].accept(Math.min(n, Math.max(80, current + 40)));
        hs.addView(row);
        p.addView(hs);
        root.addView(p, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        panel = p;
        shelfOpen = true;
        if (start[0] != null) { View f = start[0]; f.post(() -> { hs.scrollTo(Math.max(0, f.getLeft() - hs.getWidth() / 2 + w / 2), 0); f.requestFocus(); }); }
    }

    int dp(float v) { return Home.dp(this, v); }

    /** A round, semi-transparent icon button (back, play, +/-10). */
    ImageView circle(int icon, int sizeDp, Runnable click) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        b.setColorFilter(Color.WHITE);
        int pad = dp(sizeDp / 6f);   // a big icon in a tight, faint disc
        b.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x59101014);
        bg.setStroke(Math.max(1, dp(0.75f)), 0x24FFFFFF);   // a thin bright edge: clear on a dark picture too
        b.setBackground(bg);
        b.setFocusable(false);
        b.setOnClickListener(v -> click.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return b;
    }

    /** A transport button without a disc: -10 / +10 (the icon carries the number). */
    View plain(int icon, Runnable click) {
        ImageView b = circle(icon, BUTTON_DP, click);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.OVAL);
        pressed.setColor(0x33FFFFFF);
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        b.setBackground(bg);
        return b;
    }

    void showCues(CueGroup group) {
        StringBuilder sb = new StringBuilder();
        for (Cue c : group.cues) {
            if (c.text == null) continue;
            if (sb.length() > 0) sb.append('\n');
            int at = sb.length();
            sb.append(c.text);
            // The file's own line breaks (made for narrow screens) become spaces and the width cap wraps instead; "- " lines are two speakers, kept apart
            for (int i = at; i < sb.length() - 1; i++)
                if (sb.charAt(i) == '\n' && sb.charAt(i + 1) != '-' && sb.charAt(i + 1) != '\u2013') sb.setCharAt(i, ' ');
        }
        if (sb.length() != 0) {
            boolean sinhala = sb.chars().anyMatch(c -> c >= 0x0d80 && c <= 0x0dff);
            if (sinhala != styledSinhala) styleSubtitle(sinhala);
        }
        subtitle.setText(sb);
        subtitle.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private android.graphics.Typeface sinTypeface;
    private boolean sinFontAttempted, styledSinhala;
    private int subtitleRequest;   // the newest subtitle download: an older one (or a retry of it) is dropped when you pick something else

    private void styleSubtitle(boolean sinhala) {
        if (sinhala && !sinFontAttempted) {
            sinFontAttempted = true;
            try { sinTypeface = android.graphics.Typeface.createFromAsset(getAssets(), "NotoSansSinhala-Regular.ttf"); }
            catch (RuntimeException ignored) { /* Keep the system font. */ }
        }
        styledSinhala = sinhala;
        subtitle.setTypeface(sinhala ? sinTypeface : null);
        subtitle.setTextSize((sinhala ? 20f : 22f) * Subs.size() / 100);
    }

    /** Subtitle size, background and distance from the bottom: 22 sp and 20 dp, changed by the Subtitles panel. */
    void placeSubtitle() {
        styleSubtitle(styledSinhala);
        subtitle.setBackgroundColor((Subs.background() * 255 / 100) << 24);
        subtitle.setTextColor(Subs.color());
        ((FrameLayout.LayoutParams) subtitle.getLayoutParams()).bottomMargin = dp(Math.max(0, 20 + Subs.offset()));
        subtitle.requestLayout();
    }

    /** The subtitle panel (size, position, timing), with a sample line on screen when nothing is being said right now. */
    void subtitleStyle() {
        if (subtitle.getVisibility() != View.VISIBLE) { subtitle.setText(App.t(R.string.player_subs_sample)); subtitle.setVisibility(View.VISIBLE); }
        long before = Subs.delayMs;   // kept only once Timing itself was changed (a size change must not keep "no sync needed")
        Subs.panel(this, true, () -> { placeSubtitle(); if (Subs.delayMs != before) saveTiming(); }, () -> showCues(player.getCurrentCues()));
    }

    void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setDefaultFocusHighlightEnabled(false);   // a remote key would grey out the whole picture
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        texture = new android.view.TextureView(this);
        texture.setVisibility(View.GONE);
        root.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            fit();
            if (r - l != or - ol) {
                subtitle.setMaxWidth((r - l) * 3 / 4);   // long lines wrap in two instead of running edge to edge
                debug.setMaxWidth((r - l) * 3 / 5);      // the panel never takes more than 60% of the width
            }
        });

        subtitle = new TextView(this);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setShadowLayer(6, 0, 0, Color.BLACK);
        subtitle.setPadding(dp(10), dp(4), dp(10), dp(4));
        subtitle.setVisibility(View.GONE);
        root.addView(subtitle, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        placeSubtitle();

        spinner = new Home.Spinner(this);
        root.addView(spinner, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        speedLine = new TextView(this);
        speedLine.setTextColor(0xCCFFFFFF);
        speedLine.setTextSize(13);
        speedLine.setShadowLayer(dp(3), 0, 0, Color.BLACK);
        speedLine.setTranslationY(dp(44));   // just under the ring
        speedLine.setText(R.string.web_step_play);
        root.addView(speedLine, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        notice = new TextView(this);
        notice.setTextColor(Color.WHITE);
        notice.setTextSize(18);
        notice.setBackgroundColor(0xAA000000);
        notice.setPadding(dp(14), dp(6), dp(14), dp(6));
        notice.setVisibility(View.GONE);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        np.topMargin = dp(80);
        root.addView(notice, np);

        // Swipe indicator (brightness on the left half, volume on the right half)
        gesture = new LinearLayout(this);
        gesture.setOrientation(LinearLayout.VERTICAL);
        gesture.setGravity(Gravity.CENTER_HORIZONTAL);
        gesture.setPadding(dp(16), dp(14), dp(16), dp(12));
        GradientDrawable gbg = new GradientDrawable();
        gbg.setCornerRadius(dp(18));
        gbg.setColor(0xB0000000);
        gesture.setBackground(gbg);
        gestureIcon = new ImageView(this);
        gestureIcon.setColorFilter(Color.WHITE);
        gesture.addView(gestureIcon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        // A vertical bar that fills from the bottom, like the finger's up and down
        FrameLayout track = new FrameLayout(this);
        track.setBackground(Home.rounded(0x40FFFFFF, dp(4)));
        gestureFill = new View(this);
        gestureFill.setBackground(Home.rounded(Home.ACCENT, dp(4)));
        track.addView(gestureFill, new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(8), dp(GESTURE_BAR_DP));
        gp.topMargin = dp(10);
        gesture.addView(track, gp);
        gestureText = new TextView(this);
        gestureText.setTextColor(Color.WHITE);
        gestureText.setTextSize(13);
        gestureText.setPadding(0, dp(6), 0, 0);
        gestureText.setSingleLine(true);
        gestureText.setGravity(Gravity.CENTER);
        gesture.addView(gestureText, new LinearLayout.LayoutParams(dp(48), -2));   // fixed: "100%" fits and the "%" never wraps away
        gesture.setVisibility(View.GONE);
        root.addView(gesture, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // Everything that hides after a few seconds lives in one overlay
        FrameLayout overlay = new FrameLayout(this);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), dp(8), dp(8), dp(8));
        topBar = top;
        View back = plain(R.drawable.ic_p_back, this::finish);
        top.addView(back);
        titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // A page's title carries the site name ("Game of Thrones | SiteName"): show just the title
        String shown = getIntent().getStringExtra("title");
        if (getIntent().hasExtra("pageTitle")) {
            String clean = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")), String.valueOf(getIntent().getStringExtra("site")));
            if (!clean.isEmpty()) shown = clean;
            // The show's own name when the page came from the catalog (a page title may be just the site's name)
            WebActivity pg = WebActivity.active;
            if (pg != null && pg.show != null && !pg.show.name.isEmpty() && !pg.show.name.equals("null")) shown = pg.show.name;
        }
        title.setText(shown);
        titles.addView(title);
        epLine = new TextView(this);
        epLine.setTextColor(0xCCFFFFFF);
        epLine.setTextSize(13);
        epLine.setSingleLine();
        epLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        epLine.setPadding(0, dp(2), 0, 0);
        epLine.setVisibility(View.GONE);
        titles.addView(epLine);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1);
        tlp.setMargins(dp(4), 0, dp(8), 0);
        top.addView(titles, tlp);
        topRow = new LinearLayout(this);   // Cast, audio, subtitles, settings (fitChips)
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(topRow);
        overlay.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // The way YouTube has it: the picture dims, play stands in the middle of it, the time and the buttons sit over the seek bar at the
        // bottom edge, the title and the settings are at the top (fitChips)
        overlay.setBackgroundColor(0x73000000);
        centerRow = new LinearLayout(this);
        centerRow.setGravity(Gravity.CENTER);
        centerRow.setClipChildren(false);
        rew = plain(R.drawable.ic_p_replay, () -> seekBy(-10000));
        playPause = circle(R.drawable.ic_p_play, PLAY_DP, this::toggle);
        ((GradientDrawable) playPause.getBackground()).setColor(0x66000000);
        fwd = plain(R.drawable.ic_p_forward, () -> seekBy(10000));
        overlay.addView(centerRow, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(8), 0, dp(8), dp(6));
        bottomBar = bar;
        barShade(false);
        timeRow = new LinearLayout(this);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.setClipChildren(false);
        seek = new SeekBar(this);
        seek.setFocusable(false);
        seek.setPadding(dp(8), dp(10), dp(8), dp(10));   // a finger-sized strip to grab
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Home.ACCENT));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Home.ACCENT));
        seek.setSecondaryProgressTintList(android.content.res.ColorStateList.valueOf(0x80FFFFFF));   // what is buffered ahead: plain to see
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x40FFFFFF));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) pending = p;
            }

            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }

            @Override public void onStopTrackingTouch(SeekBar s) { dragging = false; commitSeek(); }
        });
        time = new TextView(this);
        time.setTextColor(Color.WHITE);
        time.setTextSize(13);
        time.setPadding(dp(8), dp(8), dp(8), dp(8));
        time.setOnClickListener(v -> { timeLeft = !timeLeft; showControls(); });   // how much is left, or how far it is
        bar.addView(timeRow, new LinearLayout.LayoutParams(-1, -2));
        bar.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        // Icon buttons: Previous / Next episode (they go either side of play), Quality, Audio or Sub / Dub, Episodes, Servers, Subtitles, Speed, Settings (
        // boosts, from the start), Cast, Lock, Picture size, Full screen. What each is set to shows under the title. Down puts the remote on them.
        chipRow = new LinearLayout(this);
        chipRow.setGravity(Gravity.CENTER);
        chipRow.setClipChildren(false);
        chipRow.setClipToPadding(false);
        bar.setClipChildren(false);
        chipPrev = chip(R.drawable.ic_p_prev, () -> { int[] n = episodeStep(-1); if (n != null) playEpisode(n[0], n[1]); else playChannel(channelStep(-1)); });
        chipNext = chip(R.drawable.ic_p_next, () -> { int[] n = episodeStep(1); if (n != null) playEpisode(n[0], n[1]); else playChannel(channelStep(1)); });
        chipQuality = chip(R.drawable.ic_p_quality, this::pickQuality);
        chipDub = chip(R.drawable.ic_p_language, this::pickAudio);
        chipEpisodes = chip(R.drawable.ic_p_episodes, () -> {
            if (shelfOpen) { closePanel(); return; }   // pressed again: the strip closes
            if (sibs.size() > 1) channelsShelf(); else if (seriesInfo != null) episodesPanel(); else moreShelf();
        });
        chipServers = chip(R.drawable.ic_p_servers, () -> pickServer());
        chipSubs = chip(R.drawable.ic_p_subs, () -> pickTrack(player.getCurrentTracks(), C.TRACK_TYPE_TEXT, App.t(R.string.player_subtitles), true));
        chipSpeed = chip(R.drawable.ic_p_speed, this::pickSpeed);
        chipDownload = chip(R.drawable.ic_download, this::confirmDownload);
        chipMore = chip(R.drawable.ic_p_gear, this::more);
        chipCast = chip(R.drawable.ic_p_cast, () -> { if (casting != null) openRemote(); else pickTv(); });
        chipLock = chip(R.drawable.ic_p_lock_open, () -> lock(true));
        chipZoom = chip(R.drawable.ic_p_zoom, this::cycleZoom);
        chipRotate = chip(R.drawable.ic_p_fullscreen, () -> { if (App.mac) pcFullScreen(!pcFull); else setRequestedOrientation(landscape()
            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); });
        chipHome = chip(R.drawable.ic_p_home, () -> Home.goMature(this));   // a TV's way back to the 18+ tab: in the row the remote reaches
        bar.addView(chipRow, new LinearLayout.LayoutParams(-1, -2));   // a phone held upright: the buttons that find no room over the seek bar
        overlay.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        controls = overlay;
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        buildPill(root);
        tip = new TextView(this);
        tip.setTextColor(Color.WHITE);
        tip.setTextSize(14);
        tip.setSingleLine();
        tip.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable tbg = new GradientDrawable();
        tbg.setCornerRadius(dp(8));
        tbg.setColor(0xFF17171C);   // solid: it can sit over the LIVE mark
        tip.setBackground(tbg);
        tip.setVisibility(View.GONE);
        overlay.addView(tip, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));

        // Skip intro / Skip recap / Next episode: bottom right, over the picture, also while the controls are hidden
        skipBtn = new TextView(this);
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setTextSize(15);
        skipBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        skipBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        skipBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_p_next, 0, 0, 0);
        skipBtn.setCompoundDrawablePadding(dp(6));
        skipBtn.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        GradientDrawable sbg = new GradientDrawable(), sfocus = new GradientDrawable();   // the same faint dark backdrop as the play buttons, with a thin edge
        sbg.setCornerRadius(dp(22));
        sbg.setColor(0x73000000);
        sbg.setStroke(dp(1), 0x59FFFFFF);
        sfocus.setCornerRadius(dp(22));
        sfocus.setColor(0x73000000);
        sfocus.setStroke(dp(2), Color.WHITE);   // the remote is on it
        android.graphics.drawable.StateListDrawable sstates = new android.graphics.drawable.StateListDrawable();
        sstates.addState(new int[]{android.R.attr.state_focused}, sfocus);
        sstates.addState(new int[0], sbg);
        skipBtn.setBackground(sstates);
        skipBtn.setFocusable(true);
        skipBtn.setDefaultFocusHighlightEnabled(false);
        skipBtn.setVisibility(View.GONE);
        skipBtn.setOnClickListener(v -> pressSkip());
        FrameLayout.LayoutParams skp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        skp.setMargins(0, 0, dp(24), dp(150));
        root.addView(skipBtn, skp);

        tapMark = new TextView(this);
        tapMark.setTextColor(Color.WHITE);
        tapMark.setTextSize(14);
        tapMark.setGravity(Gravity.CENTER);
        tapMark.setVisibility(View.GONE);
        root.addView(tapMark, 2);   // over the picture, under the controls

        if (getIntent().getBooleanExtra("adult", false) && (!App.tv || App.mac)) {   // touch and mouse; a TV has the Home chip in the row
            adultHome = circle(R.drawable.ic_p_home, 40, () -> Home.goMature(this));
            adultHome.setFocusable(true);
            adultHome.setContentDescription(App.t(R.string.player_home));
            FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP | Gravity.END);
            hp.setMargins(0, dp(14), dp(16), 0);
            root.addView(adultHome, hp);
        }

        // The debug overlay: monospace, a panel down the whole right edge, never takes a touch (the controls under it still work)
        debug = new TextView(this);
        debug.setTypeface(android.graphics.Typeface.MONOSPACE);
        debug.setTextSize(App.tv ? 13 : 10.5f);
        debug.setTextColor(0xFFE8E8E8);
        debug.setBackgroundColor(0x99000000);
        debug.setPadding(dp(8), dp(5), dp(8), dp(5));
        debug.setClickable(false);
        debug.setFocusable(false);
        debug.setVisibility(View.GONE);
        root.addView(debug, new FrameLayout.LayoutParams(-2, -1, Gravity.END));

        if (android.os.Build.VERSION.SDK_INT >= 28) getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int l = 0, t = 0, r = 0, bt = 0;
            if (android.os.Build.VERSION.SDK_INT >= 28 && in.getDisplayCutout() != null) {
                l = in.getDisplayCutout().getSafeInsetLeft();
                t = in.getDisplayCutout().getSafeInsetTop();
                r = in.getDisplayCutout().getSafeInsetRight();
                bt = in.getDisplayCutout().getSafeInsetBottom();
            }
            cutTop = t;
            cutRight = r;
            debug.setPadding(dp(8), dp(10) + t, dp(8) + r, dp(10) + bt);   // clear of a camera cutout and the bottom edge
            if (adultHome != null) ((FrameLayout.LayoutParams) adultHome.getLayoutParams()).setMargins(l, dp(14) + t, dp(16) + r, 0);
            topBar.setPadding(dp(4) + l, dp(8) + t, dp(8) + r, dp(8));
            bottomBar.setPadding(dp(8) + l, 0, dp(8) + r, dp(6) + bt);
            return in;
        });
        root.setOnClickListener(v -> { if (panel != null) closePanel(); else if (controls.getVisibility() == View.VISIBLE) hideControls(); else showControls(); });
        root.setOnTouchListener(this::swipe);
        root.addView(buildGuard(), new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ---- swipe: up/down on the left half = brightness, on the right half = volume ----

    float downX, downY, startLevel, startScreen;
    int swipeKind;   // 0 undecided, 1 brightness, 2 volume, -1 not a vertical swipe

    /** Settings, Player: swiping up and down on the picture changes the brightness (left half) and the volume (right half). On unless turned off. */
    static boolean swipeOn() {
        return App.prefs.getBoolean("swipeControls", true);
    }

    float brightnessNow() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0) return b;
        try {
            return android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
        } catch (android.provider.Settings.SettingNotFoundException e) {
            return 0.5f;
        }
    }

    float volumeNow() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    private android.view.GestureDetector taps;

    int holding;          // 1 = 2x forward, -1 = 2x back, 0 = not held
    float heldSpeed;
    long backTo;

    final Runnable backStep = new Runnable() {
        @Override public void run() {
            if (holding != -1 || player == null) return;
            backTo = Math.max(0, backTo - 500);   // half a second back every quarter second: 2x
            player.seekTo(backTo);
            if (backTo > 0) App.main.postDelayed(this, 250);
        }
    };

    void holdStart(boolean forward) {
        holding = forward ? 1 : -1;
        hideControls();   // just the picture and the 2x label while held
        notice.setText(forward ? "2x  \u25B6\u25B6" : "\u25C0\u25C0  2x");
        notice.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(hideNotice);
        if (forward) {
            heldSpeed = player.getPlaybackParameters().speed;
            player.setPlaybackSpeed(2f);
        } else {
            backTo = player.getCurrentPosition();
            App.main.post(backStep);
        }
    }

    void holdEnd() {
        if (holding == 1) player.setPlaybackSpeed(heldSpeed);
        App.main.removeCallbacks(backStep);
        holding = 0;
        notice.setVisibility(View.GONE);
    }

    TextView tapMark;
    int tapSum;
    final Runnable tapDone = () -> { tapSum = 0; tapMark.setVisibility(View.GONE); };

    /** Two taps on a side: 10 s on that side's way, counted up with every further pair, and a mark there that says so. */
    void tapSeek(View v, boolean forward) {
        boolean shown = controls.getVisibility() == View.VISIBLE;
        if (tapSum > 0 != forward) tapSum = 0;
        tapSum += forward ? 10 : -10;
        seekBy(forward ? 10000 : -10000);
        notice.setVisibility(View.GONE);
        if (!shown) hideControls();
        tapMark.setText((forward ? "\u25B6\u25B6\u25B6" : "\u25C0\u25C0\u25C0") + "\n" + App.t(R.string.player_tap_seek, Math.abs(tapSum)));
        GradientDrawable half = new GradientDrawable();
        half.setColor(0x38FFFFFF);
        float r = v.getHeight();
        half.setCornerRadii(forward ? new float[]{r, r, 0, 0, 0, 0, r, r} : new float[]{0, 0, r, r, r, r, 0, 0});
        tapMark.setBackground(half);
        tapMark.setLayoutParams(new FrameLayout.LayoutParams(Math.round(v.getWidth() * 0.34f), -1, forward ? Gravity.RIGHT : Gravity.LEFT));
        tapMark.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(tapDone);
        App.main.postDelayed(tapDone, 750);
    }

    // ---- the lock: the controls go, and touches do nothing until it is opened ----

    boolean locked;
    FrameLayout guard;     // over everything while locked
    View unlock;
    final Runnable hideUnlock = () -> unlock.setVisibility(View.GONE);

    void lock(boolean on) {
        if (on == locked) return;
        locked = on;
        if (on) {
            if (panel != null) closePanel();
            hideControls();
            guard.setVisibility(View.VISIBLE);
            guard.bringToFront();
            showUnlock();
        } else {
            guard.setVisibility(View.GONE);
            App.main.removeCallbacks(hideUnlock);
        }
        // it stays the way it is held, too; then back to the way the phone is set
        if (!App.mac) setRequestedOrientation(on ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        if (!on) showControls();
    }

    void showUnlock() {
        unlock.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(hideUnlock);
        App.main.postDelayed(hideUnlock, 3000);
    }

    View buildGuard() {
        guard = new FrameLayout(this);
        guard.setVisibility(View.GONE);
        guard.setOnTouchListener((v, e) -> { if (e.getActionMasked() == MotionEvent.ACTION_DOWN) showUnlock(); return true; });
        LinearLayout pill = new LinearLayout(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(18), dp(11), dp(22), dp(11));
        pill.setBackground(Home.rounded(0xE6F5F5F7, dp(26)));
        ImageView i = new ImageView(this);
        i.setImageResource(R.drawable.ic_p_lock);
        i.setColorFilter(Home.BG);
        pill.addView(i, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = new TextView(this);
        t.setText(App.t(R.string.player_unlock));
        t.setTextColor(Home.BG);
        t.setTextSize(15);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setPadding(dp(10), 0, 0, 0);
        pill.addView(t);
        pill.setContentDescription(t.getText());
        pill.setOnClickListener(v -> lock(false));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(56);
        guard.addView(pill, lp);
        unlock = pill;
        return guard;
    }

    @Override public void onBackPressed() {
        if (locked) showUnlock(); else super.onBackPressed();   // in a pocket or a child's hands, Back is pressed as easily as anything
    }

    /**
     * Where Android's own swipes begin: Back at the sides, notifications at the top, Home and the apps at the bottom. The phone says
     * how wide those strips are (Android 10 and later); they are never taken to be narrower than a finger.
     */
    boolean systemSwipe(View v, float x, float y) {
        int l = dp(36), t = dp(44), r = dp(36), b = dp(52);
        android.view.WindowInsets in = v.getRootWindowInsets();
        if (in != null && android.os.Build.VERSION.SDK_INT >= 29) {
            android.graphics.Insets g = in.getSystemGestureInsets(), m = in.getMandatorySystemGestureInsets();
            l = Math.max(l, g.left + dp(8));
            r = Math.max(r, g.right + dp(8));
            t = Math.max(t, Math.max(g.top, m.top) + dp(8));
            b = Math.max(b, Math.max(g.bottom, m.bottom) + dp(8));
        }
        return x < l || x > v.getWidth() - r || y < t || y > v.getHeight() - b;
    }

    boolean swipe(View v, MotionEvent ev) {
        if (holding == 0 && pinched(v, ev)) return true;
        if (taps == null) taps = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            // Hold: the right half plays at 2x, the left half goes back at 2x, until you let go
            @Override public void onLongPress(MotionEvent e) {
                if (swipeKind != 0 || player == null || player.isCurrentMediaItemLive()) return;
                MotionEvent c = MotionEvent.obtain(e);   // not a tap any more: the controls stay as they are
                c.setAction(MotionEvent.ACTION_CANCEL);
                v.onTouchEvent(c);
                c.recycle();
                holdStart(e.getX() > v.getWidth() / 2f);
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                float third = v.getWidth() / 3f;
                if (player == null) return true;
                if (player.isCurrentMediaItemLive() || e.getX() >= third && e.getX() <= 2 * third) toggle();
                else tapSeek(v, e.getX() > 2 * third);
                return true;
            }
        });
        taps.onTouchEvent(ev);
        if (holding != 0) {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) holdEnd();
            return true;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swipeKind = 0;
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (swipeKind < 0) return false;
                float dx = ev.getX() - downX, dy = ev.getY() - downY;
                if (swipeKind == 0) {
                    float slop = dp(14);
                    if (Math.abs(dx) > slop && Math.abs(dx) * 1.5f > Math.abs(dy)) { swipeKind = -1; return false; }   // sideways or slanting: not meant for these
                    if (Math.abs(dy) < slop) return false;
                    if (!swipeOn() || systemSwipe(v, downX, downY)) { swipeKind = -1; return false; }
                    swipeKind = downX < v.getWidth() / 2f ? 1 : 2;
                    startLevel = swipeKind == 1 ? brightnessNow() : volumeNow();
                    startScreen = getWindow().getAttributes().screenBrightness;
                    downY = ev.getY();   // from here: no jump by the distance it took to tell
                    MotionEvent c = MotionEvent.obtain(ev);   // the view saw a press: end it so it does not count as a tap
                    c.setAction(MotionEvent.ACTION_CANCEL);
                    v.onTouchEvent(c);
                    c.recycle();
                }
                dy = ev.getY() - downY;
                float level = Math.max(swipeKind == 1 ? 0.02f : 0f, Math.min(1f, startLevel - dy / (v.getHeight() * 0.7f)));
                if (swipeKind == 1) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = level;
                    getWindow().setAttributes(lp);
                } else {
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(level * am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0);
                }
                gestureIcon.setImageResource(swipeKind == 1 ? R.drawable.ic_p_sun : R.drawable.ic_p_volume);
                gestureFill.getLayoutParams().height = Math.round(level * dp(GESTURE_BAR_DP));
                gestureFill.requestLayout();
                gestureText.setText(Math.round(level * 100) + "%");
                FrameLayout.LayoutParams gl = (FrameLayout.LayoutParams) gesture.getLayoutParams();
                gl.gravity = (swipeKind == 1 ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
                gl.setMargins(dp(48), 0, dp(48), 0);
                gesture.setLayoutParams(gl);
                gesture.setVisibility(View.VISIBLE);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean was = swipeKind > 0;
                if (was && ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {   // the system took the finger for a swipe of its own: as it was
                    if (swipeKind == 1) {
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.screenBrightness = startScreen;
                        getWindow().setAttributes(lp);
                    } else {
                        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(startLevel * am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0);
                    }
                }
                swipeKind = 0;
                if (was) App.main.postDelayed(() -> gesture.setVisibility(View.GONE), 600);
                return was;
            }
            default:
                return swipeKind > 0;
        }
    }

    /** A round icon button. Its name shows on a long press (phone) and is read out by TalkBack. */
    LinearLayout chip(int icon, Runnable action) {
        LinearLayout t = new LinearLayout(this);
        t.setGravity(Gravity.CENTER);
        ImageView img = new ImageView(this);
        img.setImageResource(icon);
        img.setColorFilter(Color.WHITE);
        t.addView(img, new LinearLayout.LayoutParams(dp(24), dp(24)));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused = new GradientDrawable(), pressed = new GradientDrawable();
        focused.setShape(GradientDrawable.OVAL);
        pressed.setShape(GradientDrawable.OVAL);
        focused.setColor(0x40FFFFFF);   // the remote's place: the app's white ring
        focused.setStroke(dp(2), Color.WHITE);
        pressed.setColor(0x33FFFFFF);
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(false);
        t.setOnClickListener(v -> { showControls(); action.run(); });
        t.setOnFocusChangeListener((v, has) -> { if (has) showTip(v); else if (!inRow()) tip.setVisibility(View.GONE); });
        chips.add(t);
        return t;
    }

    /** A white rounded badge with the letters cut out of it, the size of the HD and CC icons (20 x 16 dp in a 24 dp box): "SUB", "ENG". */
    android.graphics.drawable.Drawable badge(String text) {
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));   // three letters fit HD's width
        p.setTextSize(dp(9));
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        int h = dp(24), w = Math.max(dp(20), (int) Math.ceil(p.measureText(text)) + dp(4));
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        p.setColor(Color.WHITE);
        c.drawRoundRect(0, dp(4), w, dp(20), dp(2), dp(2), p);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2, p);
        return new android.graphics.drawable.BitmapDrawable(getResources(), b);
    }

    /** Show or hide a button and give it its name (long press, TalkBack). What it is set to shows in the line under the title. */
    void show(LinearLayout t, boolean visible, String label) {
        t.setVisibility(visible ? View.VISIBLE : View.GONE);
        t.setContentDescription(label);
        t.setTooltipText(label);
        if (t == tipFor && tip.getVisibility() == View.VISIBLE) showTip(t);   // the state changed under the remote (subtitles off): the label above follows
    }

    static void show(TextView t, boolean visible, String text) {
        t.setVisibility(visible ? View.VISIBLE : View.GONE);
        t.setText(text);
    }

    /** "German", "English 5.1", "English · Commentary": the language first; a stream's own name only when it says more ("stream_4" doesn't). */
    static String labelOf(androidx.media3.common.Format f, int numbered, int n) {
        String lang = f.language != null && !f.language.equals("und") ? new Locale(f.language).getDisplayLanguage() : null;
        String label = f.label == null || f.label.matches("(?i)(stream|audio|track|subtitles?|text)[ _-]?\\d*") ? null : f.label;
        // an audio track named "English, German, Japanese" names its source, not the track: its language (a subtitle's "Chinese, Simplified" stays)
        if (label != null && lang != null && numbered == R.string.player_audio_n && label.contains(",")) label = null;
        String name = lang == null ? (label != null ? label : App.t(numbered, n))
            : label == null || label.toLowerCase(Locale.ROOT).contains(lang.toLowerCase(Locale.ROOT)) ? (label != null ? label : lang) : lang + " \u00B7 " + label;
        return f.channelCount > 2 ? name + " " + (f.channelCount == 6 ? "5.1" : f.channelCount == 8 ? "7.1" : f.channelCount + "ch") : name;
    }

    /** "1080p" for 1080, "4K" for 2160 and up, "" when unknown. */
    static String heightLabel(int h) {
        return h <= 0 ? "" : h >= 2160 ? "4K" : h + "p";
    }

    // ---- defaults: the tallest picture Auto plays, and the audio language ----

    static final int[] QUALITY_CAPS = {0, 2160, 1440, 1080, 720, 480};   // Settings, Highest quality; 0 = this device decides
    static final String ORIGINAL = "orig";                                 // audioLang: the stream's own default track

    /**
     * What this device plays smoothly: its screen's height, and no more than 1080p with under 3 GB of memory or a player heap under
     * 256 MB (a 2.4 GB TV dropped frames at 4K), 720p under 1.5 GB or with a heap under 128 MB (an 80 MB one skipped frames at 1080p).
     */
    static int autoMaxHeight(Context c) {
        int screen = 0;
        try {
            for (android.view.Display.Mode m : c.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(android.view.Display.DEFAULT_DISPLAY).getSupportedModes())
                screen = Math.max(screen, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
        } catch (RuntimeException ignored) { }
        android.app.ActivityManager am = c.getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long mb = mi.totalMem >> 20;
        int memory = am.isLowRamDevice() || mb < 1536 || am.getMemoryClass() < 128 ? 720 : mb < 3072 || am.getMemoryClass() < 256 ? 1080 : Integer.MAX_VALUE;
        return Math.min(screen > 0 ? screen : 1080, memory);
    }

    static int maxHeight(Context c) {
        int set = App.prefs.getInt("maxQuality", 0);
        return set > 0 ? set : autoMaxHeight(c);
    }

    static String[] audioLanguages() {
        String set = App.prefs.getString("audioLang", ""), device = Locale.getDefault().getLanguage();
        return set.equals(ORIGINAL) ? new String[0] : set.isEmpty() || set.equals(device) ? new String[]{device} : new String[]{set, device};
    }

    /** The audio language you chose yourself, as two letters; "" for automatic and for the original. */
    static String setLanguage() {
        String set = App.prefs.getString("audioLang", "");
        return set.equals(ORIGINAL) ? "" : Lang.code(set);
    }

    /** A site's audio choice ("Hindi", "हिन्दी", "Hindi Dub") is the language set in Settings (Auto: the device's). */
    static boolean preferredLanguage(String label, boolean anime) {
        String set = App.prefs.getString("audioLang", "");
        return !set.equals(ORIGINAL) && Lang.names(label, set.isEmpty() ? Lang.code(Locale.getDefault().getLanguage()) : set, anime && !set.isEmpty());
    }

    /** "1080p60": the height and, when the frame rate is known, the rate rounded (23.976 is 24, 59.94 is 60). */
    static String qualityLabel(int h, float fps) {
        String base = heightLabel(h);
        return base.isEmpty() || fps <= 0 ? base : base + Math.round(fps);
    }

    // The stream's frame rate, read off the frames' own timestamps: the shortest gap between two frames in a row. A slow decoder that
    // drops frames makes the gaps longer, never shorter, so the shortest gap is still the true frame duration.
    volatile float measuredFps;

    // The debug overlay (More, Debug overlay): PlayerStats keeps the numbers, the text refreshes once a second while it is on
    final PlayerStats stats = new PlayerStats();
    TextView debug;
    boolean debugOn;
    final long createdAt = SystemClock.elapsedRealtime();
    long readyAt;   // the first time the video was ready to play, for "opened in"
    final Runnable debugTick = new Runnable() {
        @Override public void run() {
            if (!debugOn || player == null || isFinishing() || offScreen) return;
            debug.setText(stats.text(player, PlayerActivity.this));
            App.main.postDelayed(this, 1000);
        }
    };

    void setDebug(boolean on) {
        debugOn = on;
        App.prefs.edit().putBoolean("playerDebug", on).apply();
        debug.setVisibility(on && !inPip ? View.VISIBLE : View.GONE);
        App.main.removeCallbacks(debugTick);
        if (on) debugTick.run();
    }
    private long fpsLastUs = -1, fpsMinGapUs = Long.MAX_VALUE;
    private int fpsFrames;
    static final float[] RATES = {23.976f, 24, 25, 29.97f, 30, 48, 50, 59.94f, 60, 100, 119.88f, 120};
    final androidx.media3.exoplayer.video.VideoFrameMetadataListener fpsMeter = (ptsUs, releaseNs, format, media) -> {
        long gap = ptsUs - fpsLastUs;
        fpsLastUs = ptsUs;
        if (gap > 4000 && gap < 200000) fpsMinGapUs = Math.min(fpsMinGapUs, gap);   // 5 to 250 frames a second; seeks and splices give odd gaps
        if (++fpsFrames < 40 || fpsMinGapUs == Long.MAX_VALUE) return;
        float fps = 1_000_000f / fpsMinGapUs, best = fps;
        for (float r : RATES) if (Math.abs(r - fps) / r < 0.03f) best = r;   // snap to a standard rate
        measuredFps = Math.max(measuredFps, best);   // a decoder that falls behind only ever reads low: keep the highest reading for this quality
        fpsMinGapUs = Long.MAX_VALUE;
        fpsFrames = 0;
    };

    // What each button shows right now: the actual quality, audio, subtitles, speed, zoom, server and episode
    void refreshChips() {
        if (player == null) return;
        Tracks t = player.getCurrentTracks();
        WebActivity page = WebActivity.active;
        String cur = "";
        if (page != null) for (String[] v : page.servers.values()) if (!v[1].isEmpty()) cur = v[0];
        show(chipServers, page != null && !page.servers.isEmpty(), cur.isEmpty() ? App.t(R.string.player_servers) : App.t(R.string.player_servers_now, cur));
        int video = 0, audio = 0, text = 0;
        String audioNow = "", textNow = null;
        for (Tracks.Group g : t.getGroups()) {
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                if (g.getType() == C.TRACK_TYPE_VIDEO) video++;
                else if (g.getType() == C.TRACK_TYPE_AUDIO) { audio++; if (g.isTrackSelected(i)) audioNow = labelOf(g.getTrackFormat(i), R.string.player_audio_n, audio); }
                else if (g.getType() == C.TRACK_TYPE_TEXT) { text++; if (g.isTrackSelected(i)) textNow = labelOf(g.getTrackFormat(i), R.string.player_subs_n, text); }
            }
        }
        boolean manual = false;
        for (TrackSelectionOverride o : player.getTrackSelectionParameters().overrides.values()) if (o.getType() == C.TRACK_TYPE_VIDEO) manual = true;
        androidx.media3.common.Format vf = player.getVideoFormat();
        float rate = vf != null && vf.frameRate > 0 ? vf.frameRate : measuredFps;
        String h = vf == null ? "" : qualityLabel(vf.height, rate);
        String pq = "";
        if (page != null) for (String[] v : page.qualities.values()) if (!v[1].isEmpty()) pq = v[0];
        if (video <= 1 && page != null && !page.qualities.isEmpty()) {
            // The page's own quality list
            show(chipQuality, true, App.t(R.string.player_quality_now, pq.isEmpty() ? (h.isEmpty() ? App.t(R.string.player_auto) : h) : pq));
        } else show(chipQuality, video > 1, App.t(R.string.player_quality_now, manual ? h : h.isEmpty() ? App.t(R.string.player_auto) : App.t(R.string.player_auto_quality, h)));
        // One language button, its badge says what plays: SUB / DUB on anime, ENG / HIN on the rest. Anime, or a stream with one
        // audio track: the page's own list. A stream with its own tracks ("English, German, Japanese" in one): each track, then
        // the page's other languages
        audioFromPage = subDub().size() >= 2 && (animePage() || audio < 2);
        String sd = audioFromPage ? subDubNow() : audioNow;
        // one track and no list: the button is still there, other servers and sites may have your language
        boolean langs = audioFromPage || audio > 1 || audio == 1 && canHunt();
        if (audio == 1 && !audioFromPage && t.getGroups().size() > 0 && !says(t)) sd = "";   // "Audio 1" says nothing
        boolean subsOn = textNow != null;
        String off = App.t(R.string.player_off);
        show(chipSubs, text > 0 || canSearchSubs(), App.t(R.string.player_subs_now, subsOn ? textNow : off));
        float sp = player.getPlaybackParameters().speed;
        show(chipSpeed, !player.isCurrentMediaItemLive(), App.t(R.string.player_speed_now, speedLabel(sp)));
        show(chipDownload, canDownload(), App.t(R.string.player_download));
        show(chipMore, true, App.t(R.string.player_more));
        int[] next = episodeStep(1), prev = episodeStep(-1);
        Iptv.Channel up = channelStep(1), dn = channelStep(-1);   // a live channel: the same three buttons move through its category
        show(chipPrev, prev != null || dn != null, prev != null ? App.t(R.string.player_prev_episode, prev[0], prev[1]) : dn != null ? dn.name : "");
        boolean movie = seriesInfo == null && !getIntent().hasExtra("mime");   // a movie: the same button offers other movies
        show(chipEpisodes, seriesInfo != null || up != null || movie, App.t(up != null ? R.string.player_channels : movie ? R.string.player_more_watch : R.string.player_episodes));
        show(chipNext, next != null || up != null, next != null ? App.t(R.string.player_next_episode, next[0], next[1]) : up != null ? up.name : "");
        show(chipDub, langs, sd.isEmpty() ? App.t(R.string.home_audio_language) : App.t(audioFromPage && animePage() ? R.string.player_sub_dub : R.string.player_audio_now, sd));
        if (langs && !sd.equals(chipDub.getTag())) {   // its icon says which: SUB or DUB, ENG or HIN (the first letters)
            chipDub.setTag(sd);
            ImageView img = (ImageView) chipDub.getChildAt(0);
            android.graphics.drawable.Drawable d = sd.isEmpty() && !audioFromPage ? getDrawable(R.drawable.ic_p_language) : badge(sd.isEmpty() ? "SUB" : sd.substring(0, Math.min(3, sd.length())).toUpperCase(Locale.ROOT));
            img.setImageDrawable(d);
            img.getLayoutParams().width = sd.isEmpty() && !audioFromPage ? dp(24) : d.getIntrinsicWidth();
            img.requestLayout();
        }
        show(chipCast, !App.tv && (casting != null || Cast.any()), casting != null ? App.t(R.string.cast_playing_on, casting) : App.t(R.string.cast_to_tv));
        // Under the title: the episode, then what is picked (quality, audio, Sub / Dub, subtitles, server)
        List<String> info = new ArrayList<>();
        if (!epText.isEmpty()) info.add(epText);
        String q = !pq.isEmpty() ? pq : h;
        if (!q.isEmpty()) info.add(q);
        if (langs && !sd.isEmpty()) info.add(sd);   // only when there is a choice ("Audio 1" says nothing)
        if (subsOn) info.add("CC " + textNow);
        if (!cur.isEmpty()) info.add(cur);
        if (sp != 1f) info.add(speedLabel(sp));
        epLine.setText(String.join("  \u00B7  ", info));
        epLine.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        boolean full = App.mac ? pcFull : landscape();
        ((ImageView) chipRotate.getChildAt(0)).setImageResource(full ? R.drawable.ic_p_fullscreen_exit : R.drawable.ic_p_fullscreen);
        show(chipRotate, !App.tv || PC_CAN_FULL, App.t(!full ? R.string.player_full_screen : App.mac ? R.string.player_exit_full_screen : R.string.player_portrait));
        show(chipLock, !App.tv, App.t(R.string.player_lock));
        show(chipZoom, true, App.t(R.string.player_zoom_now, zoomName(zoom)));
        show(chipHome, App.tv && !App.mac && getIntent().getBooleanExtra("adult", false), App.t(R.string.player_home));
        downloadInMore = !App.tv && chipDownload.getVisibility() == View.VISIBLE;
        if (downloadInMore) chipDownload.setVisibility(View.GONE);
        fitChips();
    }

    static final int PLAY_DP = 64, BUTTON_DP = 44;

    /** `shelf`: a strip of cards goes on below the bar, in the shade the bar ends with. */
    void barShade(boolean shelf) {
        bottomBar.setBackground(shelf ? new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0x73000000}) : null);
    }

    /**
     * What goes where. Play in the middle of the picture, between the previous and next episode (a film: -10 s and +10 s). At the top, next
     * to the title: Cast, audio, subtitles, settings. Over the seek bar: the time, and on the right the rest, with Lock, Picture size and
     * Full screen last; a phone held upright has those three there and the others under the seek bar. A TV has all of them in the one row
     * the remote walks along. Rebuilt only when what is shown changes, so the remote keeps its place.
     */
    void fitChips() {
        boolean wide = landscape(), remote = App.tv && !App.mac;
        StringBuilder key = new StringBuilder(wide ? "L" : "P");
        for (LinearLayout c : chips) key.append(c.getVisibility() == View.VISIBLE ? '1' : '0');
        if (key.toString().equals(chipLayoutKey)) return;
        chipLayoutKey = key.toString();
        View had = getCurrentFocus();
        for (LinearLayout l : new LinearLayout[]{topRow, timeRow, chipRow, centerRow}) l.removeAllViews();

        boolean steps = !remote && (chipPrev.getVisibility() == View.VISIBLE || chipNext.getVisibility() == View.VISIBLE);
        int side = dp(wide ? 52 : 48), gap = dp(wide ? 44 : 26);
        centerRow.addView(steps ? place(chipPrev) : rew, new LinearLayout.LayoutParams(side, side));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(PLAY_DP), dp(PLAY_DP));
        pl.setMargins(gap, 0, gap, 0);
        centerRow.addView(playPause, pl);
        centerRow.addView(steps ? place(chipNext) : fwd, new LinearLayout.LayoutParams(side, side));

        List<LinearLayout> top = remote ? new ArrayList<>() : java.util.Arrays.asList(chipCast, chipDub, chipSubs, chipMore), last = java.util.Arrays.asList(chipLock, chipZoom, chipRotate), tools = new ArrayList<>(), under = new ArrayList<>();
        for (LinearLayout c : top) if (c.getVisibility() == View.VISIBLE) topRow.addView(c, new LinearLayout.LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)));
        for (LinearLayout c : chips) {
            if (c.getVisibility() != View.VISIBLE || top.contains(c) || steps && (c == chipPrev || c == chipNext)) continue;
            (wide || last.contains(c) ? tools : under).add(c);
        }
        timeRow.addView(time);
        timeRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        int room = getResources().getDisplayMetrics().widthPixels - bottomBar.getPaddingLeft() - bottomBar.getPaddingRight() - dp(140);
        int size = tools.isEmpty() ? dp(BUTTON_DP) : Math.min(dp(BUTTON_DP), room / tools.size());
        for (LinearLayout c : tools) timeRow.addView(c, new LinearLayout.LayoutParams(size, dp(BUTTON_DP)));
        for (LinearLayout c : under) chipRow.addView(c, new LinearLayout.LayoutParams(0, dp(BUTTON_DP), 1));
        chipRow.setVisibility(under.isEmpty() ? View.GONE : View.VISIBLE);
        if (had != null && chips.contains(had)) had.requestFocus();
    }

    /** The button, or an empty place of its size where only the other one of the two shows: play stays in the middle. */
    private View place(LinearLayout chip) {
        return chip.getVisibility() == View.VISIBLE ? chip : new View(this);
    }

    /** The focused button's name in a small label just above it (a remote has no long press for the tooltip). */
    void showTip(View v) {
        CharSequence name = v.getContentDescription();
        if (name == null || name.length() == 0) { tip.setVisibility(View.GONE); return; }
        tipFor = v;
        tip.setText(name);
        tip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] at = new int[2], base = new int[2];
        v.getLocationInWindow(at);
        controls.getLocationInWindow(base);
        int w = tip.getMeasuredWidth(), x = at[0] - base[0] + v.getWidth() / 2 - w / 2;
        tip.setTranslationX(Math.max(dp(8), Math.min(controls.getWidth() - w - dp(8), x)));
        tip.setTranslationY(at[1] - base[1] - tip.getMeasuredHeight() - dp(6));
        tip.setVisibility(View.VISIBLE);
    }

    // Put the remote on the action row (on) or give it back to play/seek (off)
    void rowFocus(boolean on) {
        LinearLayout first = null;
        for (LinearLayout c : chips) {
            c.setFocusableInTouchMode(on);   // the emulator/phone may be in touch mode; focus must still work
            c.setFocusable(on);
            if (on && first == null && c.getVisibility() == View.VISIBLE) first = c;
        }
        if (on) { showControls(); if (first != null) first.requestFocus(); }
    }

    boolean inRow() {
        View f = getCurrentFocus();
        return controls.getVisibility() == View.VISIBLE && f != null && chips.contains(f);
    }

    // The stream's own requests go through WARP like the page's did (and straight out for LAN or a site on the bypass list)
    void routeThroughWarp() {
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                return Collections.singletonList(Warp.proxyFor(uri.getHost()));
            }

            @Override public void connectFailed(URI uri, SocketAddress a, IOException e) { }
        });
    }

    /** What the player downloads, with a video piece that came as a picture (Unpng) turned back into the stream; anything else passes as it is. */
    static final class Unwrapped implements DataSource {
        final DataSource up;
        byte[] buf = new byte[0];   // the answer's first bytes, or the whole unpacked piece
        int pos;
        boolean whole;

        Unwrapped(DataSource up) { this.up = up; }

        @Override public long open(androidx.media3.datasource.DataSpec spec) throws IOException {
            long length = up.open(spec);
            byte[] head = new byte[Unpng.SIG.length];
            int got = 0;
            for (int r; got < head.length && (r = up.read(head, got, head.length - got)) > 0; ) got += r;
            pos = 0;
            whole = false;
            buf = java.util.Arrays.copyOf(head, got);
            if (got == head.length && new String(head, java.nio.charset.StandardCharsets.ISO_8859_1).startsWith("#EXTM3U")) {   // a playlist: what it says of its sound (Probe.honest)
                java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream(1 << 14);
                text.write(head, 0, got);
                byte[] part = new byte[1 << 14];
                for (int r; text.size() < Probe.PLAYLIST_MAX && (r = up.read(part, 0, part.length)) > 0; ) text.write(part, 0, r);
                buf = text.toByteArray();
                if (buf.length >= Probe.PLAYLIST_MAX) return length;   // a giant one goes on as it comes
                buf = Probe.honest(new String(buf, java.nio.charset.StandardCharsets.UTF_8)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                whole = true;
                return buf.length;
            }
            if (!Unpng.png(head, got)) return length;
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream(1 << 21);
            all.write(head, 0, got);
            byte[] chunk = new byte[1 << 16];
            for (int r; all.size() < Unpng.MAX && (r = up.read(chunk, 0, chunk.length)) > 0; ) all.write(chunk, 0, r);
            byte[] stream = Unpng.unwrap(all.toByteArray());
            buf = stream != null ? stream : all.toByteArray();   // a real picture stays what it was
            whole = true;
            return buf.length;
        }

        @Override public int read(byte[] to, int offset, int length) throws IOException {
            if (pos < buf.length) {
                int n = Math.min(length, buf.length - pos);
                System.arraycopy(buf, pos, to, offset, n);
                pos += n;
                return n;
            }
            return whole ? C.RESULT_END_OF_INPUT : up.read(to, offset, length);
        }

        @Override public void addTransferListener(androidx.media3.datasource.TransferListener l) { up.addTransferListener(l); }
        @Override public android.net.Uri getUri() { return up.getUri(); }
        @Override public Map<String, List<String>> getResponseHeaders() { return up.getResponseHeaders(); }
        @Override public void close() throws IOException { buf = new byte[0]; up.close(); }
    }

    static final int RESULT_FAILED = RESULT_FIRST_USER;   // the player gave up on the stream (Back is RESULT_CANCELED)
    static final int RESULT_SITE = RESULT_FIRST_USER + 1;   // the user turned AnantPlayer off here: the page's player carries on ("at" = ms)

    boolean cached;   // this video's pieces are kept on disk (StreamCache)

    /** What to send with every request for the stream, from the intent: names the server cannot be sent are left out. */
    void readHeaders() {
        Map<String, String> headers = new HashMap<>();
        String ua = Net.UA;
        try {
            JSONObject h = new JSONObject(getIntent().getStringExtra("headers"));
            for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) {
                String k = it.next(), v = h.getString(k);
                try { okhttp3.Headers.of(k, v); } catch (IllegalArgumentException e) { continue; }   // OkHttp refuses line breaks and other odd characters
                if (k.equalsIgnoreCase("User-Agent")) ua = v; else headers.put(k, v);
            }
        } catch (Exception ignored) { }
        streamUa = ua;
        streamHeaders = headers;
    }

    /** The stream in the intent as ExoPlayer takes it: its type and its page's subtitle files. */
    /** The address to open for the whole film: a playlist of our own where the picture and the sound come apart. */
    String whole(String url) {
        ArrayList<String> audio = getIntent().getStringArrayListExtra("audio");
        return audio == null || audio.isEmpty() ? url : Probe.joined(url, audio);
    }

    MediaItem.Builder describe(String url) {
        // IPTV passes its own media type ("" = let ExoPlayer read it off the URL); pages hand over HLS, DASH or a live FLV
        // A plain file the page's <video> played (WebM, MKV, an address with no extension): no type, ExoPlayer reads the container itself
        String mime = getIntent().hasExtra("mime") ? getIntent().getStringExtra("mime") : getIntent().getBooleanExtra("dash", false) ? MimeTypes.APPLICATION_MPD
            : Sniffer.path(url).endsWith(".flv") ? MimeTypes.VIDEO_FLV : Sniffer.path(url).endsWith(".mp4") ? MimeTypes.VIDEO_MP4
            : getIntent().getBooleanExtra("progressive", false) ? "" : MimeTypes.APPLICATION_M3U8;
        MediaItem.Builder item = mediaItem = new MediaItem.Builder().setUri(whole(url));
        if (!mime.isEmpty()) item.setMimeType(mime);
        List<MediaItem.SubtitleConfiguration> subs = subList = new ArrayList<>();
        List<String> found = getIntent().getStringArrayListExtra("subs");
        org.json.JSONObject labels;   // what the page called them ("English"), for the files read off the page
        try { labels = new org.json.JSONObject(String.valueOf(getIntent().getStringExtra("subLabels"))); } catch (org.json.JSONException e) { labels = new org.json.JSONObject(); }
        for (int i = 0; found != null && i < found.size(); i++) {
            String s = found.get(i), label = labels.optString(s);
            String lang = SubFetch.fileLanguage(s);
            if (lang == null && !label.isEmpty()) lang = SubFetch.fileLanguage("/" + label.replaceAll("[^A-Za-z]+", "-") + ".vtt");   // "English", "en"
            subs.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                .setMimeType(Sniffer.path(s).endsWith(".srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_VTT)
                .setLanguage(lang)   // so the Auto subtitles language finds the site's own file
                .setLabel(label.isEmpty() ? App.t(R.string.player_subs_file, i + 1, fileName(s)) : label).build());
        }
        return item.setSubtitleConfigurations(subs);
    }

    void startPlayer(String url) {
        Log.i(TAG, "stream " + url + " headers " + getIntent().getStringExtra("headers"));
        readHeaders();
        streamUrl = url;
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory http = new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory((okhttp3.Call.Factory) Net.http)
            .setTransferListener(new androidx.media3.datasource.TransferListener() {   // counts the bytes for the speed under the spinner
                @Override public void onTransferInitializing(DataSource src, androidx.media3.datasource.DataSpec spec, boolean net) { }
                @Override public void onTransferStart(DataSource src, androidx.media3.datasource.DataSpec spec, boolean net) { }
                @Override public void onBytesTransferred(DataSource src, androidx.media3.datasource.DataSpec spec, boolean net, int n) { netBytes.addAndGet(n); }
                @Override public void onTransferEnd(DataSource src, androidx.media3.datasource.DataSpec spec, boolean net) { }
            });
        // The page's headers as they are now (they change when the film moves to another site), and the WebView's cookie for each
        // request's own host, never one site's session sent to another
        DataSource.Factory web = new ResolvingDataSource.Factory(http, spec -> {
            Map<String, String> h = new HashMap<>(streamHeaders);
            h.put("User-Agent", streamUa);
            String cookie = CookieManager.getInstance().getCookie(spec.uri.toString());
            if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
            return spec.withAdditionalHeaders(h);
        });
        boolean keep = !getIntent().hasExtra("mime") && !getIntent().getBooleanExtra("live", false);   // nobody seeks back a day in a channel
        DataSource.Factory kept = keep ? StreamCache.over(web) : web;
        cached = keep;
        DataSource.Factory pieces = () -> new Unwrapped(kept.createDataSource());
        DataSource.Factory data = new androidx.media3.datasource.DefaultDataSource.Factory(this, pieces);   // downloaded subtitles are local files

        MediaItem.Builder item = describe(url);

        // The subtitle renderer sees the clock moved by the Timing setting: an earlier clock shows subtitles later, a later one earlier
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected void buildTextRenderers(android.content.Context c, androidx.media3.exoplayer.text.TextOutput out, android.os.Looper l, int mode,
                                                        ArrayList<androidx.media3.exoplayer.Renderer> list) {
                int from = list.size();
                super.buildTextRenderers(c, out, l, mode, list);
                for (int i = from; i < list.size(); i++) list.set(i, new androidx.media3.exoplayer.ForwardingRenderer(list.get(i)) {
                    @Override public void render(long pos, long elapsed) throws androidx.media3.exoplayer.ExoPlaybackException { super.render(pos - Subs.delayMs * 1000, elapsed); }

                    @Override public void resetPosition(long pos, boolean joining) throws androidx.media3.exoplayer.ExoPlaybackException { super.resetPosition(pos - Subs.delayMs * 1000, joining); }
                });
            }

            // The sound passes through the speech meter (untouched), for subtitle auto-sync
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(android.content.Context c, boolean floatOut, boolean params) {
                return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c).setEnableFloatOutput(floatOut).setEnableAudioTrackPlaybackParams(params)
                    .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{meter}).build();
            }
        };
        player = new ExoPlayer.Builder(this, renderers.setEnableDecoderFallback(true).setMediaCodecSelector(PlayerActivity::decoders))
            .setMediaSourceFactory(new DefaultMediaSourceFactory(data)).setHandleAudioBecomingNoisy(true)
            .setLoadControl(new androidx.media3.exoplayer.DefaultLoadControl.Builder().setTargetBufferBytes(PlayerStats.bufferBytes(Runtime.getRuntime().maxMemory())).build()).build();
        player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        player.setVideoSurfaceView(surface);
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
        player.setVideoFrameMetadataListener(fpsMeter);
        // Its own audio session from the start, so the boosts attach to this video only (session 0 would be all of the phone's sound)
        player.setAudioSessionId(((AudioManager) getSystemService(AUDIO_SERVICE)).generateAudioSessionId());
        applyBoost(false);
        // Side-loaded subtitles stay off until picked on the Subtitles button. Audio: the language set in Settings or last picked on
        // the Audio button (a dub the stream offers), else the device's; "Original" keeps whatever the stream marks as its default.
        // Quality: Auto stops at what this device plays smoothly (maxHeight); a quality picked by hand is not limited
        player.setTrackSelectionParameters(qualityMode(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setPreferredAudioLanguages(audioLanguages()).setMaxVideoSize(Integer.MAX_VALUE, maxHeight(this))).build());
        qualityRestored = false;
        pictured = false;
        player.addAnalyticsListener(stats);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) {
                if (s == Player.STATE_READY && readyAt == 0 && !getIntent().hasExtra("mime")) WebActivity.pageOnly(streamUrl, false);   // it plays here after all
                if (s == Player.STATE_READY && readyAt == 0 && !getIntent().hasExtra("mime") && !player.isCurrentMediaItemLive()) {   // a site's film or episode: it counts for that site (the title page lists the sites you use first)
                    Intent in = getIntent();
                    String named = in.getStringExtra("name");
                    Sites.played(in.getStringExtra("siteUrl"), History.same(named != null && !named.isEmpty() && !named.equals("null") ? named : History.titleOf(String.valueOf(in.getStringExtra("pageTitle")), String.valueOf(in.getStringExtra("site")))));
                }
                if (s == Player.STATE_READY && readyAt == 0) readyAt = SystemClock.elapsedRealtime();
                if (s == Player.STATE_READY && !hasPicture()) pictured = true;   // sound alone: nothing more to wait for
                spinner.setVisibility(s == Player.STATE_BUFFERING || s == Player.STATE_READY && !pictured ? View.VISIBLE : View.GONE);
                App.main.removeCallbacks(speedTick);
                speedAt = 0;
                speedLine.setVisibility(View.GONE);
                if (s == Player.STATE_BUFFERING) App.main.post(speedTick);
                if (s == Player.STATE_READY && getIntent().hasExtra("mime")) Iptv.played(channel());
                if (s == Player.STATE_READY && !scrobbled && player.getPlayWhenReady()) { scrobbled = true; scrobble("start"); }
                if (s == Player.STATE_READY && !subsTried) { subsTried = true; autoSubs(); loadSkips(); }
                if (s == Player.STATE_ENDED) {
                    resume.remove(base);
                    scrobble("stop");
                    int[] n = episodeStep(1);
                    if (n != null && !inPip) playEpisode(n[0], n[1]); else if (!inPip) finish();   // a series goes on with the next episode
                }
                update();
            }

            @Override public void onRenderedFirstFrame() {
                pictured = true;
                if (player != null && player.getPlaybackState() == Player.STATE_READY) { spinner.setVisibility(View.GONE); speedLine.setVisibility(View.GONE); update(); }
            }

            // Play and pause by the user (not buffering) go to Simkl; leaving the player sends the stop
            @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
                if (scrobbled && !isFinishing()) scrobble(play ? "start" : "pause");
            }

            @Override public void onIsPlayingChanged(boolean playing) {
                update();
                updatePip();
                if (playing) hideAt = System.currentTimeMillis() + 3500; else showControls();
            }

            @Override public void onVideoSizeChanged(VideoSize v) {
                measuredFps = 0;
                fpsMinGapUs = Long.MAX_VALUE;
                fpsFrames = 0;
                if (v.width > 0 && v.height > 0) {
                    float ratio = v.width * v.pixelWidthHeightRatio / v.height;
                    if (Math.abs(ratio - videoRatio) > 0.01f) barX = barY = -1;   // another picture shape: other bars
                    videoRatio = ratio;
                }
                fit();
                updatePip();
                refreshChips();
            }

            @Override public void onTracksChanged(Tracks t) { restoreQuality(t); if (!soundless(t)) startLanguage(t); refreshChips(); }

            @Override public void onPlaybackParametersChanged(androidx.media3.common.PlaybackParameters p) { refreshChips(); }

            @Override public void onCues(CueGroup group) { showCues(group); }

            @Override public void onPlayerError(PlaybackException e) {
                Log.w(TAG, "playback error", e);
                boolean refused = false, expired = false;   // only the stream's own page can play it: the server said no to this player (401, 403), or what came is not video; expired: its signed address died (410, minted for another network address or out of time)
                int status = 0;            // the server's answer, for the message: 403 (a token ran out) and 451 (blocked where you are) need different fixes
                // which request failed and how: the answer's status, its address and what was sent with it
                for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                    if (c instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                        androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException r = (androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) c;
                        refused |= r.responseCode == 401 || r.responseCode == 403;
                        expired |= r.responseCode == 410;
                        status = r.responseCode;
                        Log.w(TAG, "FAILED " + r.responseCode + " " + r.dataSpec.uri + " sent " + r.dataSpec.httpRequestHeaders.keySet() + " + " + getIntent().getStringExtra("headers")
                            + " answer " + r.headerFields.get("content-type") + " server " + r.headerFields.get("server"));
                    } else if (c instanceof androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
                        Log.w(TAG, "FAILED " + c + " " + ((androidx.media3.datasource.HttpDataSource.HttpDataSourceException) c).dataSpec.uri);
                    } else if (c instanceof androidx.media3.common.ParserException) { refused |= ((androidx.media3.common.ParserException) c).contentIsMalformed; Log.w(TAG, "FAILED parse " + c.getMessage() + " stream " + getIntent().getStringExtra("url")); }
                }
                if (reconnect(e)) return;
                refusedAtStart |= refused && readyAt == 0;
                expiredAtStart |= expired && readyAt == 0;
                boolean bad = e.errorCode >= PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED && e.errorCode < PlaybackException.ERROR_CODE_DRM_UNSPECIFIED;   // parsing and decoding
                failedStatus = status;
                failedWhy = e.getErrorCodeName();
                recover(Recovery.of(status, bad));
            }
        });
        setDebug(App.prefs.getBoolean("playerDebug", false));   // the overlay stays on or off across videos
        // Where to start: a server switch from the Servers button, else where this title was last left on any site or server
        // (Continue watching), else where this very stream was left
        Long at = null;
        if (!getIntent().hasExtra("mime") && !getIntent().getBooleanExtra("fromStart", false)) {   // Restart on the title page: from the beginning
            long saved = History.position(getIntent().getStringExtra("site"), getIntent().getStringExtra("pageTitle"), getIntent().getStringExtra("pageUrl"));
            if (saved > 0) at = saved;
        }
        if (at == null && !getIntent().getBooleanExtra("fromStart", false)) at = resume.get(base);
        if (carryMs > 0 && SystemClock.elapsedRealtime() - carryAt < 45000) at = carryMs;
        carryMs = 0;
        if (getIntent().hasExtra("castAt")) at = getIntent().getLongExtra("castAt", 0);   // sent from a phone: carry on where it was
        startedAt = at == null ? 0 : at;
        if (at != null && at > 10000) say(App.t(R.string.player_resumed_at, clock(at)));
        if (at != null && at > 10000) player.setMediaItem(item.build(), at); else player.setMediaItem(item.build());
        player.prepare();
        player.play();
        episodeLine();
        loadSeries();
        showControls();
        App.main.post(tick);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(pipToggle, new android.content.IntentFilter(PIP_TOGGLE), 4 /* RECEIVER_NOT_EXPORTED */);
        else registerReceiver(pipToggle, new android.content.IntentFilter(PIP_TOGGLE));
    }

    /**
     * The emulator's software H.264 decoder (c2.goldfish) does not report the new picture size when the quality changes mid-stream, so
     * the picture comes out zoomed. There the decoder is restarted on a size change instead; real devices keep seamless switching.
     */
    static java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> decoders(String mime, boolean secure, boolean tunneling)
        throws androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException {
        java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> in = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling);
        java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> out = new ArrayList<>();
        for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo i : in) {
            out.add(i.name.startsWith("c2.goldfish") && i.adaptive
                ? androidx.media3.exoplayer.mediacodec.MediaCodecInfo.newInstance(i.name, i.mimeType, i.codecMimeType, i.capabilities, i.hardwareAccelerated, i.softwareOnly, i.vendor, true, i.secure)
                : i);
        }
        return out;
    }

    boolean pcFull;   // Mac, Windows: the window fills the screen for the player

    /** A Mac or Windows runtime that has Android's desktop-window full screen call (Activity.requestFullscreenMode): the button shows. */
    static final boolean PC_CAN_FULL = pcCanFull();
    static boolean pcCanFull() {
        if (App.mac) for (java.lang.reflect.Method m : android.app.Activity.class.getMethods()) if (m.getName().equals("requestFullscreenMode")) return true;
        return false;
    }

    /** Mac and Windows: the window fills the whole screen (no title bar, Dock or taskbar) or goes back. */
    void pcFullScreen(boolean on) {
        requestFullscreenMode(on ? FULLSCREEN_MODE_REQUEST_ENTER : FULLSCREEN_MODE_REQUEST_EXIT, new android.os.OutcomeReceiver<Void, Throwable>() {
            @Override public void onResult(Void v) { pcFull = on; if (!isDestroyed()) refreshChips(); }
            @Override public void onError(Throwable t) { if (on) say(App.t(R.string.player_full_screen_failed)); }   // an older Mac runtime, which only answers no
        });
    }

    boolean landscape() {
        return getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    // Phone turned (or the Full screen button): the button row gets the new width, the picture refits through the layout listener
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (chipRow == null) return;
        chipLayoutKey = "";
        refreshChips();
    }

    // Fit letterboxes (nothing stretched), Crop covers the screen and cuts what is past its edges (nothing stretched either; black bars inside
    // the picture go too), Stretch pulls the picture (without its bars) to the screen's shape
    void fit() {
        View root = (View) surface.getParent();
        int w = root.getWidth(), h = root.getHeight();
        float mode = Picture.MODES[zoom];
        if (w == 0 || h == 0 || (videoRatio <= 0 && mode != Picture.STRETCH)) return;
        float[] at = Picture.place(w, h, videoRatio, mode, pinch, Math.max(0, barX), Math.max(0, barY));
        int seenW = Math.round(at[0]), seenH = Math.round(at[1]);
        // a phone lets the picture reach past the screen's edges by itself: the display chip does that for nothing, where a TextureView is
        // drawn by the GPU frame by frame (and loses HDR). Only a picture cut inside the screen needs one there
        boolean cut = App.tv ? mode != Picture.FIT || pinch > 1 : mode > 0;
        if (cut) {
            // A SurfaceView bigger than the screen is squeezed back into it by some TVs (on a TCL, Crop looked just like Stretch): a picture
            // that is cut is drawn on a TextureView the size of the part that is seen, scaled about its middle
            useTexture(true);
            FrameLayout.LayoutParams tp = (FrameLayout.LayoutParams) texture.getLayoutParams();
            if (tp.width != seenW || tp.height != seenH) texture.setLayoutParams(new FrameLayout.LayoutParams(seenW, seenH, Gravity.CENTER));
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(at[2] / seenW, at[3] / seenH, seenW / 2f, seenH / 2f);
            texture.setTransform(m);
            return;
        }
        useTexture(false);   // the SurfaceView: the cheapest way to show video
        int vw = Math.round(at[2]), vh = Math.round(at[3]);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width == vw && lp.height == vh) return;
        surface.setLayoutParams(new FrameLayout.LayoutParams(vw, vh, Gravity.CENTER));
    }

    // ---- pinch: two fingers make the picture bigger, and it stops at stages (Picture.stages) ----

    boolean pinching;
    float pinchRaw, pinchAt;   // where the fingers are, and the stage last felt
    float[] pinchStages;
    private android.view.ScaleGestureDetector pinches;

    /** True while two fingers have the picture, and until the last one is up: none of it is a tap or a swipe. */
    boolean pinched(View v, MotionEvent ev) {
        if (pinches == null) {
            pinches = new android.view.ScaleGestureDetector(this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(android.view.ScaleGestureDetector d) {
                    if (videoRatio <= 0 || player == null || inPip) return false;
                    View root = (View) surface.getParent();
                    float fill = Picture.fill(root.getWidth(), root.getHeight(), videoRatio, Math.max(0, barX), Math.max(0, barY));
                    pinchStages = Picture.stages(fill);
                    pinchRaw = pinchAt = zoom == 0 ? pinch : Picture.MODES[zoom] == Picture.FILL ? Math.min(fill, Picture.MAX_PINCH) : 1;
                    zoom = 0;
                    pinching = true;
                    return true;
                }

                @Override public boolean onScale(android.view.ScaleGestureDetector d) {
                    pinchRaw = Math.max(0.9f, Math.min(Picture.MAX_PINCH * 1.1f, pinchRaw * d.getScaleFactor()));
                    pinch = Math.max(1, Math.min(Picture.MAX_PINCH, Picture.held(pinchRaw, pinchStages)));
                    float near = Picture.nearest(pinch, pinchStages);
                    if (pinch == near && near != pinchAt) { pinchAt = near; v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); }
                    fit();
                    say(stageName(pinch), 900);
                    return true;
                }

                @Override public void onScaleEnd(android.view.ScaleGestureDetector d) {
                    pinching = false;
                    pinch = Picture.nearest(Math.max(1, pinch), pinchStages);
                    String name = stageName(pinch);
                    if (pinch > 1 && name.equals(App.t(R.string.player_zoom_fill))) { zoom = 1; pinch = 1; watchBars(); }   // the same as the button's
                    fit();
                    say(name, 900);
                    refreshChips();
                }
            });
            pinches.setQuickScaleEnabled(false);   // a double tap is for +10 s
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) twoFingers = false;
        pinches.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN && !twoFingers) {
            twoFingers = true;
            MotionEvent c = MotionEvent.obtain(ev);   // the first finger was no tap, no hold and no swipe
            c.setAction(MotionEvent.ACTION_CANCEL);
            v.onTouchEvent(c);
            if (taps != null) taps.onTouchEvent(c);
            c.recycle();
            gesture.setVisibility(View.GONE);
            swipeKind = 0;
        }
        return twoFingers;
    }

    boolean twoFingers;

    String stageName(float s) {
        if (s <= 1) return App.t(R.string.player_zoom_fit);
        for (float x : new float[]{1.5f, 2, Picture.MAX_PINCH}) if (s == x) return Math.round(s * 100) + "%";
        for (float x : pinchStages) if (s == x) return App.t(R.string.player_zoom_fill);
        return Math.round(s * 100) + "%";
    }

    int barLooks;

    void watchBars() { barLooks = 0; App.main.removeCallbacks(barLoop); App.main.post(barLoop); }   // it stops by itself once Fit is back

    void useTexture(boolean on) {
        if (on == onTexture || player == null) return;
        onTexture = on;
        (on ? texture : surface).setVisibility(View.VISIBLE);
        if (on) player.setVideoTextureView(texture); else player.setVideoSurfaceView(surface);
        (on ? surface : texture).setVisibility(View.GONE);
    }

    float barX = -1, barY = -1;   // Fill and Stretch: the share of the picture, each side, that is black bars baked into the video (a wide film in a 16:9 frame); -1 = not measured

    /** While Fill or Stretch is on: a small copy of the frame every 2 s, to find those bars. The smallest seen is kept, since a dark scene shows more black than there is. */
    final Runnable barLoop = new Runnable() {
        @Override public void run() {
            if (zoom == 0 || isFinishing()) return;
            if (player != null && player.isPlaying()) barLooks++;
            if (barLooks > 45) return;   // a minute and a half of film has shown what bars there are
            App.main.postDelayed(this, 2000);
            if (player == null || !player.isPlaying()) return;
            if (onTexture) {   // the frame as the decoder gave it (the view's scaling is not in it)
                android.graphics.Bitmap b = texture.isAvailable() ? texture.getBitmap(160, 90) : null;
                if (b != null) bars(b);
                return;
            }
            if (surface.getWidth() == 0 || !surface.getHolder().getSurface().isValid()) return;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888);
            try {
                android.view.PixelCopy.request(surface, bmp, res -> { if (res == android.view.PixelCopy.SUCCESS) bars(bmp); }, App.main);
            } catch (RuntimeException ignored) { }   // a protected video cannot be copied: nothing to measure
        }
    };

    void bars(android.graphics.Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], rows = new int[h], cols = new int[w];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x];
            if ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255) > 3 * 28) { rows[y]++; cols[x]++; }
        }
        float ny = bar(rows, w), nx = bar(cols, h);   // a few lit pixels (a logo, noise) do not count as picture
        float oy = barY, ox = barX;
        if (ny >= 0) barY = barY < 0 ? ny : Math.min(barY, ny);
        if (nx >= 0) barX = barX < 0 ? nx : Math.min(barX, nx);
        if (Math.abs(barY - oy) > 0.004f || Math.abs(barX - ox) > 0.004f) fit();
    }

    /** The bars at the ends of one axis as a share of it, when they match (real bars do; a dark scene rarely does); -1 when they do not or there is no picture. `lit` = lit pixels per line, `len` = a line's pixels. */
    static float bar(int[] lit, int len) {
        int n = lit.length, min = Math.max(2, len * 3 / 100), a = 0, z = 0;
        while (a < n && lit[a] < min) a++;
        while (z < n && lit[n - 1 - z] < min) z++;
        if (a >= n || Math.abs(a - z) > n * 3 / 100) return -1;
        return Math.min(0.3f, Math.min(a, z) == 0 ? 0 : Math.min(a, z) / (float) n + 0.004f);   // a hair more, so no sliver of the bar is left
    }

    void cycleZoom() {
        zoom = pinch > 1 ? 0 : (zoom + 1) % Picture.MODES.length;   // from a pinch: first back to all of the picture
        pinch = 1;
        if (zoom != 0) watchBars();
        fit();
        say(App.t(R.string.player_zoom_say, zoomName(zoom)));
        refreshChips();
    }

    static String fileName(String url) {
        String p = Sniffer.path(url);
        return p.substring(p.lastIndexOf('/') + 1);
    }

    void toggle() {
        if (player.isPlaying()) player.pause(); else player.play();
        showControls();
    }

    // Presses only move a target; ExoPlayer seeks once, 400 ms after the last one (a seek per press re-buffers each time)
    void seekBy(long ms) {
        long dur = player.getDuration();
        long to = (pending >= 0 ? pending : player.getCurrentPosition()) + ms;
        pending = Math.max(0, dur == C.TIME_UNSET ? to : Math.min(to, dur - 1000));
        App.main.removeCallbacks(commit);
        App.main.postDelayed(commit, 400);
        say(clock(pending));
        showControls();
    }

    final Runnable commit = this::commitSeek;

    void commitSeek() {
        App.main.removeCallbacks(commit);
        if (pending >= 0 && player != null) player.seekTo(pending);
        pending = -1;
        update();
    }

    // ---- when a film stops: the same address again, a fresh one from its page, another site at the same second (Recovery) ----

    final Recovery ladder = new Recovery();
    Resolver finder;             // the page being asked behind the picture
    boolean finderForLater;      // it looks for a spare while the film still plays or buffers
    boolean recovering, proven;  // proven: this site's stream has played long enough to count for it
    boolean refusedAtStart, expiredAtStart;
    int failedStatus;
    String failedWhy = "";
    long playedMs, calmMs, stuckMs, stuckBytes, lastPos;

    boolean ownStream() { return !getIntent().hasExtra("mime"); }

    boolean liveNow() { return player != null && player.isCurrentMediaItemLive(); }

    /** Every half second (tick): what has played counts for the site, and a buffer that stays empty is trouble as much as an error is. */
    void watchHealth() {
        if (player == null || !ownStream() || casting != null) return;
        if (player.isPlaying()) {
            lastPos = player.getCurrentPosition();
            stuckMs = 0;
            playedMs += 500;
            calmMs += 500;
            ladder.calm(calmMs);
            if (!proven && playedMs >= Race.PROVEN_MS) { proven = true; score(SiteRank.Outcome.WORKED); }
            return;
        }
        if (recovering || player.getPlaybackState() != Player.STATE_BUFFERING || !player.getPlayWhenReady()) { stuckMs = 0; return; }
        if (stuckMs == 0) stuckBytes = netBytes.get();
        stuckMs += 500;
        calmMs = 0;
        if (stuckMs == 5000 && pinnedQuality()) {   // too much for the line right now: Auto finds one that fits
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build());
            say(App.t(R.string.player_quality_auto_slow), 3000);
        }
        if (stuckMs == Race.SPARE_AFTER_MS) findSpare();
        if (!Race.dead(stuckMs, netBytes.get() - stuckBytes, warmSpare() != null, readyAt > 0) || !WebActivity.online() && stuckMs < Race.TRICKLE_MS) return;
        Log.i(TAG, "nothing to play for " + stuckMs + " ms, " + (netBytes.get() - stuckBytes) + " bytes");
        stuckMs = 0;
        recover(readyAt == 0 ? Recovery.Trouble.GONE : Recovery.Trouble.STALLED);   // never started: the same again would not either
    }

    boolean pinnedQuality() {
        for (TrackSelectionOverride o : player.getTrackSelectionParameters().overrides.values()) if (o.getType() == C.TRACK_TYPE_VIDEO) return true;
        return false;
    }

    /** What happened counts for the site the stream came from. */
    void score(SiteRank.Outcome o) {
        String key = getIntent().getStringExtra("rankKey");
        if (key == null || key.isEmpty()) return;
        long ms = getIntent().getLongExtra("foundMs", 0);
        WebActivity.recordSite(key, o, ms > 0 ? ms : (long) WebActivity.siteRanks().usualMs(key));
    }

    String titleId() { return getIntent().getStringExtra("imdb"); }

    /** The race's leftover stream, when it is of this very title and episode and not too old. */
    Resolver.Found warmSpare() {
        Resolver.Found w = WebActivity.warm;
        if (w == null || !w.fresh() || titleId() == null || !titleId().equals(w.from.getStringExtra("imdb"))) return null;
        for (String k : new String[]{"season", "episode"}) if (getIntent().getIntExtra(k, 0) != w.from.getIntExtra(k, 0)) return null;
        return !w.key().equals(getIntent().getStringExtra("rankKey")) ? w : null;
    }

    private boolean hasPicture() {
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) if (g.getType() == C.TRACK_TYPE_VIDEO) return true;
        return false;
    }

    /** The film is struggling: another site gets ready behind it, so that a switch takes a second and not half a minute. */
    void findSpare() {
        if (finder != null || !hunters.isEmpty() || warmSpare() != null || !Resolver.roomForTwo()) return;
        android.content.Intent next = WebActivity.nextRunner(titleId());
        if (next != null) find(next, false, true);
    }

    void find(android.content.Intent where, boolean fresh, boolean later) {
        finderForLater = later;
        finder = new Resolver(this, (android.view.ViewGroup) surface.getParent(), where, getIntent().getIntExtra("season", 0), getIntent().getIntExtra("episode", 0), fresh, new Resolver.Done() {
            @Override public void found(Resolver.Found f) {
                finder = null;
                quiet();
                if (finderForLater) WebActivity.warm = f; else moveTo(f, !fresh);
            }

            @Override public void failed(String why) {
                finder = null;
                quiet();
                if (!fresh) WebActivity.recordSite(Resolver.keyOf(where), SiteRank.Outcome.ABANDONED, 0);
                if (!finderForLater) climb(Recovery.Trouble.GONE);
            }
        });
        finder.start();
    }

    /** The page under the player goes back to sleep once nobody needs the web engine. */
    void quiet() {
        if (finder != null || !hunters.isEmpty()) return;   // the timers are one switch for every page
        WebActivity page = WebActivity.active;
        if (page != null && !page.resumed) page.web.pauseTimers();
    }

    void recover(Recovery.Trouble t) {
        if (isFinishing() || recovering) return;
        if (getIntent().hasExtra("mime")) { giveUp(); return; }
        recovering = true;
        stopHunt();   // first a film that plays at all
        calmMs = 0;
        if (readyAt > 0) lastPos = player.getCurrentPosition();   // also a place just jumped to
        climb(t);
    }

    void climb(Recovery.Trouble t) {
        if (isFinishing() || player == null) return;
        // a stream that never started was found on its page a moment ago: asking the page again brings the same one
        boolean canRefresh = readyAt > 0 && getIntent().getStringExtra("pageUrl") != null && getIntent().getStringExtra("siteUrl") != null;
        // moved here for the language, and it does not last: back to where the film played, and the search goes on from there
        if (before != null && !proven && movedFor != null && (readyAt == 0 || t != Recovery.Trouble.NETWORK) && WebActivity.online()) {
            String code = movedFor, from = getIntent().getStringExtra("site");
            Resolver.remember(WebActivity.open(this, from, getIntent().getStringExtra("siteUrl"), "").putExtra("imdb", titleId()), getIntent().getIntExtra("season", 0), getIntent().getIntExtra("episode", 0), code);
            Resolver.Found f = before;
            before = null;
            movedFor = null;
            moveTo(f, true);
            say(App.t(R.string.player_lang_broke, from, f.site()), 5000);
            App.main.postDelayed(() -> { if (!isFinishing() && hunting == null && !recovering) hunt(code, true); }, 4000);
            return;
        }
        boolean canSpare = warmSpare() != null || finder != null || WebActivity.hasRunner(titleId());
        Recovery.Step step = ladder.next(t, WebActivity.online(), canRefresh, canSpare, warmSpare() != null || finder != null && SystemClock.uptimeMillis() - finder.startedAt > 4000);
        Log.i(TAG, "recovery: " + t + " " + step + " at " + lastPos);
        spinner.setVisibility(View.VISIBLE);
        switch (step) {
            case WAIT_FOR_NETWORK:
                say(App.t(R.string.player_no_network), 3500);
                App.main.postDelayed(() -> { if (recovering) if (WebActivity.online()) again(); else climb(t); }, 3000);
                return;
            case RETRY:
                say(App.t(R.string.player_recovering), 4000);
                findSpare();   // should this not help, the next site is on its way already
                App.main.postDelayed(this::again, 1500);
                return;
            case REFRESH:
                say(App.t(R.string.player_fresh_link), 6000);
                player.stop();
                if (finder != null) { finder.cancel(); WebActivity.backInLine(finder.from); finder = null; }   // one page at a time: this one is likelier to be quick
                find(WebActivity.open(this, getIntent().getStringExtra("site"), getIntent().getStringExtra("siteUrl"), getIntent().getStringExtra("pageUrl")), true, false);
                return;
            case SPARE:
                player.stop();
                Resolver.Found w = warmSpare();
                WebActivity.warm = null;
                if (w != null) { retest(w); return; }
                if (finder != null) { finderForLater = false; say(App.t(R.string.player_trying_site, finder.from.getStringExtra("site")), 8000); return; }
                android.content.Intent next = WebActivity.nextRunner(titleId());
                if (next == null) { giveUp(); return; }
                say(App.t(R.string.player_trying_site, next.getStringExtra("site")), 8000);
                find(next, false, false);
                return;
            default:
                giveUp();
        }
    }

    /** The same stream once more, from where it stopped. */
    void again() {
        if (!recovering || isFinishing() || player == null) return;
        recovering = false;
        if (liveNow()) player.seekToDefaultPosition(); else if (player.getPlaybackState() != Player.STATE_IDLE) player.seekTo(player.getCurrentPosition());
        player.stop();
        player.prepare();
        player.play();
    }

    /** A spare found minutes ago may have died since: one more look before the film moves to it. */
    void retest(Resolver.Found f) {
        say(App.t(R.string.player_trying_site, f.site()), 5000);
        App.io.execute(() -> {
            Probe.Result r = Probe.test(Net.probe(f.headers), f.hit.url, f.hit.dash, f.hit.progressive);
            App.main.post(() -> { if (r.verdict == Probe.Verdict.DEAD) climb(Recovery.Trouble.GONE); else moveTo(f, true); });
        });
    }

    /** The film goes on from this stream at the same second: another site's (`otherSite`), or the same page's fresh address. */
    void moveTo(Resolver.Found f, boolean otherSite) { moveTo(f, otherSite, true); }

    /** `broke`: the site it leaves did not hold, which counts against it; not when only its language was the wrong one. */
    void moveTo(Resolver.Found f, boolean otherSite, boolean broke) {
        if (isFinishing() || player == null) return;
        boolean live = liveNow();
        long at = readyAt > 0 ? lastPos : startedAt;
        if (otherSite && broke) score(proven ? SiteRank.Outcome.ABANDONED : SiteRank.Outcome.FAILED);   // the site that let it down
        android.content.Intent in = getIntent();
        List<MediaItem.SubtitleConfiguration> mine = new ArrayList<>();   // subtitles you added yourself come along
        for (MediaItem.SubtitleConfiguration c : subList) if ("file".equals(c.uri.getScheme())) mine.add(c);
        in.putExtra("url", f.hit.url).putExtra("dash", f.hit.dash).putExtra("progressive", f.hit.progressive).putStringArrayListExtra("audio", new ArrayList<>(f.hit.audio)).putExtra("headers", new JSONObject(f.headers).toString())
            .putStringArrayListExtra("subs", new ArrayList<>(f.subs)).putExtra("subLabels", f.subLabels).putExtra("pageUrl", f.pageUrl);
        if (otherSite) {
            in.putExtra("site", f.site()).putExtra("siteUrl", f.from.getStringExtra("siteUrl")).putExtra("pageTitle", f.pageTitle).putExtra("rankKey", f.key()).putExtra("foundMs", f.ms);
            playedMs = 0;
            proven = false;
            ladder.reset();
            WebActivity page = WebActivity.active;   // its lists are the old site's
            if (page != null) { page.servers.clear(); page.qualities.clear(); page.audios.clear(); }
            say(App.t(R.string.web_playing_from, f.site()), 4000);
        }
        readHeaders();
        resume.remove(base);
        streamUrl = f.hit.url;
        base = Sniffer.path(streamUrl);
        MediaItem.Builder item = describe(streamUrl);
        subList.addAll(mine);
        item.setSubtitleConfigurations(subList);
        recovering = false;
        qualityRestored = languageDone = pictured = false;
        subsTried = false;   // the subtitles that were on are looked for again
        stuckMs = 0;
        if (live || at <= 0) player.setMediaItem(item.build()); else player.setMediaItem(item.build(), at);
        player.prepare();
        player.play();
        refreshChips();
    }

    /** Nothing is left to try: the page's own player gets it. */
    void giveUp() {
        recovering = false;
        // a channel that fails once stays listed (a stream can be down for a while, or fail on this device only); only the background check hides one
        Toast.makeText(this, App.t(getIntent().hasExtra("mime") ? R.string.player_channel_offline : R.string.player_cant_play, failedStatus > 0 ? "HTTP " + failedStatus : failedWhy), Toast.LENGTH_LONG).show();
        score(proven ? SiteRank.Outcome.ABANDONED : SiteRank.Outcome.FAILED);
        setResult(RESULT_FAILED, new android.content.Intent().putExtra("refused", refusedAtStart && readyAt == 0).putExtra("expired", expiredAtStart && readyAt == 0));
        finish();
    }

    static final long[] RETRY_WAIT = {2000, 4000, 8000, 15000, 30000};
    int retries;          // reconnects since the stream last played for a while
    long lastRetryAt;

    /**
     * A TV channel that stops (its link's token ran out after some minutes: "bad HTTP status", or the stream fell behind its live
     * window) is opened again from the channel's own link, at the live edge, without leaving the player. Five tries, waiting longer
     * each time; two quiet minutes after a reconnect start the count over, so a channel that drops every few minutes keeps going.
     */
    boolean reconnect(PlaybackException e) {
        boolean behind = e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW;
        if (!getIntent().hasExtra("mime") && !behind) return false;   // a site's stream: its page decides (it falls back to the site's player)
        if (readyAt == 0 && !behind) return false;   // refused from the start (region, dead link): no use asking again
        long now = SystemClock.elapsedRealtime();
        if (now - lastRetryAt > 120000) retries = 0;
        if (retries >= RETRY_WAIT.length || isFinishing()) return false;
        long wait = behind ? 0 : RETRY_WAIT[retries];
        retries++;
        lastRetryAt = now + wait;
        say(App.t(R.string.player_reconnecting, retries, RETRY_WAIT.length), wait + 3000);
        App.main.postDelayed(() -> {
            if (isFinishing() || player == null) return;
            if (behind) player.seekToDefaultPosition();
            else player.setMediaItem(mediaItem.build());   // the channel's own link: a fresh token, the live edge
            player.prepare();
            player.play();
        }, wait);
        return true;
    }

    void say(String s) {
        say(s, 1200);
    }

    /** A notice for `ms`: a reason (why a download is not started) needs time to be read. */
    void say(String s, long ms) {
        notice.setText(s);
        notice.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(hideNotice);
        App.main.postDelayed(hideNotice, ms);
    }

    final Runnable hideNotice = () -> notice.setVisibility(View.GONE);

    void showControls() {
        if (inPip || locked) return;
        controls.setVisibility(View.VISIBLE);
        hideAt = System.currentTimeMillis() + (inRow() ? 8000 : 3500);
        refreshChips();
        update();
    }

    void hideControls() {
        tip.setVisibility(View.GONE);
        rowFocus(false);
        controls.setVisibility(View.GONE);
    }

    void update() {
        if (player == null) return;
        boolean playing = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        playPause.setImageResource(playing ? R.drawable.ic_p_pause : R.drawable.ic_p_play);
        long dur = player.getDuration(), pos = pending >= 0 ? pending : player.getCurrentPosition();
        boolean live = dur == C.TIME_UNSET || player.isCurrentMediaItemLive();
        seek.setVisibility(live ? View.INVISIBLE : View.VISIBLE);
        rew.setVisibility(live ? View.GONE : View.VISIBLE);
        fwd.setVisibility(live ? View.GONE : View.VISIBLE);
        if (!live && !dragging) {
            seek.setMax((int) dur);
            seek.setProgress((int) pos);
            seek.setSecondaryProgress((int) player.getBufferedPosition());
        }
        if (live) {   // a red dot before the word
            android.text.SpannableString on = new android.text.SpannableString("\u25CF  " + App.t(R.string.player_live));
            on.setSpan(new android.text.style.ForegroundColorSpan(Home.ACCENT), 0, 1, 0);
            time.setText(on);
        } else {   // "8:50 / 24:00", or what is left
            android.text.SpannableString on = new android.text.SpannableString((timeLeft ? "-" + clock(dur - pos) : clock(pos)) + " / " + clock(dur));
            on.setSpan(new android.text.style.ForegroundColorSpan(0xB3FFFFFF), on.toString().indexOf(" / "), on.length(), 0);
            time.setText(on);
        }
        playPause.setAlpha(spinner.getVisibility() == View.VISIBLE ? 0f : 1f);   // the ring is in its place
        if (playing && controls.getVisibility() == View.VISIBLE && !dragging && hasWindowFocus() && System.currentTimeMillis() > hideAt) hideControls();
    }

    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Home.holdBack(this, e)) return true;
        if (player == null) return super.dispatchKeyEvent(e);
        if (locked && !(e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP || e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN || e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_MUTE
            || e.getKeyCode() >= KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && e.getKeyCode() <= KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || e.getKeyCode() == KeyEvent.KEYCODE_HEADSETHOOK)) {
            if (e.getAction() == KeyEvent.ACTION_UP) showUnlock();
            return true;
        }
        if (panel != null) {   // the Episodes list: normal focus keys, Back closes it
            if (shelfOpen && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP) {   // Up from the strip at the bottom closes it, the remote goes back to its button
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                    closePanel();
                    rowFocus(true);
                    if (chipEpisodes.getVisibility() == View.VISIBLE) chipEpisodes.requestFocus();
                }
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) { if (e.getAction() == KeyEvent.ACTION_UP) closePanel(); return true; }
            return super.dispatchKeyEvent(e);
        }
        int k = e.getKeyCode(), r = e.getRepeatCount();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        // The remote's Channel + / - (and Next / Previous, Page up / down): the next channel of this one's category
        int step = k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_MEDIA_NEXT || k == KeyEvent.KEYCODE_PAGE_UP ? 1
            : k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_MEDIA_PREVIOUS || k == KeyEvent.KEYCODE_PAGE_DOWN ? -1 : 0;
        if (step != 0 && channelStep(step) != null) {
            if (down && r == 0) playChannel(channelStep(step));
            return true;
        }
        if (inRow()) {
            // On the action row the normal focus keys work: Left/Right move, OK presses (it clicks on key up, so pass both)
            if (down) showControls();
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_CENTER
                || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) return super.dispatchKeyEvent(e);
            // Up hands the remote back to play/seek
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View at = getCurrentFocus(), n = at == null ? null : at.focusSearch(k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
                    if (n != null && chips.contains(n)) n.requestFocus();
                    else if (k == KeyEvent.KEYCODE_DPAD_UP) rowFocus(false);
                    else if (chipEpisodes.getVisibility() == View.VISIBLE && r == 0) chipEpisodes.performClick();   // Down again: the strip of channels / more to watch
                }
                return true;
            }
        }
        if (!down) return super.dispatchKeyEvent(e);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (r == 0) { if (skipBtn.getVisibility() == View.VISIBLE) pressSkip(); else toggle(); }   // the row has its own keys (inRow above)
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE:
                if (r == 0) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: player.play(); showControls(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: player.pause(); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                // Holding the key speeds up: 10 s steps, then 30 s, then 60 s
                if (r == 0 || r % 3 == 0) {
                    boolean back = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_MEDIA_REWIND;
                    seekBy((back ? -1 : 1) * (r < 12 ? 10000L : r < 40 ? 30000L : 60000L));
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                showControls();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_MENU:
                if (r == 0) rowFocus(true);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    static String speedLabel(float s) {
        return (s == (int) s ? String.valueOf((int) s) : String.valueOf(s)) + "x";
    }

    // The page's own server list, read from the page when the stream started
    void pickServer() {
        WebActivity page = WebActivity.active;
        if (page == null) { pickFromPage(null, App.t(R.string.player_servers), App.t(R.string.player_no_servers)); return; }
        pickFromPage(page.servers, App.t(R.string.player_servers), App.t(R.string.player_no_servers));
    }

    // Quality: the stream's own choices if it has several, else the page's quality list (a page that serves one playlist per quality)
    void pickQuality() {
        WebActivity page = WebActivity.active;
        if (page != null && !page.qualities.isEmpty() && countVideo(player.getCurrentTracks()) <= 1) pickFromPage(byHeight(page.qualities), App.t(R.string.player_quality), App.t(R.string.player_no_quality));
        else pickVideo(player.getCurrentTracks());
    }

    /** A page's qualities highest first ("Auto" and other words on top): sites list them in whatever order their menu has right now. */
    static Map<String, String[]> byHeight(Map<String, String[]> list) {
        List<Map.Entry<String, String[]>> all = new ArrayList<>(list.entrySet());
        all.sort((a, b) -> Integer.compare(height(b.getValue()[0]), height(a.getValue()[0])));
        Map<String, String[]> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : all) out.put(e.getKey(), e.getValue());
        return out;
    }

    static final java.util.regex.Pattern HEIGHT = java.util.regex.Pattern.compile("(\\d{3,4})p|\\b([48])K\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    static int height(String label) {
        java.util.regex.Matcher m = HEIGHT.matcher(label);
        return !m.find() ? Integer.MAX_VALUE : m.group(1) != null ? Integer.parseInt(m.group(1)) : m.group(2).equals("4") ? 2160 : 4320;
    }

    void pickFromPage(Map<String, String[]> list, String title, String none) {
        WebActivity page = WebActivity.active;
        if (page == null || list == null || list.isEmpty()) { say(none); return; }
        List<String> keys = new ArrayList<>(list.keySet()), labels = new ArrayList<>();
        for (String k : keys) labels.add(list.get(k)[0] + (list.get(k)[1].isEmpty() ? "" : "  \u2713"));
        sheet(title, labels.toArray(new String[0]), (d, i) -> {
            carryMs = player.getCurrentPosition();
            carryAt = SystemClock.elapsedRealtime();
            page.switchServer(keys.get(i));
            finish();
        });
    }

    static int countVideo(Tracks t) {
        int n = 0;
        for (Tracks.Group g : t.getGroups()) if (g.getType() == C.TRACK_TYPE_VIDEO) for (int i = 0; i < g.length; i++) if (g.isTrackSupported(i)) n++;
        return n;
    }

    void pickSpeed() {
        String[] labels = new String[SPEEDS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = speedLabel(SPEEDS[i]) + (SPEEDS[i] == player.getPlaybackParameters().speed ? "  \u2713" : "");
        sheet(App.t(R.string.player_speed), labels, (d, i) -> player.setPlaybackSpeed(SPEEDS[i]));
    }

    // Quality: the best track of each height, plus Auto
    void pickVideo(Tracks tracks) {
        // key = height * 1000 + frame rate, so 1080p30 and 1080p60 are two entries; the best bitrate of each is kept
        TreeMap<Integer, TrackSelectionOverride> byKey = new TreeMap<>(Collections.reverseOrder());
        TreeMap<Integer, Integer> bitrate = new TreeMap<>();
        TreeMap<Integer, String> names = new TreeMap<>();
        androidx.media3.common.Format playing = player.getVideoFormat();   // an adaptive stream marks every quality as selected, so the playing one is found by its size and bitrate
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int t = 0; t < g.length; t++) {
                androidx.media3.common.Format f = g.getTrackFormat(t);
                int h = f.height, br = f.bitrate, key = h * 1000 + (f.frameRate > 0 ? Math.round(f.frameRate) : 0);
                if (h <= 0 || !g.isTrackSupported(t) || (bitrate.containsKey(key) && bitrate.get(key) >= br)) continue;
                bitrate.put(key, br);
                byKey.put(key, new TrackSelectionOverride(g.getMediaTrackGroup(), t));
                // The declared rate, else (only for the quality playing right now) the measured one; never a guess for the others
                names.put(key, qualityLabel(h, f.frameRate > 0 ? f.frameRate : playing != null && f.height == playing.height && f.bitrate == playing.bitrate ? measuredFps : 0));
            }
        }
        List<String> labels = new ArrayList<>();
        List<TrackSelectionOverride> picks = new ArrayList<>();
        int cap = maxHeight(this);
        boolean capped = false;
        for (int key : byKey.keySet()) if (key / 1000 > cap) capped = true;
        labels.add(capped ? App.t(R.string.player_auto_up_to, heightLabel(cap)) : App.t(R.string.player_auto));   // "Auto · up to 1080p" when the stream has more
        picks.add(null);
        for (Map.Entry<Integer, TrackSelectionOverride> en : byKey.entrySet()) {
            labels.add(names.get(en.getKey()));
            picks.add(en.getValue());
        }
        // what each quality costs, so two 1080p entries (or a heavy 4K on a slow line) can be told apart
        List<String> shown = new ArrayList<>(labels);
        int row = 1;
        for (int key : byKey.keySet()) { int br = bitrate.get(key); if (br > 0) shown.set(row, labels.get(row) + "  \u00B7  " + mbps(br)); row++; }
        sheet(App.t(R.string.player_quality), shown.toArray(new String[0]), (d, i) -> {
            androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO);
            if (picks.get(i) != null) b.addOverride(picks.get(i));
            player.setTrackSelectionParameters(b.build());
            // the next videos start in the quality picked here (the nearest one at or below it), until Auto is picked again
            int h = picks.get(i) == null ? 0 : picks.get(i).mediaTrackGroup.getFormat(picks.get(i).trackIndices.get(0)).height;
            App.prefs.edit().putInt("qualityPick", h).apply();
            say(labels.get(i));
        });
    }

    void pickTrack(Tracks tracks, int type, String name, boolean canOff) {
        pickTrack(tracks, type, name, canOff, null);
    }

    static String mbps(int bitrate) {
        return bitrate >= 1_000_000 ? String.format(Locale.ROOT, "%.1f Mbps", bitrate / 1e6) : (bitrate / 1000) + " kbps";
    }

    // ---- Quality mode (Settings and the player's Playback settings): how Auto picks ----
    // 0 Adaptive: follows the connection.  1 Best: always the best this device plays, even if it buffers.  2 Data saver: the lowest.
    static final int[] QUALITY_MODES = {R.string.player_qmode_adaptive, R.string.player_qmode_best, R.string.player_qmode_saver};

    static int qualityModeNow() {
        int m = App.prefs.getInt("qualityMode", 0);
        return m >= 0 && m < QUALITY_MODES.length ? m : 0;
    }

    static androidx.media3.common.TrackSelectionParameters.Builder qualityMode(androidx.media3.common.TrackSelectionParameters.Builder b) {
        int m = qualityModeNow();
        return b.setForceHighestSupportedBitrate(m == 1).setForceLowestBitrate(m == 2);
    }

    boolean qualityRestored;

    /** The quality picked by hand last time: the same height, else the nearest below it, once per stream; Auto otherwise. */
    void restoreQuality(Tracks tracks) {
        if (qualityRestored || player == null) return;
        int want = App.prefs.getInt("qualityPick", 0);
        if (want <= 0) { qualityRestored = true; return; }
        TrackSelectionOverride best = null;
        int bestH = 0, bestBr = -1;
        boolean any = false;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int t = 0; t < g.length; t++) {
                if (!g.isTrackSupported(t)) continue;
                any = true;
                androidx.media3.common.Format f = g.getTrackFormat(t);
                if (f.height <= 0 || f.height > want) continue;
                if (f.height > bestH || f.height == bestH && f.bitrate > bestBr) { bestH = f.height; bestBr = f.bitrate; best = new TrackSelectionOverride(g.getMediaTrackGroup(), t); }
            }
        }
        if (!any) return;   // the tracks are not known yet
        qualityRestored = true;
        if (best == null || countVideo(tracks) <= 1) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).addOverride(best).build());
    }

    /** Audio: the stream's tracks (also just one, to see what it is), or the page's Sub / Dub list. */
    void pickAudio() {
        if (audioFromPage) pickSubDub(); else pickTrack(player.getCurrentTracks(), C.TRACK_TYPE_AUDIO, App.t(R.string.player_audio), false, otherPageLanguages());
    }

    /** The audio language every video starts in (the same list as Settings), applied to this one at once. */
    void pickAudioLanguage() {
        List<String> codes = new ArrayList<>(java.util.Arrays.asList("", ORIGINAL));
        codes.addAll(java.util.Arrays.asList(Home.AUDIO_LANGS));
        String now = App.prefs.getString("audioLang", "");
        if (!codes.contains(now)) codes.add(2, now);
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = Home.audioLanguageName(codes.get(i)) + (codes.get(i).equals(now) ? "  \u2713" : "");
        sheet(App.t(R.string.home_audio_language), names, (d, i) -> wantLanguage(codes.get(i)));
    }

    // ---- an audio language: on this stream, on the site's other servers, on other sites ----

    final List<Resolver> hunters = new ArrayList<>();   // the sites being looked at for the language, behind the picture
    final List<Intent> huntAgain = new ArrayList<>();   // the slow ones and those that failed: one more chance at the end
    final List<String> huntPerson = new ArrayList<>();  // and those that asked for a person
    Resolver.Found huntSlow;     // in the language, but on a slow line: only when no other site has it
    boolean huntSecond;
    String movedFor;              // the film was moved here for this language
    List<Intent> huntLine = new ArrayList<>();
    String hunting;              // the language looked for, null: nothing is
    int huntAll;
    boolean languageDone;        // this stream's tracks were looked at for the language you set
    Resolver.Found before;       // what played before the film moved for its language
    final List<Map<String, String[]>> beforeLists = new ArrayList<>();   // and its page's servers, qualities and languages
    /** "title season episode language" looked for already: an episode is not searched twice by itself. */
    static final java.util.Set<String> hunted = new java.util.HashSet<>();

    /** Other sites can be looked at: a catalog title, opened from its page. */
    boolean canHunt() {
        return player != null && casting == null && !getIntent().hasExtra("mime") && titleId() != null && titleId().equals(WebActivity.chainFor)
            && WebActivity.lineTitle != null && titleId().equals(WebActivity.lineTitle.id) && !player.isCurrentMediaItemLive();
    }

    /** In how many languages the film can be heard; 1 when its tracks do not say. */
    static int languages(Tracks t) {
        java.util.Set<String> all = new java.util.HashSet<>();
        for (Tracks.Group g : t.getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO) for (int i = 0; i < g.length; i++) {
            String c = Lang.code(g.getTrackFormat(i).language);
            if (c.isEmpty()) all.addAll(Lang.named(g.getTrackFormat(i).label, false)); else all.add(c);
        }
        return Math.max(1, all.size());
    }

    /** The one audio track says which language it is. */
    static boolean says(Tracks t) {
        for (Tracks.Group g : t.getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO) for (int i = 0; i < g.length; i++)
            if (!Lang.code(g.getTrackFormat(i).language).isEmpty() || !Lang.named(g.getTrackFormat(i).label, false).isEmpty()) return true;
        return false;
    }

    /**
     * You picked a language: every next video starts in it, and this one changes to it now. The stream's own tracks first, then the
     * page's buttons, then the title on other sites while this one plays on. It says so when nobody has it.
     */
    void wantLanguage(String code) {
        stopHunt();
        Resolver.forget();   // asked for by hand: what a site said earlier is checked again
        App.prefs.edit().putString("audioLang", code).apply();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setPreferredAudioLanguages(audioLanguages()).build());
        String name = Home.audioLanguageName(code);
        App.prefs.edit().remove("huntNot").apply();
        if (code.isEmpty() || code.equals(ORIGINAL)) { say(name); return; }
        if (playTrack(player.getCurrentTracks(), code)) { say(App.t(R.string.player_lang_now, name), 2500); return; }
        WebActivity page = WebActivity.active;
        if (page != null && !getIntent().hasExtra("mime")) {
            Map<String, String> m = subDub();
            for (String l : m.keySet()) if (Lang.names(l, code, animePage())) {
                String[] v = page.audios.get(m.get(l));
                if (v != null && !v[1].isEmpty()) say(App.t(R.string.player_lang_now, name), 2500);   // the page says it plays already
                else { page.audioTriedAt = String.valueOf(page.web.getUrl()); switchSubDub(l, m.get(l)); }
                return;
            }
            for (Map.Entry<String, String[]> e : page.servers.entrySet()) if (Lang.names(e.getValue()[0], code, animePage())) {
                if (!e.getValue()[1].isEmpty()) { say(App.t(R.string.player_lang_now, name), 2500); return; }
                page.audioTriedAt = String.valueOf(page.web.getUrl());
                carryMs = player.getCurrentPosition();
                carryAt = SystemClock.elapsedRealtime();
                page.switchServer(e.getKey());
                finish();
                return;
            }
        }
        if (!canHunt()) { say(App.t(R.string.player_lang_only_here, name), 6000); return; }
        hunt(code, false);
    }

    /** The stream's track in this language plays from now on; false when it has none. */
    boolean playTrack(Tracks tracks, String code) {
        for (Tracks.Group g : tracks.getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO) for (int i = 0; i < g.length; i++) {
            androidx.media3.common.Format f = g.getTrackFormat(i);
            if (!g.isTrackSupported(i) || !Lang.track(f.language, f.label, code)) continue;
            if (!g.isTrackSelected(i)) player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).addOverride(new TrackSelectionOverride(g.getMediaTrackGroup(), i)).build());
            return true;
        }
        return false;
    }

    /** The title was made in this language, as far as the catalog says: then a stream without a word of it is in it. Off the main thread. */
    static boolean made(Catalog.Title t, String code) {
        if (t.anime) return code.equals("ja");
        String l = t.lang.isEmpty() ? ForYou.language(t.id, t.country) : t.lang;
        return l.isEmpty() ? code.equals("en") : Lang.code(l).equals(code);   // most of the catalog is in English, and says nothing of it
    }

    String soundless = "";   // the stream that was looked into for having no sound

    /**
     * A film without sound: none came, or none this device can decode. Its page may have asked for the sound apart; else another site
     * gets its turn while there is one. True when it is looked into.
     */
    boolean soundless(Tracks tracks) {
        boolean picture = false, listed = false;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() == C.TRACK_TYPE_AUDIO && g.isSupported()) { Log.i(TAG, "sound " + g.getTrackFormat(0).sampleMimeType); return false; }
            picture |= g.getType() == C.TRACK_TYPE_VIDEO;
            listed |= g.getType() == C.TRACK_TYPE_AUDIO;
        }
        if (!picture || recovering || getIntent().hasExtra("mime") || getIntent().getBooleanExtra("live", false) || soundless.equals(streamUrl)) return false;
        String url = soundless = streamUrl;
        Log.w(TAG, (listed ? "no decoder for the sound of " : "no sound in ") + url);
        WebActivity page = WebActivity.active;
        boolean apart = !listed && !getIntent().getBooleanExtra("dash", false) && !getIntent().getBooleanExtra("progressive", false) && page != null && page.web != null && page.sniffer.knows(url);
        if (!apart) { App.main.post(() -> noSound(url)); return true; }
        Sniffer.Hit hit = new Sniffer.Hit(url, false, new HashMap<>(streamHeaders));
        String ua = streamUa, at = getIntent().getStringExtra("pageUrl");
        App.io.execute(() -> {
            Probe.Whole w = Resolver.whole(page.sniffer, hit, ua, at);
            Sniffer.Hit film = ((Sniffer.Hit) w.stream.tag).with(w.audio);
            App.main.post(() -> {
                if (isFinishing() || player == null || !url.equals(streamUrl)) return;
                if (film.audio.isEmpty() && film.url.equals(url)) { noSound(url); return; }
                Log.i(TAG, "its sound is at " + (film.audio.isEmpty() ? film.url : film.audio));
                Resolver.Found f = playing();
                f.hit = film;
                f.headers = WebActivity.streamHeaders(film, ua, at);
                if (player.getPlaybackState() != Player.STATE_IDLE) lastPos = player.getCurrentPosition();
                moveTo(f, false);
            });
        });
        return true;
    }

    private void noSound(String url) {
        if (isFinishing() || player == null || recovering || !url.equals(streamUrl)) return;
        if (App.prefs.getBoolean("autoSwitch", true) && (before != null && movedFor != null || warmSpare() != null || finder != null || WebActivity.hasRunner(titleId()))) recover(Recovery.Trouble.BAD_DATA);
        else say(App.t(R.string.player_no_audio), 4000);
    }

    /** A stream began: the language you set, also when its tracks carry only a name; else other sites are looked at, unless you said no for this title. */
    void startLanguage(Tracks tracks) {
        String code = setLanguage();
        boolean audio = false;
        for (Tracks.Group g : tracks.getGroups()) audio |= g.getType() == C.TRACK_TYPE_AUDIO;
        if (languageDone || !audio) return;
        languageDone = true;
        if (getIntent().hasExtra("rankKey")) WebActivity.siteSpeaks(getIntent().getStringExtra("rankKey"), languages(tracks));   // sites with several go first
        java.util.Set<String> heard = new java.util.HashSet<>();
        for (Tracks.Group g : tracks.getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO) for (int i = 0; i < g.length; i++) {
            String c = Lang.code(g.getTrackFormat(i).language);
            if (c.isEmpty()) heard.addAll(Lang.named(g.getTrackFormat(i).label, false)); else heard.add(c);
        }
        if (getIntent().hasExtra("rankKey") && movedFor == null) WebActivity.siteHeard(getIntent().getStringExtra("rankKey"), heard);
        if (code.isEmpty() || playTrack(tracks, code) || !canHunt()) return;
        WebActivity page = WebActivity.active;
        if (page != null) for (Map<String, String[]> list : java.util.Arrays.asList(page.audios, page.servers))
            for (String[] v : list.values()) if (!v[1].isEmpty() && Lang.names(v[0], code, animePage())) return;   // the page says this is it
        String key = titleId() + " " + getIntent().getIntExtra("season", 0) + " " + getIntent().getIntExtra("episode", 0) + " " + code;
        if (movedFor != null || !App.prefs.getBoolean("autoSwitch", true) || (titleId() + " " + code).equals(App.prefs.getString("huntNot", "")) || !hunted.add(key)) return;
        Catalog.Title t = WebActivity.lineTitle;
        boolean silent = heard.isEmpty(), english = heard.size() == 1 && heard.contains("en");   // many films are marked as English by mistake; anime is dubbed a lot
        App.io.execute(() -> {
            if ((silent || english && !t.anime) && made(t, code)) return;
            App.main.postDelayed(() -> { if (!isFinishing() && hunting == null && !recovering && languageDone) hunt(code, true); }, 1500);
        });
    }

    /** `auto`: looked for without being asked; on a paid line (mobile data) then only the likeliest sites. */
    void hunt(String code, boolean auto) {
        hunted.add(titleId() + " " + getIntent().getIntExtra("season", 0) + " " + getIntent().getIntExtra("episode", 0) + " " + code);
        WebActivity page = WebActivity.active;
        boolean listed = page != null && (!page.audios.isEmpty() || !page.servers.isEmpty());   // this page's buttons were looked at
        int season = getIntent().getIntExtra("season", 0), episode = getIntent().getIntExtra("episode", 0);
        huntLine = WebActivity.languageLine(this, titleId(), code, listed ? getIntent().getStringExtra("rankKey") : null);
        huntLine.removeIf(i -> Resolver.lacks(i, season, episode, code));   // those that have just said no
        android.net.ConnectivityManager net = getSystemService(android.net.ConnectivityManager.class);
        if (auto && net.isActiveNetworkMetered() && huntLine.size() > 6) huntLine = new ArrayList<>(huntLine.subList(0, 6));
        huntAgain.clear();
        huntPerson.clear();
        huntSlow = null;
        huntSecond = false;
        huntAll = huntLine.size();
        hunting = code;
        if (finder != null && finderForLater) { finder.cancel(); finder = null; }   // one page at a time
        huntNext();
    }

    private final Runnable huntMore = this::huntNext;

    /** Opens the next sites, as many as there is memory for; the film comes first: while it waits for more, none is opened beside it. */
    private void huntNext() {
        App.main.removeCallbacks(huntMore);
        if (isFinishing() || player == null || hunting == null) return;
        boolean waits = player.getPlaybackState() == Player.STATE_BUFFERING && player.getPlayWhenReady();
        int room = Resolver.roomForTwo() ? Resolver.roomBehind() : 1;
        while (!waits && hunters.size() < room && !huntLine.isEmpty()) look(huntLine.remove(0));
        if (!hunters.isEmpty() || !huntLine.isEmpty()) {
            searchPill();
            if (!huntLine.isEmpty()) App.main.postDelayed(huntMore, 2000);   // there may be room by then
            return;
        }
        if (huntSlow != null) { huntFound(huntSlow); return; }
        if (!huntSecond && !huntAgain.isEmpty()) {
            huntSecond = true;
            huntLine.addAll(huntAgain);
            huntAgain.clear();
            huntNext();
            return;
        }
        String name = Home.audioLanguageName(hunting), none = App.t(R.string.player_lang_none, name);
        if (!huntPerson.isEmpty()) none += ". " + App.t(R.string.player_lang_person, String.join(", ", huntPerson));
        hunting = null;
        quiet();
        searchPill();
        if (player.getPlaybackState() == Player.STATE_IDLE) { player.prepare(); player.play(); }
        say(none, huntPerson.isEmpty() ? 6000 : 9000);
        refreshChips();
    }

    private void look(Intent site) {
        if (!Resolver.roomForTwo() && player.getPlaybackState() != Player.STATE_IDLE) { lastPos = player.getCurrentPosition(); player.stop(); }   // little memory: the film waits
        Resolver[] me = {null};
        Resolver r = me[0] = new Resolver(this, (android.view.ViewGroup) surface.getParent(), site, getIntent().getIntExtra("season", 0), getIntent().getIntExtra("episode", 0), false, new Resolver.Done() {
            @Override public void found(Resolver.Found f) {
                hunters.remove(me[0]);
                if (player == null || isFinishing() || hunting == null) { quiet(); return; }
                if (f.test.verdict == Probe.Verdict.SLOW) { if (huntSlow == null) huntSlow = f; huntNext(); return; }
                huntFound(f);
            }

            @Override public void failed(String why) {   // says nothing about the site: it may be fine, only not in this language
                hunters.remove(me[0]);
                if (why.equals(Resolver.PERSON)) huntPerson.add(String.valueOf(site.getStringExtra("site")));
                else if (!why.startsWith("not in ") && !huntSecond) huntAgain.add(site);
                huntNext();
            }
        });
        r.want = hunting;
        r.anime = getIntent().getBooleanExtra("anime", false);
        r.trusted = site.getBooleanExtra("trusted", false);
        r.news = this::searchPill;
        hunters.add(r);
        r.start();
        refreshChips();
    }

    /** The film moves to the site that has it in the language. */
    private void huntFound(Resolver.Found f) {
        String code = hunting, name = Home.audioLanguageName(code);
        stopHunt();
        if (before == null) {
            before = playing();
            beforeLists.clear();
            WebActivity page = WebActivity.active;
            if (page != null) for (Map<String, String[]> l : java.util.Arrays.asList(page.servers, page.qualities, page.audios)) beforeLists.add(new java.util.LinkedHashMap<>(l));
        }
        if (player.getPlaybackState() != Player.STATE_IDLE) lastPos = player.getCurrentPosition();
        movedFor = code;
        moveTo(f, true, false);
        say(App.t(R.string.player_lang_from, name, f.site()), 5000);
    }

    void stopHunt() {
        App.main.removeCallbacks(huntMore);
        List<Resolver> all = new ArrayList<>(hunters);
        hunters.clear();
        for (Resolver r : all) r.cancel();
        if (!all.isEmpty()) quiet();
        hunting = null;
        huntSlow = null;
        huntLine.clear();
        searchPill();
    }

    // ---- the pill at the top while other sites are asked for your language: which ones, and how far each is ----

    LinearLayout pill;
    TextView pillHead, pillSites;

    void buildPill(FrameLayout root) {
        pill = new LinearLayout(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(14), dp(6), dp(4), dp(6));
        pill.setBackground(Home.rounded(0xE61C1717, dp(26)));
        pill.addView(new Home.Spinner(this), new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), 0, dp(6), 0);
        for (boolean head : new boolean[]{true, false}) {
            TextView t = new TextView(this);
            t.setTextColor(head ? Color.WHITE : 0xFFDDD8D8);
            t.setTextSize(head ? 14 : 12);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (head) { t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); pillHead = t; } else pillSites = t;
            words.addView(t);
        }
        pill.addView(words, new LinearLayout.LayoutParams(-2, -2, 1));
        ImageView stop = new ImageView(this);
        stop.setImageResource(R.drawable.ic_p_close);
        stop.setColorFilter(Color.WHITE);
        stop.setPadding(dp(12), dp(12), dp(12), dp(12));
        stop.setContentDescription(App.t(R.string.player_lang_stop_short));
        stop.setOnClickListener(v -> noMoreHunt());
        if (!App.tv) pill.addView(stop, new LinearLayout.LayoutParams(dp(44), dp(44)));   // with a remote: the row in the audio list
        pill.setVisibility(View.GONE);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        at.topMargin = dp(64);
        at.leftMargin = at.rightMargin = dp(16);
        root.addView(pill, at);
    }

    void searchPill() {
        if (pill == null) return;
        if (hunting == null || inPip) { pill.setVisibility(View.GONE); return; }
        List<String> sites = new ArrayList<>();
        String name = Home.audioLanguageName(hunting);
        for (Resolver r : hunters) {
            int words = r.stage.equals("waiting") ? R.string.player_find_waiting : r.stage.equals("testing") ? R.string.player_find_testing : r.stage.equals("check") ? R.string.player_find_check : R.string.player_find_opening;
            sites.add(r.from.getStringExtra("site") + ": " + (r.stage.equals("asking") ? App.t(R.string.player_find_asking, name) : App.t(words)));
        }
        int begun = Math.max(0, huntAll - huntLine.size() - huntAgain.size() * (huntSecond ? 1 : 0));
        pillHead.setText(App.t(R.string.player_find_head, name, Math.min(begun, huntAll), huntAll));
        pillSites.setText(String.join("   \u00B7   ", sites));
        pillSites.setVisibility(sites.isEmpty() ? View.GONE : View.VISIBLE);
        pill.setVisibility(View.VISIBLE);
    }

    /** You said no: the title stays as it is, also its next episodes. */
    void noMoreHunt() {
        App.prefs.edit().putString("huntNot", titleId() + " " + setLanguage()).apply();
        stopHunt();
        if (player != null && player.getPlaybackState() == Player.STATE_IDLE) { player.prepare(); player.play(); }
        refreshChips();
    }

    /** What plays now, to come back to. */
    Resolver.Found playing() {
        Intent in = getIntent();
        Resolver.Found f = new Resolver.Found();
        f.from = WebActivity.open(this, in.getStringExtra("site"), String.valueOf(in.getStringExtra("siteUrl")), in.getStringExtra("pageUrl"));
        f.headers = new java.util.HashMap<>(streamHeaders);
        f.hit = new Sniffer.Hit(streamUrl, in.getBooleanExtra("dash", false), in.getBooleanExtra("progressive", false), f.headers)
            .with(in.getStringArrayListExtra("audio") == null ? new ArrayList<>() : in.getStringArrayListExtra("audio"));
        f.subs = in.getStringArrayListExtra("subs") == null ? new ArrayList<>() : new ArrayList<>(in.getStringArrayListExtra("subs"));
        f.subLabels = in.getStringExtra("subLabels");
        f.pageUrl = in.getStringExtra("pageUrl");
        f.pageTitle = in.getStringExtra("pageTitle");
        f.ms = in.getLongExtra("foundMs", 0);
        return f;
    }

    /** The rows under an audio list: other languages; stop looking; back to the stream it came from. */
    void languageRows(List<String> labels, List<Runnable> acts) {
        if (hunting != null) {
            labels.add(App.t(R.string.player_lang_stop, Home.audioLanguageName(hunting)));
            acts.add(this::noMoreHunt);
        }
        if (before != null) {
            labels.add(App.t(R.string.player_lang_back, before.site()));
            acts.add(() -> {
                Resolver.Found f = before;
                noMoreHunt();
                movedFor = null;
                lastPos = player.getCurrentPosition();
                before = null;
                moveTo(f, true, false);
                WebActivity page = WebActivity.active;
                if (page != null && beforeLists.size() == 3) { page.servers.putAll(beforeLists.get(0)); page.qualities.putAll(beforeLists.get(1)); page.audios.putAll(beforeLists.get(2)); }
                refreshChips();
            });
        }
        labels.add(App.t(R.string.player_lang_other));
        acts.add(this::pickAudioLanguage);
    }

    /**
     * Playback settings: every choice in one list, also the ones whose button is hidden because the stream has a single option
     * (one quality, one audio track). Each row says what is set now.
     */
    void playbackSettings() {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        androidx.media3.common.Format vf = player.getVideoFormat(), af = player.getAudioFormat();
        String q = vf == null ? App.t(R.string.player_auto) : qualityLabel(vf.height, vf.frameRate > 0 ? vf.frameRate : measuredFps) + (vf.bitrate > 0 ? "  \u00B7  " + mbps(vf.bitrate) : "");
        labels.add(App.t(R.string.player_quality) + "   " + q);
        acts.add(this::pickQuality);
        labels.add(App.t(R.string.player_qmode) + "   " + App.t(QUALITY_MODES[qualityModeNow()]));
        acts.add(() -> {
            String[] names = new String[QUALITY_MODES.length];
            for (int i = 0; i < names.length; i++) names[i] = App.t(QUALITY_MODES[i]) + (i == qualityModeNow() ? "  \u2713" : "");
            sheet(App.t(R.string.player_qmode), names, (d, i) -> {
                App.prefs.edit().putInt("qualityMode", i).apply();
                player.setTrackSelectionParameters(qualityMode(player.getTrackSelectionParameters().buildUpon()).build());
                say(App.t(QUALITY_MODES[i]));
            });
        });
        labels.add(App.t(R.string.home_max_quality) + "   " + heightLabel(maxHeight(this)));
        acts.add(() -> {
            String[] names = new String[QUALITY_CAPS.length];
            int set = App.prefs.getInt("maxQuality", 0);
            for (int i = 0; i < names.length; i++) names[i] = (QUALITY_CAPS[i] == 0 ? App.t(R.string.home_auto_value, heightLabel(autoMaxHeight(this))) : heightLabel(QUALITY_CAPS[i])) + (QUALITY_CAPS[i] == set ? "  \u2713" : "");
            sheet(App.t(R.string.home_max_quality), names, (d, i) -> {
                App.prefs.edit().putInt("maxQuality", QUALITY_CAPS[i]).apply();
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setMaxVideoSize(Integer.MAX_VALUE, maxHeight(this)).build());
            });
        });
        labels.add(App.t(R.string.player_audio) + "   " + (af == null ? "" : labelOf(af, R.string.player_audio_n, 1) + (af.sampleMimeType != null ? "  \u00B7  " + codecName(af.sampleMimeType) : "")));
        acts.add(this::pickAudio);
        labels.add(App.t(R.string.home_audio_language) + "   " + Home.audioLanguageName(App.prefs.getString("audioLang", "")));
        acts.add(this::pickAudioLanguage);
        labels.add(App.t(R.string.player_subtitles));
        acts.add(() -> pickTrack(player.getCurrentTracks(), C.TRACK_TYPE_TEXT, App.t(R.string.player_subtitles), true));
        if (!player.isCurrentMediaItemLive()) {
            labels.add(App.t(R.string.player_speed_now, speedLabel(player.getPlaybackParameters().speed)));
            acts.add(this::pickSpeed);
        }
        labels.add(App.t(R.string.player_zoom_now, zoomName(zoom)));
        acts.add(this::cycleZoom);
        labels.add(App.t(R.string.player_sound_boost_now, boostLabel(boost), voice == 0 ? App.t(R.string.player_off) : String.valueOf(voice)));
        acts.add(() -> audioPanel(this, () -> boost, v -> { boost = v; applyBoost(true); refreshChips(); }, () -> voice, v -> { voice = v; applyBoost(true); }, () -> { }));
        WebActivity page = WebActivity.active;
        if (page != null && !getIntent().hasExtra("mime") && !page.servers.isEmpty()) {
            labels.add(App.t(R.string.player_servers));
            acts.add(this::pickServer);
        }
        sheetAgain = this::playbackSettings;
        sheet(App.t(R.string.player_settings), labels.toArray(new String[0]), (d, i) -> acts.get(i).run());
    }

    static String codecName(String mime) {
        switch (mime) {
            case MimeTypes.AUDIO_AAC: return "AAC";
            case MimeTypes.AUDIO_AC3: return "Dolby Digital";
            case MimeTypes.AUDIO_E_AC3: return "Dolby Digital+";
            case MimeTypes.AUDIO_E_AC3_JOC: return "Dolby Atmos";
            case MimeTypes.AUDIO_DTS: return "DTS";
            case MimeTypes.AUDIO_OPUS: return "Opus";
            case MimeTypes.AUDIO_MPEG: return "MP3";
            case MimeTypes.AUDIO_FLAC: return "FLAC";
            default: return mime.substring(mime.indexOf('/') + 1).toUpperCase(Locale.ROOT);
        }
    }

    /** `more`: rows after the stream's own tracks, the page's other languages (label -> key), picked like Sub / Dub (the page reloads). */
    void pickTrack(Tracks tracks, int type, String name, boolean canOff, Map<String, String> more) {
        List<String> labels = new ArrayList<>(), plain = new ArrayList<>(), langs = new ArrayList<>();   // plain, langs: the same rows without the check mark, for remembering the pick
        List<Integer> nums = new ArrayList<>();
        List<TrackSelectionOverride> picks = new ArrayList<>();
        if (canOff) { labels.add(App.t(R.string.player_off)); picks.add(null); plain.add(""); langs.add(""); nums.add(0); }
        int n = 0;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != type) continue;
            TrackGroup tg = g.getMediaTrackGroup();
            for (int t = 0; t < g.length; t++) {
                if (!g.isTrackSupported(t)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(t);
                String label = labelOf(f, type == C.TRACK_TYPE_TEXT ? R.string.player_subs_n : R.string.player_audio_n, ++n);
                labels.add(label + (g.isTrackSelected(t) ? "  ✓" : ""));
                picks.add(new TrackSelectionOverride(tg, t));
                plain.add(label);
                langs.add(f.language == null ? "" : f.language);
                nums.add(n);
            }
        }
        int moreAt = labels.size();
        List<String> moreLabels = more == null ? new ArrayList<>() : new ArrayList<>(more.keySet());
        labels.addAll(moreLabels);
        boolean search = type == C.TRACK_TYPE_TEXT && canSearchSubs();
        int langAt = labels.size();
        List<Runnable> langActs = new ArrayList<>();
        if (type == C.TRACK_TYPE_AUDIO) languageRows(labels, langActs);
        if (!search && (labels.isEmpty() || (canOff && labels.size() == 1))) { say(App.t(type == C.TRACK_TYPE_TEXT ? R.string.player_no_subs : R.string.player_no_audio)); return; }
        int searchAt = search ? labels.size() : -1;
        if (search) labels.add(App.t(R.string.player_search_subs));
        int syncAt = type == C.TRACK_TYPE_TEXT && syncCues != null ? labels.size() : -1;
        if (syncAt >= 0) labels.add(App.t(R.string.player_subs_sync));
        int positionAt = type == C.TRACK_TYPE_TEXT ? labels.size() : -1;
        if (positionAt >= 0) labels.add(App.t(R.string.home_tab_settings));   // size, position, color, background, timing
        sheet(name, labels.toArray(new String[0]), (d, i) -> {
            if (i >= moreAt && i < moreAt + moreLabels.size()) { String l = moreLabels.get(i - moreAt); switchSubDub(l, more.get(l)); return; }
            if (i >= langAt && i < langAt + langActs.size()) { langActs.get(i - langAt).run(); return; }
            if (i == searchAt) { searchSubs(); return; }
            if (i == syncAt) { syncNow(); return; }
            if (i == positionAt) { subtitleStyle(); return; }
            // Off keeps a file or track picked before from coming back; a track of the stream replaces a file; either way the next resume does the same
            if (type == C.TRACK_TYPE_TEXT) subtitleRequest++;
            if (type == C.TRACK_TYPE_TEXT) for (String k : subKeys(false)) {
                Subs.remember(k, null);
                Subs.rememberTrack(k, picks.get(i) == null ? null : langs.get(i), plain.get(i), nums.get(i));
            }
            androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(type);
            if (picks.get(i) == null) b.setTrackTypeDisabled(type, true); else b.setTrackTypeDisabled(type, false).addOverride(picks.get(i));
            player.setTrackSelectionParameters(b.build());
            if (type == C.TRACK_TYPE_TEXT) syncFor(picks.get(i) == null ? null : picks.get(i).mediaTrackGroup.getFormat(picks.get(i).trackIndices.get(0)));
            // A language picked for the audio becomes the one every next video starts in, when it has it
            if (type == C.TRACK_TYPE_AUDIO && picks.get(i) != null) {
                String lang = picks.get(i).mediaTrackGroup.getFormat(picks.get(i).trackIndices.get(0)).language;
                if (lang != null && !lang.isEmpty() && !lang.equals("und")) App.prefs.edit().putString("audioLang", lang).apply();
            }
        });
    }

    // ---- seasons and episodes ----

    /** {season, episode} of what is playing: what the page's URL or title say, else what the catalog screen passed; null for a movie. */
    int[] pageEpisode() {
        Intent in = getIntent();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("S(\\d+) E(\\d+)|E(\\d+)")
            .matcher(History.episode(String.valueOf(in.getStringExtra("pageUrl")), String.valueOf(in.getStringExtra("pageTitle"))));
        if (m.find()) return new int[]{m.group(1) != null ? Integer.parseInt(m.group(1)) : 1, Integer.parseInt(m.group(1) != null ? m.group(2) : m.group(3))};
        int s = in.getIntExtra("season", 0), e = in.getIntExtra("episode", 0);
        return s > 0 || e > 0 ? new int[]{s, e} : null;
    }

    String epText = "";   // "Season 1 · Episode 3", first on the line under the title

    void episodeLine() {
        int[] pe = pageEpisode();
        epText = pe == null ? "" : pe[0] > 0 ? App.t(R.string.player_season_episode, pe[0], pe[1]) : App.t(R.string.player_episode, pe[1]);
        refreshChips();
    }

    /**
     * Every menu of the player: a panel on the right edge (along the bottom on an upright phone), so the picture stays in view.
     * A row reads "name   value"; the one in use has a tick. Rows are the old lists' texts: "Speed · 1x", "720p  ✓".
     */
    void sheet(String title, CharSequence[] items, android.content.DialogInterface.OnClickListener pick) {
        sheet(title, items, null, pick);
    }

    Runnable openedFrom;   // the list whose row is being picked: a list that opens now goes back to it
    Runnable sheetAgain;   // how the next list is made afresh (its rows say what is set now); null: with the same rows

    /** icons: one drawable id per item (0: none), drawn before its words. */
    void sheet(String title, CharSequence[] items, int[] icons, android.content.DialogInterface.OnClickListener pick) {
        // Back (the arrow, and the key) out of a list that was opened from another one: to that one
        Runnable parent = openedFrom, self = sheetAgain;
        sheetAgain = null;
        Runnable again = () -> { openedFrom = parent; if (self != null) self.run(); else sheet(title, items, icons, pick); openedFrom = null; };
        android.app.Dialog d = new android.app.Dialog(this) {
            @Override public void onBackPressed() { dismiss(); if (parent != null) parent.run(); }
        };
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(12), 0, dp(10));
        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(0xFFA1A1AB);
        head.setTextSize(14);
        head.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        View bar = Popup.head(this, head, d::onBackPressed);
        bar.setPadding(dp(14), 0, dp(22), 0);
        box.addView(bar);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        View first = null;
        java.util.regex.Pattern two = java.util.regex.Pattern.compile("^(.*?)(?:\\s+\u00B7\\s+|:\\s+)(.*)$");
        for (int i = 0; i < items.length; i++) {
            final int n = i;
            String text = items[i].toString();
            boolean on = text.endsWith("\u2713");
            text = text.replaceAll("\\s*\u2713$", "");
            java.util.regex.Matcher m = two.matcher(text);
            boolean split = m.matches();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(46));
            row.setPadding(dp(14), dp(6), dp(12), dp(6));
            if (icons != null && icons[i] != 0) {
                ImageView lead = new ImageView(this);
                lead.setImageResource(icons[i]);
                lead.setColorFilter(on ? Home.ACCENT : 0xFFA1A1AB);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(22), dp(22));
                ll.rightMargin = dp(14);
                row.addView(lead, ll);
            }
            TextView name = new TextView(this);
            name.setText(split ? m.group(1) : text);
            name.setTextColor(on ? Home.ACCENT : Color.WHITE);
            name.setTextSize(15);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            if (split) {
                TextView value = new TextView(this);
                value.setText(m.group(2));
                value.setTextColor(0xFFA1A1AB);
                value.setTextSize(14);
                value.setPadding(dp(10), 0, 0, 0);
                row.addView(value);
            }
            if (on) {
                ImageView tick = new ImageView(this);
                tick.setImageResource(R.drawable.ic_p_check);
                tick.setColorFilter(Home.ACCENT);
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(20), dp(20));
                tl.leftMargin = dp(10);
                row.addView(tick, tl);
            }
            android.graphics.drawable.StateListDrawable st = new android.graphics.drawable.StateListDrawable();
            GradientDrawable focused = Home.rounded(0x29FFFFFF, dp(10));
            focused.setStroke(dp(2), Color.WHITE);
            st.addState(new int[]{android.R.attr.state_focused}, focused);
            st.addState(new int[]{android.R.attr.state_pressed}, Home.rounded(0x1FFFFFFF, dp(10)));
            row.setBackground(st);
            row.setFocusable(true);
            row.setDefaultFocusHighlightEnabled(false);
            row.setOnClickListener(v -> { d.dismiss(); openedFrom = again; pick.onClick(d, n); openedFrom = null; if (App.tv) App.main.postDelayed(this::backToVideo, 150); });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.setMargins(dp(8), dp(1), dp(8), dp(1));
            list.addView(row, rp);
            if (first == null || on) first = row;
        }
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.addView(list);
        box.addView(sc, wide ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(-1, -2));
        d.setContentView(box);
        android.view.Window w = d.getWindow();
        // A sheet of glass a little in from the edges: the system blurs the film under it (where it can: Glass.window)
        Glass.window(w, dp(22));
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setGravity(wide ? Gravity.RIGHT | Gravity.CENTER_VERTICAL : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        android.view.View all = getWindow().getDecorView();
        w.setLayout(wide ? dp(340) : all.getWidth() - dp(20), wide ? all.getHeight() - dp(24) : -2);
        android.view.WindowManager.LayoutParams at = w.getAttributes();
        if (wide) at.x = dp(12) + cutRight; else at.y = dp(10);
        w.setAttributes(at);
        w.setDimAmount(0.2f);
        d.show();
        if (first != null) { View f = first; f.post(f::requestFocus); }
    }

    /**
     * TV, after a pick in a list (a quality, a server, a speed...): back to the video, the controls hidden, as TV players do. Not when the pick
     * opened another list or panel (it has the focus then); Back out of a list still returns to its button.
     */
    void backToVideo() {
        if (isFinishing() || panel != null || !hasWindowFocus()) return;
        hideControls();   // rowFocus(false) takes the focus off the buttons; the next key acts on the video
    }

    /** More: the settings changed less often, each with its value now. */
    void more() {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        List<Integer> icons = new ArrayList<>();
        labels.add(App.t(R.string.player_settings));
        acts.add(this::playbackSettings);
        icons.add(R.drawable.ic_p_quality);
        if (downloadInMore) { labels.add(App.t(R.string.player_download)); acts.add(this::confirmDownload); icons.add(R.drawable.ic_download); }
        icons.add(R.drawable.ic_p_volume);
        labels.add(App.t(R.string.player_sound_boost_now, boostLabel(boost), voice == 0 ? App.t(R.string.player_off) : String.valueOf(voice)));
        acts.add(() -> audioPanel(this, () -> boost, v -> { boost = v; applyBoost(true); refreshChips(); }, () -> voice, v -> { voice = v; applyBoost(true); }, () -> { }));
        if (canDownload()) {
            labels.add(App.t(R.string.player_downloads));
            acts.add(() -> startActivity(new android.content.Intent(this, DownloadsActivity.class)));
            icons.add(R.drawable.ic_download);
        }
        String imdb = getIntent().getStringExtra("imdb");
        if (imdb != null && imdb.startsWith("tt") && !getIntent().hasExtra("mime")) {
            labels.add(App.t(R.string.player_more_like));
            acts.add(this::moreShelf);
            icons.add(R.drawable.ic_sparkle);
        }
        labels.add(App.t(R.string.player_zoom_now, zoomName(zoom)));
        acts.add(this::cycleZoom);
        icons.add(R.drawable.ic_p_zoom);
        labels.add(App.t(R.string.player_debug_now, App.t(debugOn ? R.string.player_on : R.string.player_off)));
        acts.add(() -> setDebug(!debugOn));
        icons.add(R.drawable.ic_info);
        if (!player.isCurrentMediaItemLive()) {
            labels.add(App.t(R.string.player_restart));
            acts.add(() -> { player.seekTo(0); player.play(); say(App.t(R.string.player_from_start)); });
            icons.add(R.drawable.ic_p_restart);
        }
        if (!getIntent().hasExtra("mime") && getIntent().hasExtra("pageUrl") && WebActivity.active != null) {   // came from a site's page
            labels.add(App.t(R.string.player_site_player));
            acts.add(() -> {
                // this site only: the others keep AnantPlayer (the page's Menu turns it back on here)
                WebActivity page = WebActivity.active;
                if (page != null) WebActivity.sitePlayerOnly(page.siteKey(), true);
                Toast.makeText(this, App.t(R.string.player_site_player_toast), Toast.LENGTH_LONG).show();
                setResult(RESULT_SITE, new android.content.Intent().putExtra("at", player.isCurrentMediaItemLive() ? 0 : player.getCurrentPosition()));
                finish();
            });
            icons.add(R.drawable.ic_language);
        }
        labels.add(App.t(R.string.player_home));
        acts.add(() -> { if (getIntent().getBooleanExtra("adult", false)) Home.goMature(this); else Home.goHome(this); });
        icons.add(R.drawable.ic_p_home);
        int[] ids = new int[icons.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = icons.get(i);
        sheetAgain = this::more;
        sheet(App.t(R.string.player_more), labels.toArray(new String[0]), ids, (d, i) -> acts.get(i).run());
    }

    // ---- Download ----

    /** A page's movie, series or anime (not a live channel, not an IPTV stream, not something already on the device). */
    boolean canDownload() {
        String url = String.valueOf(getIntent().getStringExtra("url"));
        return player != null && !player.isCurrentMediaItemLive() && !getIntent().hasExtra("mime") && url.matches("(?i)https?://.*");
    }

    /** The file name: "Movie (2024)", or "Show - S01E02 - Episode title" when the episode is known. */
    String downloadName() {
        String show = title.getText().toString();
        int[] pe = pageEpisode();
        if (seriesInfo != null && pe != null) {
            String ep = String.format(java.util.Locale.ROOT, "S%02dE%02d", pe[0], pe[1]), epTitle = "";
            for (Catalog.Episode e : seriesInfo.episodes) if (e.season == pe[0] && e.number == pe[1]) epTitle = e.title;
            return show + " - " + ep + (epTitle.isEmpty() ? "" : " - " + epTitle);
        }
        WebActivity page = WebActivity.active;
        String year = page != null && page.show != null ? String.valueOf(page.show.year) : "";
        return show + (year.matches("\\d{4}.*") ? " (" + year.substring(0, 4) + ")" : "");
    }

    /**
     * The Download button: looks at the stream first (so the quality and the extension are the real ones), then says which file will be
     * written, and where, before anything starts.
     */
    void confirmDownload() {
        String url = String.valueOf(getIntent().getStringExtra("url")), headers = getIntent().getStringExtra("headers"), base = downloadName();
        boolean dash = getIntent().getBooleanExtra("dash", false);
        androidx.media3.common.Format vf = player.getVideoFormat();
        int playing = vf == null ? 0 : vf.height;   // when the playlist does not say how tall the picture is
        say(App.t(R.string.dl_checking));
        App.io.execute(() -> {
            Downloads.Plan plan = Downloads.plan(whole(url), headers, dash);
            if (plan.height == 0) plan.height = playing;
            runOnUiThread(() -> { if (plan.error != null) say(plan.error, 4000); else showConfirm(base, plan, null); });   // nothing is started for a stream that cannot be saved
        });
    }

    /**
     * The question itself. The file name and the folder lines can be pressed: each opens its choice and then asks again with the change.
     * custom: the name the user typed (the extension is added), or null for the one made from the title.
     */
    void showConfirm(String base, Downloads.Plan plan, String custom) {
        if (isFinishing()) return;
        String name = custom != null ? custom : Downloads.fileBase(base, plan.height);
        Runnable[] edits = {
            () -> Subs.pickName(this, name, n -> showConfirm(base, plan, n)),
            () -> Subs.pickFolder(this, () -> showConfirm(base, plan, custom))};
        Subs.ask(this, App.t(R.string.dl_confirm_title), new int[]{R.drawable.ic_movie, R.drawable.ic_folder},
            new String[]{name + "." + plan.ext, Downloads.folderPath()},
            R.drawable.ic_download, App.t(R.string.player_download), () -> download(name, plan),
            edits, new String[]{App.t(R.string.dl_name_change), App.t(R.string.dl_folder_change)});
    }

    void download(String base, Downloads.Plan plan) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !App.tv && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 77);   // so the progress shows in the notification shade
        Downloads.Item it = Downloads.enqueue(whole(getIntent().getStringExtra("url")), getIntent().getStringExtra("headers"), base, getIntent().getBooleanExtra("dash", false), plan);
        say(App.t(R.string.dl_added, it.name + "." + it.ext));
    }

    // ---- Skip intro, recap and credits ----

    /** Where the intro, recap and credits are (TheIntroDB, AniSkip), once the title is known. */
    void loadSkips() {
        WebActivity page = WebActivity.active;
        Catalog.Title t = seriesInfo != null ? seriesInfo : page != null ? page.show : null;
        if (t == null || skipsAsked || !getIntent().hasExtra("pageTitle")) return;
        int[] pe = pageEpisode();
        if (t.series() && pe == null) return;
        skipsAsked = true;
        App.io.execute(() -> {
            if (t.tmdb.isEmpty() && t.id.startsWith("tt")) Catalog.fill(t);   // the catalog's detail page has the TMDB id
            List<Skips.Part> found = Skips.find(t, pe == null ? 0 : pe[0], pe == null ? 0 : pe[1]);
            runOnUiThread(() -> skips = found);
        });
    }

    /**
     * Every half second: in an intro or recap, offer to skip it; in the credits (or the next-episode preview), offer the next
     * episode (only a press moves on), or to skip the credits when they don't run to the end.
     */
    void checkSkip() {
        if (player == null || inPip) return;   // the small window is just the picture
        long pos = player.getCurrentPosition(), dur = player.getDuration();
        Skips.Part now = null;
        int[] next = episodeStep(1);
        if (dur > 0 && dur != C.TIME_UNSET && panel == null) {
            for (Skips.Part p : skips) if (p.has(pos, dur) && !skipDone.contains(p)) { now = p; break; }
            // No credits known inside this copy (none timed, or the site's cut is shorter): the last 30 s of an episode count
            if (now == null && next != null && dur - pos < 30000) {
                boolean known = false;
                for (Skips.Part p : skips) if (p.closing() && p.usable(dur) && p.start < dur) known = true;
                if (!known) {
                    if (tail == null || tail.start != dur - 30000) tail = new Skips.Part("credits", dur - 30000, -1);
                    if (!skipDone.contains(tail)) now = tail;
                }
            }
        }
        boolean end = now != null && now.closing();
        if (now == null || (end && next == null && now.end < 0)) { skipShown = null; skipBtn.setVisibility(View.GONE); return; }
        skipShown = now;
        if (end && next != null) {
            skipBtn.setText(App.t(R.string.player_next_episode, next[0], next[1]));
        } else {
            // Settings, Skip intros: an intro or recap goes by itself (credits still ask: they may hide a scene)
            if (!end && App.prefs.getBoolean("autoSkip", false) && player.isPlaying()) {
                skipShown = now;
                pressSkip();
                say(App.t(now.kind.equals("recap") ? R.string.player_skipped_recap : R.string.player_skipped_intro));
                return;
            }
            skipBtn.setText(App.t(now.kind.equals("recap") ? R.string.player_skip_recap : end ? R.string.player_skip_credits : R.string.player_skip_intro));
        }
        if (skipBtn.getVisibility() != View.VISIBLE) {
            skipBtn.setVisibility(View.VISIBLE);
            if (!inRow() && panel == null) skipBtn.requestFocus();   // OK presses it
        }
    }

    void pressSkip() {
        Skips.Part p = skipShown;
        if (p == null || player == null) return;
        skipDone.add(p);
        skipBtn.setVisibility(View.GONE);
        int[] next = episodeStep(1);
        if (p.closing() && next != null) { playEpisode(next[0], next[1]); return; }
        // land after the intro, never a few seconds back in it (the usual seek snaps to the nearest key frame)
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.NEXT_SYNC);
        player.seekTo(p.end < 0 ? player.getDuration() : p.end);
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
    }

    // ---- Episodes, Next, Sub / Dub ----

    /** The series playing, with its episodes: the page's (opened from the catalog), else looked up by the page's title. Once, in the background. */
    void loadSeries() {
        WebActivity page = WebActivity.active;
        if (page == null || seriesInfo != null || !getIntent().hasExtra("pageTitle")) return;
        Catalog.Title known = page.show;
        if (known != null && !known.series()) return;
        if (known == null && pageEpisode() == null) return;   // a movie, or a page that doesn't say it is an episode
        String name = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")), String.valueOf(getIntent().getStringExtra("site")));
        App.io.execute(() -> {
            Catalog.Title t = known;
            if (t == null) {
                String id = Subs.imdbFor(name.replaceAll("(?i)\\b(S\\d+\\s*E\\d+|season \\d+|episode \\d+)\\b.*", "").trim(), true);
                if (id.isEmpty()) return;
                t = new Catalog.Title();
                t.id = id;
                t.type = "series";
                t.name = name;
            }
            if (t.episodes.isEmpty()) Catalog.fill(t);
            Catalog.Title done = t;
            runOnUiThread(() -> {
                if (isFinishing() || done.episodes.isEmpty()) return;
                seriesInfo = done;
                if (page.show == null) page.show = done;
                refreshChips();
                loadSkips();
            });
        });
    }

    /** The episode after (dir 1) or before (dir -1) the one playing, by season then number; null at either end or when unknown. */
    int[] episodeStep(int dir) {
        int[] pe = pageEpisode();
        if (seriesInfo == null || pe == null) return null;
        long now = Math.max(1, pe[0]) * 100000L + pe[1], best = 0;
        for (Catalog.Episode e : seriesInfo.episodes) {
            long k = e.season * 100000L + e.number;
            if ((k - now) * dir > 0 && (best == 0 || (k - best) * dir < 0)) best = k;
        }
        return best == 0 ? null : new int[]{(int) (best / 100000), (int) (best % 100000)};
    }

    /** Leave the player and let the page open that episode (WebActivity.openEpisode); its stream comes back here. */
    void playEpisode(int season, int episode) {
        WebActivity page = WebActivity.active;
        if (page == null) { finish(); return; }
        page.pendingEpisode = new int[]{season, episode};
        Toast.makeText(this, App.t(R.string.player_season_episode, season, episode), Toast.LENGTH_SHORT).show();
        finish();
    }

    int panelSeason;

    /** A series' episodes in the same strip as channels and movies: every season in order (a window of them around the one playing). */
    void episodesPanel() {
        if (seriesInfo == null) return;
        List<Catalog.Episode> all = seriesInfo.episodes;
        int[] pe = pageEpisode();
        int at = -1;
        for (int i = 0; i < all.size(); i++) if (pe != null && all.get(i).season == Math.max(1, pe[0]) && all.get(i).number == pe[1]) at = i;
        int from = Math.max(0, Math.min(Math.max(at, 0) - 20, all.size() - 60)), now = at;
        List<Catalog.Episode> list = all.subList(from, Math.min(all.size(), from + 60));
        shelf(App.t(R.string.player_episodes), list.size(), 2, i -> {
            Catalog.Episode e = list.get(i);
            return new String[]{"S" + e.season + " E" + e.number + (e.title.isEmpty() ? "" : "  " + e.title), e.thumb};
        }, i -> { if (i != now - from) playEpisode(list.get(i).season, list.get(i).number); }, at - from);
    }

    GradientDrawable pill(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(18));
        d.setColor(color);
        return d;
    }

    GradientDrawable rounded(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        d.setColor(color);
        return d;
    }

    /** `min`: the card's width in pixels (the picture is kept no bigger). */
    void loadStill(ImageView into, String url, int min) {
        String key = url + "@" + min;
        into.setTag(key);
        android.graphics.Bitmap hit = Home.images.get(key);
        if (hit != null) { into.setImageBitmap(hit); return; }
        Home.imagePool.execute(() -> {
            android.graphics.Bitmap b = Home.fetch(url, min);
            if (b == null) return;
            Home.images.put(key, b);
            runOnUiThread(() -> { if (key.equals(into.getTag())) into.setImageBitmap(b); });
        });
    }

    void closePanel() {
        if (panel == null) return;
        ((android.view.ViewGroup) panel.getParent()).removeView(panel);
        panel = null;
        bottomBar.setTranslationY(0);
        barShade(false);
        if (shelfOpen) { shelfOpen = false; showControls(); }   // the controls were held open for the strip: their timer runs again
    }

    /** Sub / Dub: the page's own choice (a dropdown or toggle that frame.js found: label -> its key), else Sub and Dub by the site's address (key ""). */
    Map<String, String> subDub() {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        WebActivity page = WebActivity.active;
        if (page == null) return out;
        if (page.audios.size() >= 2) for (Map.Entry<String, String[]> e : page.audios.entrySet()) out.put(e.getValue()[0], e.getKey());
        else if (page.show != null && page.show.anime && Sites.hasAudioLink(page.siteUrl) && pageEpisode() != null) {
            out.put("Sub", "");
            out.put("Dub", "");
        }
        return out;
    }

    /** The page's languages other than the one playing (its tracks are listed instead); null on anime or with none. */
    Map<String, String> otherPageLanguages() {
        if (animePage()) return null;
        Map<String, String> m = subDub();
        m.remove(subDubNow());
        // nor the ones the stream has as tracks under the same name (the site lists the stream's own languages too)
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO)
            for (int i = 0; i < g.length; i++) {
                androidx.media3.common.Format f = g.getTrackFormat(i);
                m.keySet().removeIf(k -> k.equalsIgnoreCase(String.valueOf(f.label)) || k.equalsIgnoreCase(labelOf(f, R.string.player_audio_n, 0)));
            }
        return m.isEmpty() ? null : m;
    }

    /** Sub / Dub is for anime: the title is anime, or (a site opened on its own) the site is in the Anime row. */
    boolean animePage() {
        WebActivity page = WebActivity.active;
        if (page == null) return false;
        if (page.show != null) return page.show.anime;
        List<Sites.Site> row = Sites.load().get(Cats.ANIME);
        return row != null && Sites.has(row, page.siteUrl);
    }

    /** The Sub / Dub (or language) playing: the page's selected one, else the one picked for this site before, else Sub (anime) or the page's first. */
    String subDubNow() {
        WebActivity page = WebActivity.active;
        if (page == null) return "";
        for (String[] v : page.audios.values()) if (!v[1].isEmpty()) return v[0];
        String want = App.prefs.getString("siteAudio:" + page.siteKey(), "");
        // the one picked on this site before only counts when this page offers it (else the badge said HIN on a page without Hindi)
        boolean offered = page.audios.isEmpty();
        for (String[] v : page.audios.values()) offered |= v[0].equalsIgnoreCase(want);
        if (!offered) want = "";
        if (!want.isEmpty() || animePage()) return want.isEmpty() ? "Sub" : want;
        for (String[] v : page.audios.values()) return v[0];
        return "";
    }

    /** The list to pick from (Sub, Dub; English, Hindi...), the one playing ticked; also when there are only two. */
    void pickSubDub() {
        Map<String, String> m = subDub();
        if (m.size() < 2) return;
        List<String> labels = new ArrayList<>(m.keySet());
        String now = subDubNow();
        List<String> shown = new ArrayList<>();
        for (String l : labels) shown.add(l + (l.equalsIgnoreCase(now) ? "  \u2713" : ""));
        List<Runnable> acts = new ArrayList<>();
        languageRows(shown, acts);
        sheet(App.t(animePage() ? R.string.player_sub_dub : R.string.player_audio_now, now), shown.toArray(new String[0]), (d, i) -> {
            if (i < labels.size()) switchSubDub(labels.get(i), m.get(labels.get(i))); else acts.get(i - labels.size()).run();
        });
    }

    void switchSubDub(String label, String key) {
        WebActivity page = WebActivity.active;
        if (page == null) return;
        page.rememberAudio(label);
        // a language, not anime's Sub / Dub: every next video starts in it, on other sites too
        java.util.Set<String> named = Lang.named(label, false);
        if (!animePage() && named.size() == 1) App.prefs.edit().putString("audioLang", named.iterator().next()).apply();
        carryMs = player.getCurrentPosition();   // the same episode in the other language: carry on from here
        carryAt = SystemClock.elapsedRealtime();
        if (!key.isEmpty()) {
            for (Map.Entry<String, String[]> e : page.audios.entrySet()) e.getValue()[1] = e.getKey().equals(key) ? "1" : "";   // the pick is now the one playing
            page.switchServer(key);
        }
        else {
            int[] pe = pageEpisode();
            page.pendingEpisode = new int[]{Math.max(1, pe[0]), pe[1]};
        }
        say(label);
        finish();
    }

    // ---- OpenSubtitles ----

    /** Only for a page's movie or episode, never a live channel. */
    boolean canSearchSubs() {
        return getIntent().hasExtra("pageTitle") && player != null && !player.isCurrentMediaItemLive();
    }

    /** Search: pick a language (the one picked last, the device's and English first), then a file in it. */
    void searchSubs() {
        List<String> codes = Subs.languages(), names = new ArrayList<>();
        for (String c : codes) names.add(Subs.language(c));
        sheet(App.t(R.string.player_subs_language), names.toArray(new String[0]), (d, i) -> {
                say(App.t(R.string.player_searching_subs));
                findSubs(codes.get(i), found -> pickRelease(codes.get(i), found), true);
            });
    }

    /** The files in one language for what is playing go to `then` (main thread) when there are any; `loud` says why when there are none. */
    void findSubs(String lang, java.util.function.Consumer<List<Subs.Sub>> then, boolean loud) {
        Intent in = getIntent();
        String imdb = in.getStringExtra("imdb"), title = History.cleanTitle(String.valueOf(in.getStringExtra("pageTitle")), String.valueOf(in.getStringExtra("site")));
        // The page's own URL/title say which episode is playing (the site may have moved on from the one picked in the catalog)
        int[] pe = pageEpisode();
        final int s = pe == null ? 0 : Math.max(1, pe[0]), e = pe == null ? 0 : pe[1];
        final boolean needsEpisode = in.getBooleanExtra("series", false) && pe == null;
        App.io.execute(() -> {
            String id = needsEpisode ? "" : imdb == null || !imdb.startsWith("tt") ? Subs.imdbFor(title, s > 0) : imdb;
            List<Subs.Sub> found = id.isEmpty() ? null : Subs.search(id, s, e, lang);
            runOnUiThread(() -> {
                if (isFinishing() || player == null) return;
                if (found == null) { if (loud) say(App.t(needsEpisode ? R.string.player_open_episode : R.string.player_not_on_opensubs)); }
                else if (found.isEmpty()) { if (loud) say(App.t(R.string.player_no_subs_lang, Subs.language(lang))); }
                else then.accept(found);
            });
        });
    }

    void pickRelease(String lang, List<Subs.Sub> found) {
        List<Subs.Sub> files = found.subList(0, Math.min(60, found.size()));
        List<String> names = new ArrayList<>();
        for (Subs.Sub f : files) names.add(f.release + (f.hearingImpaired ? "  \u00B7  CC" : "") + (f.ai ? "  \u00B7  AI" : "") + (f.source.equals("OpenSubtitles") ? "" : "  \u00B7  " + f.source));
        sheet(App.t(R.string.player_pick_release, Subs.language(lang)), names.toArray(new String[0]), (d, j) -> {
                for (String k : subKeys(false)) { Subs.remember(k, files.get(j)); Subs.rememberTrack(k, null, "", 0); }   // the file replaces a track picked before
                addSubtitle(files.get(j));
            });
    }

    /** Which movie or episode is playing, to remember its subtitle file: IMDb id (else the page's title), plus season and episode. Null for an episode we can't tell. */
    List<String> subKeys(boolean older) {
        Intent in = getIntent();
        List<String> keys = new ArrayList<>();
        int[] pe = pageEpisode();
        if (pe == null && in.getBooleanExtra("series", false)) return keys;
        String tail = pe == null ? "" : ":" + pe[0] + ":" + pe[1], site = String.valueOf(in.getStringExtra("site")), raw = String.valueOf(in.getStringExtra("pageTitle"));
        String imdb = in.getStringExtra("imdb");
        boolean hasImdb = imdb != null && !imdb.isEmpty() && !imdb.equals("null");
        if (hasImdb) keys.add(imdb + tail);
        String title = History.same(History.titleOf(raw, site));
        if (!title.isEmpty()) keys.add("t:" + title + tail);
        if (older && !hasImdb) keys.add(History.cleanTitle(raw, site).toLowerCase(Locale.ROOT) + tail);   // how earlier versions filed a title without an IMDb id
        return keys;
    }

    /** The stream's own subtitle track picked for this video before: the same language and name, else the same place in the list; false when none fits. */
    boolean restoreTrack(JSONObject r) {
        String want = androidx.media3.common.util.Util.normalizeLanguageCode(r.optString("lang")), label = r.optString("label");
        int idx = r.optInt("index"), n = 0, score = 0, bestT = -1;
        Tracks.Group best = null;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int t = 0; t < g.length; t++) {
                if (!g.isTrackSupported(t)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(t);
                n++;
                int sc = (!want.isEmpty() && f.language != null && androidx.media3.common.util.Util.normalizeLanguageCode(f.language).equals(want) ? 2 : 0)
                    + (labelOf(f, R.string.player_subs_n, n).equals(label) ? 2 : 0) + (n == idx ? 1 : 0);
                if (sc > score) { score = sc; best = g; bestT = t; }
            }
        }
        if (best == null || score < 2) return false;   // neither the language nor the name matches: leave it off
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).addOverride(new TrackSelectionOverride(best.getMediaTrackGroup(), bestT)).build());
        say(App.t(R.string.player_subs_lang, labelOf(best.getTrackFormat(bestT), R.string.player_subs_n, n)));
        syncFor(best.getTrackFormat(bestT));
        return true;
    }

    /** At the start: the file picked for this video before; else, with Auto subtitles on, the stream's own track or OpenSubtitles' first file in your language. */
    void autoSubs() {
        if (!canSearchSubs()) return;
        Subs.Sub kept = null;
        JSONObject track = null;
        for (String k : subKeys(true)) {
            if (kept == null) kept = Subs.remembered(k);
            if (track == null) track = Subs.rememberedTrack(k);
        }
        // A pick found under one key is filed under the others too: opened from the catalog or from Continue watching, it is the same video
        if (kept != null) { for (String k : subKeys(false)) Subs.remember(k, kept); addSubtitle(kept); return; }
        if (track != null) {
            for (String k : subKeys(false)) Subs.rememberTrack(k, track.optString("lang"), track.optString("label"), track.optInt("index"));
            if (restoreTrack(track)) return;
        }
        if (!Subs.auto()) return;
        String lang = Subs.preferred(), want = androidx.media3.common.util.Util.normalizeLanguageCode(lang);
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int t = 0; t < g.length; t++) {
                String l = g.getTrackFormat(t).language;
                if (!g.isTrackSupported(t) || l == null || !androidx.media3.common.util.Util.normalizeLanguageCode(l).equals(want)) continue;
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .addOverride(new TrackSelectionOverride(g.getMediaTrackGroup(), t)).build());
                say(App.t(R.string.player_subs_lang, Subs.language(lang)));
                return;
            }
        }
        findSubs(lang, found -> addSubtitle(found.get(0)), false);   // the most downloaded file in your language
    }

    // ---- Volume boost ----

    static final int BOOST_MAX = 20;   // both boosts: 0 is off, 20 is the most

    /** Settings, Volume boost: the dB every video starts with. */
    static int boostDb() {
        return Math.max(0, Math.min(BOOST_MAX, App.prefs.getInt("boost", 0)));
    }

    /** Settings, Dialog boost: the level every video starts with. 10 is what the old on / off switch meant by On. */
    static int dialogLevel() {
        int level = App.prefs.contains("dialogLevel") ? App.prefs.getInt("dialogLevel", 0) : App.prefs.getBoolean("dialogBoost", false) ? 10 : 0;
        return Math.max(0, Math.min(BOOST_MAX, level));
    }

    static String boostLabel(int db) {
        return db == 0 ? App.t(R.string.player_off) : App.t(R.string.player_db, db);
    }

    /**
     * Volume boost: LoudnessEnhancer (raises the level, limits the peaks). Dialog boost, level 1-20: an Equalizer that only CUTS (rumble
     * and bass down, voices untouched; the cuts grow with the level up to the device's limit) plus 0.4 dB of LoudnessEnhancer make-up
     * per level, so voices come out louder. Positive Equalizer gains are
     * avoided on purpose: Android's bundled Equalizer turns the whole output down by its largest boost to avoid clipping, which
     * made "dialog boost" quieter. Effects also move the track to another output path on many devices, so when the last one is
     * switched off the audio output is rebuilt (a new audio session) to go back to the normal path. With both off nothing is
     * attached. told = the user just changed a boost (only then is "doesn't work on this device" worth saying).
     */
    void applyBoost(boolean told) {
        boolean had = booster != null || voices != null;
        if (booster != null) { booster.release(); booster = null; }
        if (voices != null) { voices.release(); voices = null; }
        if (player == null) return;
        int gain = boost * 100 + voice * 40;   // millibels
        if (gain == 0) {
            if (had) player.setAudioSessionId(((AudioManager) getSystemService(AUDIO_SERVICE)).generateAudioSessionId());
            return;
        }
        if (player.getAudioSessionId() == 0) return;
        try {
            booster = new android.media.audiofx.LoudnessEnhancer(player.getAudioSessionId());
            booster.setTargetGain(gain);
            booster.setEnabled(true);
            if (voice > 0) {
                voices = new android.media.audiofx.Equalizer(0, player.getAudioSessionId());
                short[] range = voices.getBandLevelRange();
                for (short b = 0; b < voices.getNumberOfBands(); b++) {
                    int hz = voices.getCenterFreq(b) / 1000;   // reported in milliHertz
                    int level = (hz < 150 ? -900 : hz < 400 ? -500 : hz < 800 ? -150 : hz <= 5000 ? 0 : -200) * voice / 10;
                    voices.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], level)));
                }
                voices.setEnabled(true);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "audio boost", e);
            if (told) say(App.t(R.string.player_boost_unsupported));
        }
    }

    /**
     * Volume boost and Dialog boost, each 0-20 with − and +. From Settings they are saved (every video starts with them), from the player
     * they change this video only; `closed` runs when the panel goes away.
     */
    static void audioPanel(android.app.Activity a, java.util.function.IntSupplier boost, java.util.function.IntConsumer setBoost,
                           java.util.function.IntSupplier level, java.util.function.IntConsumer setLevel, Runnable closed) {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        List<Runnable> refresh = new ArrayList<>();
        Runnable after = () -> { for (Runnable r : refresh) r.run(); };
        Subs.row(a, body, refresh, App.t(R.string.home_volume_boost), () -> boostLabel(boost.getAsInt()),
            by -> setBoost.accept(Math.max(0, Math.min(BOOST_MAX, boost.getAsInt() + by))), after);
        Subs.row(a, body, refresh, App.t(R.string.home_dialog_boost), () -> level.getAsInt() == 0 ? App.t(R.string.player_off) : String.valueOf(level.getAsInt()),
            by -> setLevel.accept(Math.max(0, Math.min(BOOST_MAX, level.getAsInt() + by))), after);
        Subs.show(a, App.t(R.string.audio_title), body, App.t(R.string.audio_help), () -> { setBoost.accept(0); setLevel.accept(0); after.run(); }, closed);
    }

    // Side-load the file and restart the stream at the same spot with it switched on
    /** Downloads the file (unpacked, converted to UTF-8, kept for next time), then shows it as the subtitle track. */
    void addSubtitle(Subs.Sub sub) {
        fetchSubtitle(sub, ++subtitleRequest, 0);
    }

    private void fetchSubtitle(Subs.Sub sub, int request, int attempt) {
        if (!currentSubtitleRequest(request)) return;
        App.io.execute(() -> {
            try {
                SubFetch.Fetched fetched = Subs.fetch(sub);
                runOnUiThread(() -> { if (currentSubtitleRequest(request)) showSubtitle(sub, fetched); });
            } catch (SubFetch.RetryLaterException pending) {
                runOnUiThread(() -> {
                    if (!currentSubtitleRequest(request)) return;
                    if (attempt < 2) {
                        say(App.t(R.string.player_subs_translating));
                        App.main.postDelayed(() -> fetchSubtitle(sub, request, attempt + 1), attempt == 0 ? 10000L : 25000L);
                    } else say(App.t(R.string.player_subs_failed));
                });
            } catch (java.io.IOException failed) {
                runOnUiThread(() -> { if (currentSubtitleRequest(request)) say(App.t(R.string.player_subs_failed)); });
            }
        });
    }

    private boolean currentSubtitleRequest(int request) {
        return request == subtitleRequest && player != null && !isFinishing() && !isDestroyed();
    }

    void showSubtitle(Subs.Sub sub, SubFetch.Fetched f) {
        String mime = f.ext.equals("vtt") ? MimeTypes.TEXT_VTT : f.ext.equals("srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_SSA;
        subList.removeIf(c -> "opensubtitles".equals(c.id));
        MediaItem.SubtitleConfiguration conf = new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f.file)).setId("opensubtitles").setMimeType(mime)
            .setLanguage(sub.lang).setLabel(Subs.language(sub.lang) + " (" + sub.source + ")").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build();
        for (int i = 0; i < subList.size(); i++) subList.set(i, subList.get(i).buildUpon().setSelectionFlags(0).build());   // this one comes on
        subList.add(conf);
        reloadSubtitles();
        say(App.t(R.string.player_subs_lang, Subs.language(sub.lang)));
        pickedSubUrl = sub.url;
        startSync(conf);
    }

    String pickedSubUrl;   // the address of the file picked from a subtitle source (what its timing is kept under)
    String syncId;         // the file being lined up: its timing is kept for this video under this

    /** Keeps the timing now (auto-sync's or yours) for this video and file. */
    void saveTiming() {
        if (syncId != null) Subs.rememberTiming(subKeys(false), syncId, Subs.delayMs, syncRate);
    }

    /** Puts the subtitle list in the stream and restarts it at the same spot; the file marked default comes on. */
    void reloadSubtitles() {
        mediaItem.setSubtitleConfigurations(subList);
        long pos = player.getCurrentPosition();
        boolean playing = player.getPlayWhenReady();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
        player.setMediaItem(mediaItem.build(), pos);
        player.prepare();
        player.setPlayWhenReady(playing);
    }

    // ---- Auto-sync: the subtitle file shown (ours or the page's) is lined up with the speech; a release with a recap is minutes off, a 25 fps one drifts ----

    MediaItem.SubtitleConfiguration syncConf;   // the file being lined up
    String syncText;                             // its text as it came, for a copy stretched to another frame rate
    double syncRate = 1;                         // the frame rate fix shown now (1 = none)
    boolean syncFixed, syncLoud;                 // lined up once; you asked (Sync to audio): say what happens, also when it can't

    /** The subtitle track picked (null = Off): a file, ours or the page's, gets lined up with the speech; the stream's own track stops it. */
    void syncFor(androidx.media3.common.Format f) {
        MediaItem.SubtitleConfiguration on = null;
        for (MediaItem.SubtitleConfiguration c : subList) if (f != null && c.label != null && c.label.equals(f.label)) on = c;
        if (on == null) { syncConf = null; syncCues = null; App.main.removeCallbacks(syncCheck); }
        else if (on != syncConf) startSync(on);
    }

    void startSync(MediaItem.SubtitleConfiguration conf) {
        syncConf = conf;
        syncCues = null;
        scanMeter = null;
        syncRate = 1;
        syncTries = 0;
        syncFixed = false;
        syncSeen = null;
        syncId = "opensubtitles".equals(conf.id) && pickedSubUrl != null ? pickedSubUrl : String.valueOf(conf.uri);
        JSONObject kept = syncLoud ? null : Subs.rememberedTiming(subKeys(true), syncId);   // Sync to audio asks for a fresh one
        if (kept != null) {
            long delay = kept.optLong("delay");
            if (Math.abs(delay - Subs.delayMs) > 5000) App.main.post(() -> { if (player != null) player.seekTo(player.getCurrentPosition()); });   // the track picks up its new place
            Subs.delayMs = delay;
        } else say(App.t(R.string.player_subs_syncing));
        syncSet = Subs.delayMs;
        App.main.removeCallbacks(syncCheck);
        App.io.execute(() -> {
            try {
                String text = subtitleText(conf.uri);
                List<long[]> cues = SubSync.cues(text);
                runOnUiThread(() -> {
                    if (syncConf != conf || cues.isEmpty()) return;
                    syncText = text;
                    syncCues = cues;
                    if (kept != null) {   // lined up before: as it was, no new sync (a stretched file is stretched again)
                        syncFixed = true;
                        double rate = kept.optDouble("rate", 1);
                        if (rate != 1) stretchSubtitle(new SubSync.Fit(Subs.delayMs, rate, 0));   // says "synced" itself when the copy is on
                        else say(App.t(R.string.player_subs_synced, syncLabel()));
                        return;
                    }
                    App.main.postDelayed(syncCheck, syncLoud ? 0 : 20000);
                    scanAhead(conf, cues);
                });
            } catch (java.io.IOException e) {
                Log.w("SubSync", "can't read " + conf.uri + ": " + e.getMessage());
            }
        });
    }

    Map<String, String> streamHeaders = new HashMap<>();
    String streamUa = "", streamUrl = "";
    SpeechMeter scanMeter;   // the sound fetched ahead for the file being lined up (AudioScan), merged with what has played

    /** Fetches and measures 2.5 minutes of sound around the densest dialogue of the next 15 minutes, as fast as it comes; checks at once when done. */
    void scanAhead(MediaItem.SubtitleConfiguration conf, List<long[]> cues) {
        if (player == null || player.isCurrentMediaItemLive() || getIntent().hasExtra("mime")) return;   // live: nothing ahead to fetch
        long from = AudioScan.densest(cues, Math.max(0, player.getCurrentPosition() - 30000));
        SpeechMeter m = scanMeter = new SpeechMeter();
        String url = whole(streamUrl);
        Map<String, String> h = new HashMap<>(streamHeaders);
        h.put("User-Agent", streamUa);   // the way the player asks, its User-Agent too: a CDN that refuses Java's own would refuse the scan
        String headers = new JSONObject(h).toString();
        boolean dash = getIntent().getBooleanExtra("dash", false);
        App.io.execute(() -> {
            long t0 = android.os.SystemClock.elapsedRealtime();
            boolean ok = AudioScan.scan(url, headers, dash, Math.max(0, from - 20000), from + 130000, m, () -> syncConf != conf || isFinishing());
            Log.i("SubSync", "scan " + (ok ? "done" : "not possible") + " in " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms, from " + from / 1000 + " s");
            runOnUiThread(() -> { if (ok && syncConf == conf && Subs.delayMs == syncSet) { App.main.removeCallbacks(syncCheck); App.main.post(syncCheck); } });
        });
    }

    /** A subtitle file's text: a local one, or the page's, asked for the way the player asks (its headers and the site's cookie). Off the main thread. */
    String subtitleText(Uri uri) throws java.io.IOException {
        if ("file".equals(uri.getScheme())) return new String(java.nio.file.Files.readAllBytes(new java.io.File(uri.getPath()).toPath()), java.nio.charset.StandardCharsets.UTF_8);
        // the player's own way: WARP for the internet, straight for a local address (WARP can't reach one)
        java.net.HttpURLConnection c = Warp.connect(uri.toString(), Warp.proxyFor(String.valueOf(uri.getHost())), 15000, 30000);
        try {
            c.setRequestProperty("User-Agent", streamUa);
            for (Map.Entry<String, String> h : streamHeaders.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            String cookie = CookieManager.getInstance().getCookie(uri.toString());
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            try (java.io.InputStream in = c.getInputStream()) {
                return new String(SubOs.read(in, SubFetch.MAX, "subtitle"), java.nio.charset.StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    /** Sync to audio (subtitle menu): line the file up now, and say how it went; also after you set the timing yourself. */
    void syncNow() {
        syncSet = Subs.delayMs;
        syncLoud = true;
        syncTries = 0;
        syncSeen = null;
        say(App.t(R.string.player_subs_listening));
        App.main.removeCallbacks(syncCheck);
        App.main.post(syncCheck);
    }

    /** Every 20 s until the lines fit the speech (twice running), then every 2 minutes to follow it (the frame rate shows over a longer stretch). Never once you set the timing yourself. */
    final Runnable syncCheck = new Runnable() {
        @Override public void run() {
            App.main.removeCallbacks(this);
            if (player == null || isFinishing() || syncCues == null || Subs.delayMs != syncSet) return;
            if (syncBusy) { syncAgain = true; return; }   // one check at a time: this one runs when the one under way is back
            syncBusy = true;
            float[] level = meter.snapshot();
            if (scanMeter != null) { float[] ahead = scanMeter.level; for (int i = 0; i < level.length; i++) if (level[i] < 0) level[i] = ahead[i]; }
            // only the stretch around where you are: a print with a cut or a slow drift has another offset an hour later
            int at = (int) (player.getCurrentPosition() / SubSync.BIN_MS);
            for (int i = 0; i < level.length; i++) if (i < at - 6000 || i > at + 9000) level[i] = -1;
            List<long[]> cues = syncCues;
            MediaItem.SubtitleConfiguration conf = syncConf;
            int tries = ++syncTries;
            App.io.execute(() -> {
                int heard = 0;
                for (float v : level) if (v >= 0) heard++;
                SubSync.Fit found = null;
                boolean both = false;
                try {
                    found = SubSync.fit(level, cues);
                    Log.i("SubSync", (heard / 10) + " s heard: " + (found == null ? "not sure" : found.offsetMs + " ms x" + found.rate) + " | " + SubSync.why);
                    both = found != null && SubSync.halvesAgree(level, cues, found);   // each half of what was heard says the same on its own
                } catch (RuntimeException e) {
                    Log.w("SubSync", "fit", e);   // the next check still comes
                }
                SubSync.Fit fit = found;
                boolean halves = both;
                int seconds = heard / 10;
                runOnUiThread(() -> {
                    syncBusy = false;
                    if (syncConf == conf && Subs.delayMs == syncSet && player != null && !isFinishing()) synced(fit, seconds, tries, halves);
                    if (syncAgain) { syncAgain = false; App.main.post(syncCheck); }
                });
            });
        }
    };

    SubSync.Fit syncSeen;   // the last check's answer: a change is made only when the next check, with more heard, says the same
    int syncAgree, syncFrom;   // how many checks in a row said it, and how much had been heard (s) at the first of them
    boolean syncBusy, syncAgain;   // a check is under way; another was asked for meanwhile

    void synced(SubSync.Fit fit, int heard, int tries, boolean halves) {
        boolean more = syncFixed || tries < 60;   // unsure: about 20 minutes of trying; lined up: it keeps following
        if (fit == null) {
            syncSeen = null;
            if (heard == 0 && tries >= 3) { if (syncLoud) say(App.t(R.string.player_subs_no_sound)); syncLoud = false; return; }   // the sound goes past the app (straight to an amplifier)
            if (!more) { if (syncLoud) say(App.t(R.string.player_subs_sync_failed)); syncLoud = false; return; }
            App.main.postDelayed(syncCheck, syncFixed ? 120000 : 20000);   // lined up already: only following it, no hurry
            return;
        }
        // Sure at once when both halves of what was heard say it on their own. Else the same answer again: twice for a clear winner, three
        // times with 30 s more heard for a weaker one (checks share most of what they heard; a chance peak moves as new sound comes in)
        boolean same = syncSeen != null && syncSeen.rate == fit.rate && Math.abs(syncSeen.offsetMs - fit.offsetMs) <= 500;
        syncAgree = same ? syncAgree + 1 : 1;
        if (!same) syncFrom = heard;
        boolean confirmed = halves || same && fit.sharp >= SubSync.SHARP + 1 || syncAgree >= 3 && heard - syncFrom >= 30;
        syncSeen = fit;
        if (!confirmed) { App.main.postDelayed(syncCheck, 10000); return; }
        Log.i("SubSync", "lined up: " + fit.offsetMs + " ms x" + fit.rate + " after " + heard + " s heard");
        if (fit.rate != syncRate) stretchSubtitle(fit);
        else if (Math.abs(fit.offsetMs - Subs.delayMs) >= (syncFixed ? 400 : 250)) {
            boolean jump = Math.abs(fit.offsetMs - Subs.delayMs) > 5000;
            Subs.delayMs = syncSet = fit.offsetMs;
            if (jump) player.seekTo(player.getCurrentPosition());   // the subtitle track picks up its new place
            say(App.t(R.string.player_subs_synced, syncLabel()));
        } else if (syncLoud || !syncFixed) say(App.t(R.string.player_subs_synced, syncLabel()));   // the first answer always ends "Syncing subtitles…"
        if (fit.rate == syncRate) saveTiming();
        syncFixed = true;
        syncLoud = false;
        syncSeen = null;
        if (more) App.main.postDelayed(syncCheck, 120000);
    }

    /** Once a second while buffering: the download speed since the last look ("2.4 MB/s"), shown from the second look on. */
    final Runnable speedTick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || spinner.getVisibility() != View.VISIBLE) { speedLine.setVisibility(View.GONE); return; }
            long b = netBytes.get(), t = SystemClock.elapsedRealtime();
            if (speedAt > 0 && t > speedAt) {
                double perSec = (b - speedBytes) * 1000.0 / (t - speedAt);
                speedLine.setText((pictured ? "" : App.t(R.string.web_step_play) + "  ") + (perSec >= 1e6 ? String.format(Locale.ROOT, "%.1f MB/s", perSec / 1e6) : String.format(Locale.ROOT, "%d KB/s", Math.round(perSec / 1e3))));
                speedLine.setVisibility(View.VISIBLE);
            }
            speedBytes = b;
            speedAt = t;
            App.main.postDelayed(this, 1000);
        }
    };

    /** "+1.2 s", plus "25→23.976 fps" when the file was made for another frame rate. */
    String syncLabel() {
        double[] fps = {23.976, 24, 25};
        for (double a : fps) for (double b : fps) if (a != b && Math.abs(a / b - syncRate) < 1e-6)
            return Subs.delayLabel() + " \u00B7 " + String.format(Locale.ROOT, "%s\u2192%s fps", a == 24 || a == 25 ? (int) a : a, b == 24 || b == 25 ? (int) b : b);
        return Subs.delayLabel();
    }

    /** Shows a copy of the file with its times stretched to this frame rate, from the same spot. */
    void stretchSubtitle(SubSync.Fit fit) {
        MediaItem.SubtitleConfiguration conf = syncConf;
        String text = syncText;
        App.io.execute(() -> {
            try {
                java.io.File dir = new java.io.File(getCacheDir(), "subs");
                dir.mkdirs();
                String ext = MimeTypes.TEXT_VTT.equals(conf.mimeType) ? "vtt" : MimeTypes.APPLICATION_SUBRIP.equals(conf.mimeType) ? "srt" : "ass";
                java.io.File out = new java.io.File(dir, SubFetch.sha1(conf.uri + "@" + fit.rate) + "." + ext);
                java.nio.file.Files.write(out.toPath(), SubSync.rescale(text, fit.rate).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                runOnUiThread(() -> {
                    if (syncConf != conf || player == null || isFinishing()) return;
                    MediaItem.SubtitleConfiguration copy = conf.buildUpon().setUri(Uri.fromFile(out)).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build();
                    for (int i = 0; i < subList.size(); i++) subList.set(i, subList.get(i) == conf ? copy : subList.get(i).buildUpon().setSelectionFlags(0).build());
                    syncConf = copy;
                    syncRate = fit.rate;
                    Subs.delayMs = syncSet = fit.offsetMs;
                    reloadSubtitles();
                    saveTiming();
                    say(App.t(R.string.player_subs_synced, syncLabel()));
                });
            } catch (java.io.IOException e) {
                Log.w("SubSync", "stretch: " + e.getMessage());
            }
        });
    }

    // ---- Picture in picture (phone): Home while a video plays keeps it playing in a small window ----

    static final String PIP_TOGGLE = "me.champdev.weblock.PIP_TOGGLE";
    boolean inPip, offScreen;   // in the small window; stopped (not seen at all)
    final android.content.BroadcastReceiver pipToggle = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (player == null) return;
            if (player.isPlaying()) player.pause(); else player.play();
        }
    };

    boolean canPip() {
        return !App.tv && player != null && casting == null && !isFinishing()
            && getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    /** The window's shape (the picture's, within what Android allows), a play / pause button, and (Android 12+) going in by itself on Home while playing. */
    android.app.PictureInPictureParams pipParams() {
        float r = videoRatio > 0 ? Math.max(0.42f, Math.min(2.38f, videoRatio)) : 16f / 9;
        boolean playing = player.isPlaying();
        String label = App.t(playing ? R.string.player_pause : R.string.player_play);
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, 0, new Intent(PIP_TOGGLE).setPackage(getPackageName()),
            android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.RemoteAction act = new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, playing ? R.drawable.ic_p_pause : R.drawable.ic_p_play), label, label, pi);
        android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder()
            .setAspectRatio(new android.util.Rational(Math.round(r * 1000), 1000)).setActions(Collections.singletonList(act));
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true);
        return b.build();
    }

    void updatePip() {
        if (canPip()) try { setPictureInPictureParams(pipParams()); } catch (IllegalStateException ignored) { }
    }

    // Before Android 12 there is no going in by itself: Home (leaving while it plays) asks for it
    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (android.os.Build.VERSION.SDK_INT < 31 && canPip() && player.isPlaying()) {
            try { enterPictureInPictureMode(pipParams()); } catch (IllegalStateException ignored) { }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean in, android.content.res.Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        inPip = in;
        searchPill();
        if (debug != null) debug.setVisibility(debugOn && !in ? View.VISIBLE : View.GONE);
        if (in) {
            closePanel();
            hideControls();
            skipBtn.setVisibility(View.GONE);
            notice.setVisibility(View.GONE);
        } else if (offScreen) finishAndRemoveTask();   // the small window was closed: the video is done with
    }

    @Override protected void onStart() {
        super.onStart();
        offScreen = false;
        if (debugOn && player != null) debugTick.run();
    }

    @Override protected void onStop() {
        super.onStop();
        offScreen = true;
        if (player == null) return;
        player.pause();
        savePosition();
    }

    /**
     * Remembers where this video is, for Continue watching and the next time it opens: on leaving and every 10 s while it plays.
     * Not a spot under 10 s of a video that was resumed (leaving right after opening must not wipe the saved place).
     */
    void savePosition() {
        if (player == null) return;
        long dur = player.getDuration(), pos = player.getCurrentPosition();
        if (pos < 10000 && startedAt > 10000) return;
        if (dur != C.TIME_UNSET && !player.isCurrentMediaItemLive() && pos < dur - 30000) resume.put(base, pos); else resume.remove(base);
        if (dur != C.TIME_UNSET && dur > 0 && !player.isCurrentMediaItemLive() && !getIntent().hasExtra("mime") && !getIntent().getBooleanExtra("live", false)) {
            Intent in = getIntent();
            // The page's own capture may not have made its entry yet (the player opened first): make it, or there is nowhere to keep the place
            if (in.getStringExtra("siteUrl") != null && in.getStringExtra("pageUrl") != null)
                History.record(in.getStringExtra("site"), in.getStringExtra("siteUrl"), in.getStringExtra("pageUrl"), in.getStringExtra("pageTitle"), in.getStringExtra("image"),
                    in.getStringExtra("imdb"), in.getBooleanExtra("series", false) ? "series" : "movie", in.getStringExtra("tmdb"), in.getBooleanExtra("anime", false));
            History.savePosition(in.getStringExtra("site"), in.getStringExtra("pageTitle"), in.getStringExtra("pageUrl"), pos, dur);
        }
    }

    // ---- Simkl, PunchPlay, Trakt, AniList, MyAnimeList ----

    boolean scrobbled, stopped;   // a start went out for this video; the stop went out
    final String session = java.util.UUID.randomUUID().toString();   // PunchPlay's playback_session_id for this video

    /** Tells Simkl, PunchPlay and Trakt where the video is (and the anime lists when an episode is done), for a movie or an episode from the catalog (live streams and unknown episodes are left out). */
    void scrobble(String action) {
        if (player == null || player.isCurrentMediaItemLive() || stopped || !scrobbled) return;
        long dur = player.getDuration();
        if (dur == C.TIME_UNSET || dur <= 0) return;
        boolean series = getIntent().getBooleanExtra("series", false);
        int[] episode = series ? pageEpisode() : null;
        if (series && episode == null) return;
        if (action.equals("stop")) stopped = true;
        Simkl.scrobble(action, getIntent().getStringExtra("imdb"), episode,
            player.getPlaybackState() == Player.STATE_ENDED ? 100 : player.getCurrentPosition() * 100.0 / dur);
        PunchPlay.scrobble(action, getIntent().getStringExtra("imdb"), title.getText().toString(), episode,
            player.getPlaybackState() == Player.STATE_ENDED ? dur : player.getCurrentPosition(), dur, session);
        double percent = player.getPlaybackState() == Player.STATE_ENDED ? 100 : player.getCurrentPosition() * 100.0 / dur;
        Trakt.scrobble(action, getIntent().getStringExtra("imdb"), episode, percent);
        if (action.equals("stop") && percent >= 80 && episode != null) {   // an anime episode counts on the anime lists too
            WebActivity page = WebActivity.active;
            AnimeSync.watched(seriesInfo != null ? seriesInfo : page != null ? page.show : null, episode[0], episode[1]);
        }
    }

    // ---- Cast (phone): send this video to an AnantPlay TV on the same Wi-Fi, then be its remote ----

    void pickTv() {
        java.util.List<String[]> list = Cast.targets();
        String[] labels = new String[list.size() + 1];
        for (int i = 0; i < list.size(); i++) labels[i] = list.get(i)[0];
        labels[list.size()] = App.t(R.string.cast_rescan);
        sheet(App.t(list.isEmpty() ? R.string.cast_no_tv : R.string.cast_to), labels, (d, i) -> {
            if (i < list.size()) { castTo(list.get(i)); return; }
            Cast.rescan(this);
            say(App.t(R.string.cast_looking));
            App.main.postDelayed(() -> { if (!isFinishing() && casting == null) pickTv(); }, 4000);
        });
    }

    /** t = {label, "cast" or "app", name, host:port}: Google Cast through the phone, or AnantPlay on the TV. */
    void castTo(String[] t) {
        String name = t[2];
        say(App.t(R.string.cast_sending, name));
        final org.json.JSONObject m;
        try {
            m = Cast.describe(getIntent(), player.getCurrentPosition()).put("live", player.isCurrentMediaItemLive()).put("title", title.getText().toString());
        } catch (Exception e) { say(App.t(R.string.cast_failed)); return; }
        Cast.Tv tv = t[1].equals("cast") ? new Chromecast(t[3]) : t[1].equals("dlna") ? new Dlna(t[3]) : new Cast.App2Tv(t[3]);
        App.io.execute(() -> {
            String why;
            try { why = tv.start(m); } catch (Exception e) { android.util.Log.w(TAG, "cast", e); why = App.t(R.string.cast_unreachable, name); tv.close(); }
            String err = why;
            App.main.post(() -> {
                if (isFinishing()) { if (err == null) tv.close(); return; }
                if (err != null) { Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return; }
                if (Cast.session != null) Cast.session.close();
                Cast.session = tv;
                player.pause();
                casting = name;
                refreshChips();
                openRemote();
            });
        });
    }

    void openRemote() {
        if (Cast.session == null) { casting = null; refreshChips(); return; }
        startActivityForResult(new android.content.Intent(this, Cast.Remote.class).putExtra("name", casting)
            .putExtra("title", title.getText().toString()), REQ_CAST);
    }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_CAST || player == null) return;
        if (data != null && data.hasExtra("at")) {
            // Stopped casting (or the TV closed the video): carry on here from where the TV was
            casting = null;
            long at = data.getLongExtra("at", 0);
            if (at > 0) player.seekTo(at);
            player.play();
            say(App.t(R.string.cast_back));
        } else say(App.t(R.string.cast_playing_remote, casting));
        refreshChips();
    }

    @Override protected void onDestroy() {
        App.main.removeCallbacks(speedTick);
        if (finder != null) { finder.cancel(); finder = null; }
        stopHunt();
        if (pcFull) pcFullScreen(false);   // full screen is the player's: the window comes back with it gone
        try { unregisterReceiver(pipToggle); } catch (IllegalArgumentException ignored) { }
        if (current == this) current = null;
        scrobble("stop");
        if (getIntent().hasExtra("mime")) Iptv.saveHealth();
        App.main.removeCallbacks(tick);
        App.main.removeCallbacks(debugTick);
        App.main.removeCallbacks(hideNotice);
        if (booster != null) { booster.release(); booster = null; }
        if (voices != null) { voices.release(); voices = null; }
        if (player != null) { player.release(); player = null; }
        if (cached) StreamCache.close();
        if (previousProxy != null) ProxySelector.setDefault(previousProxy);
        super.onDestroy();
    }
}
