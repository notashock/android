package me.champdev.weblock;

import android.net.Uri;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Spots the video stream a page starts (HLS/DASH manifest, subtitle files) from the WebView's requests, so it can play natively. */
final class Sniffer {
    static final class Hit {
        final String url;
        final boolean dash, master;
        // A plain file (MP4, WebM, MKV) the page's <video> plays straight from its server: ExoPlayer reads its container itself
        final boolean progressive;
        final Map<String, String> headers;
        List<String> audio = Collections.emptyList();   // the sound, when it is a stream of its own (Probe.whole)

        /** The same picture, with its sound. */
        Hit with(List<String> sound) {
            if (sound.isEmpty()) return this;
            Hit h = new Hit(url, dash, progressive, headers);
            h.audio = new java.util.ArrayList<>(sound);
            return h;
        }

        Hit(String url, boolean dash, Map<String, String> headers) {
            this(url, dash, false, headers);
        }

        Hit(String url, boolean dash, boolean progressive, Map<String, String> headers) {
            this.url = url;
            this.dash = dash;
            this.progressive = progressive && !dash;
            // by the file's name, not the whole address: a show called "MasterChef" in the folder made every quality a "master"
            String p = path(url);
            this.master = !dash && p.substring(p.lastIndexOf('/') + 1).contains("master");
            this.headers = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
        }
    }

    private final List<Hit> manifests = new CopyOnWriteArrayList<>();
    private final List<String> subs = new CopyOnWriteArrayList<>();
    private final Runnable onSeen, onFound;
    private volatile boolean armed = true, pending;
    private volatile String handed = "";   // folder of the stream last given to the player
    private String key = "";
    // The stream being left behind when another episode is picked: its requests must not be mistaken for the new one
    private final List<String> stale = new CopyOnWriteArrayList<>();
    private volatile long staleAt;

    /** @param onSeen runs on the main thread when a stream first shows up; @param onFound runs there shortly after, to hand it over */
    Sniffer(Runnable onSeen, Runnable onFound) {
        this.onSeen = onSeen;
        this.onFound = onFound;
    }

    /**
     * A new page (host or path changed) starts over; the same page keeps what it has. Main thread.
     * After a hand-off the site's player is still alive while the next episode loads, so the stream just watched stays ignored until a different one shows up.
     */
    void page(String url) {
        String k = path(url);
        if (k.equals(key)) return;
        key = k;
        if (handed.isEmpty()) fresh(); else switching();
    }

    /** One dead stream (its signed address expired or was refused): forget just it, so the next one the page fetches is tried instead of this one again. */
    void drop(String url) {
        manifests.removeIf(h -> h.url.equals(url));
        if (chosen != null && chosen.url.equals(url)) chosen = null;
        if (last != null && last.url.equals(url)) last = null;
    }

    /** Forget what was seen and watch for the next stream (new page, or another server picked). */
    void fresh() {
        manifests.clear();
        chosen = null;
        since = 0;
        subs.clear();
        armed = true;
        handed = "";
    }

    /** Another episode is coming: forget the current stream but ignore it (its playlists, its folder) until a different one shows up. */
    void switching() {
        stale.clear();
        for (Hit h : manifests) stale.add(path(h.url));
        if (!handed.isEmpty()) stale.add(handed);
        staleAt = System.currentTimeMillis();
        fresh();
    }

    private boolean isStale(String url) {
        if (stale.isEmpty()) return false;
        if (System.currentTimeMillis() - staleAt > 90000) { stale.clear(); return false; }
        String p = path(url);
        for (String s : stale) {
            if (!s.endsWith("/")) { if (s.equals(p)) return true; }
            // a folder counts only when it is a directory or more below the host (a host root would block every stream there)
            else if (p.startsWith(s) && s.indexOf('/', s.indexOf("//") + 2) < s.length() - 1) return true;
        }
        return false;
    }

    /** This stream went to the player: stay quiet about it (and its own variants) until a different one shows up. */
    void handedOff(Hit h) {
        stale.clear();
        armed = false;
        handed = folder(h.url);
        since = manifests.size();
    }

    // How many streams were seen before the last hand-off: what the page starts after it (another episode picked on the page,
    // often from the same server folder) is what the AnantPlayer button means, not the episode handed over before (issue #39)
    private volatile int since;

    // Same host and one folder inside the other = the same stream's playlists; anything else is another server
    private static boolean related(String a, String b) {
        return a.startsWith(b) || b.startsWith(a);
    }

    static String folder(String url) {
        String p = path(url);
        return p.substring(0, p.lastIndexOf('/') + 1);
    }

    /** Any WebView thread. */
    // A site's own clip before the video (one site's 12 s "/promo/" bumper): never the stream to hand over
    static final java.util.regex.Pattern PROMO = java.util.regex.Pattern.compile("/(promo|promos|preroll|pre-roll|bumper|bumpers)/");

    void request(String url, Map<String, String> headers) {
        String p = path(url);
        boolean hls = p.endsWith(".m3u8"), dash = p.endsWith(".mpd"), flv = p.endsWith(".flv");   // FLV: live sports pages (mpegts.js)
        if (hls || dash || flv) manifest(url, dash, headers);
        else if (FILE.matcher(p).find() && probed.add(url)) App.io.execute(() -> { if (wholeMovie(url, headers)) manifest(url, false, true, headers); });
        else if ((p.endsWith(".vtt") || p.endsWith(".srt")) && subs.size() < 12 && !subs.contains(url)) subs.add(url);
    }

    // A whole film served as one file: MP4 and its kin, WebM, Matroska
    static final java.util.regex.Pattern FILE = java.util.regex.Pattern.compile("\\.(mp4|m4v|webm|mkv|mov)$");

    private final java.util.Set<String> probed = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    /**
     * Some servers give the page's player a plain MP4 (".../video.mp4"), so no playlist goes by to hand over. A whole movie
     * (over 100 MB, by the size its server reports) goes to the player; a short ad does not.
     */
    static boolean wholeMovie(String url, Map<String, String> headers) {
        try {
            java.net.HttpURLConnection c = Warp.connect(url, Warp.proxyFor(Uri.parse(url).getHost()), 8000, 8000);
            if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            c.setRequestProperty("Range", "bytes=0-0");
            String range = c.getHeaderField("Content-Range");   // "bytes 0-0/1234567890"
            long size = range != null && range.contains("/") ? Long.parseLong(range.substring(range.lastIndexOf('/') + 1).trim()) : c.getContentLengthLong();
            c.disconnect();
            return size > 100_000_000L;
        } catch (Exception e) {
            return false;
        }
    }

    /** What the page calls its subtitle files ("English"), by address: the player names them so and reads their language from it. */
    final Map<String, String> subLabels = new java.util.concurrent.ConcurrentHashMap<>();

    /** A subtitle file the page's player has but did not download (frame.js reads it off the page). Any thread. */
    void subtitle(String url, String label) {
        if (!label.isEmpty()) subLabels.put(url, label);
        if (subs.size() < 12 && !subs.contains(url)) subs.add(url);
    }

    /** A playlist the page downloaded under a URL with no .m3u8 in it (found by its first bytes). Any thread. */
    void manifest(String url, boolean dash, Map<String, String> headers) {
        manifest(url, dash, false, headers);
    }

    /**
     * A film the page's own <video> plays from a plain address (any name, also with no extension): frame.js tells once it has
     * played a little and is long enough not to be an ad. Any thread.
     */
    void progressive(String url, Map<String, String> headers) {
        if (url.startsWith("http")) manifest(url, false, true, headers);
    }

    void manifest(String url, boolean dash, boolean progressive, Map<String, String> headers) {
        if (PROMO.matcher(path(url)).find()) return;
        String host = Uri.parse(url).getHost();
        if (host == null || AdBlock.blocked(host) || manifests.size() >= 20) return;
        Hit hit = new Hit(url, dash, progressive, headers);
        last = hit;
        if (isStale(url)) return;
        for (Hit h : manifests) if (h.url.equals(url)) return;
        // After Back, a stream from somewhere else (the user picked another server on the page) goes native again
        if (!armed && !handed.isEmpty() && !related(handed, folder(url))) fresh();
        manifests.add(hit);
        // Wait a moment: a master playlist usually follows the variant that was asked for first
        if (armed && !pending) {
            pending = true;
            App.main.post(onSeen);
            App.main.postDelayed(() -> {
                pending = false;
                if (armed) onFound.run();
            }, 700);
        }
    }

    boolean has() {
        return !manifests.isEmpty();
    }

    private volatile Hit last;   // the newest stream the page asked for, even one held back as the old one

    /** What the page plays right now, also when it was held back (a switch that did not happen): for the AnantPlayer button. */
    Hit lastSeen() {
        Hit b = best();
        return b != null ? b : last;
    }

    /** A switch that did not happen: the stream the page still plays is the one to hand over again. */
    void unswitch() {
        stale.clear();
        Hit h = last;
        fresh();
        if (h != null) manifest(h.url, h.dash, h.progressive, h.headers);
    }

    /** HLS before DASH, both before a plain file; among HLS the newest master playlist, else the first one asked for. */
    Hit best() {
        Hit first = null, master = null, dash = null, file = null;
        Hit[] all = manifests.toArray(new Hit[0]);   // a copy: the WebView's threads add to the list meanwhile
        Hit mine = chosen;
        if (mine != null && (armed || since >= all.length)) return mine;
        for (int i = since < all.length ? since : 0; i < all.length; i++) {
            Hit h = all[i];
            if (h.dash) { if (dash == null) dash = h; continue; }
            if (h.progressive) { if (file == null) file = h; continue; }
            if (first == null) first = h;
            if (h.master) master = h;
        }
        return master != null ? master : first != null ? first : dash != null ? dash : file;
    }

    private volatile Hit chosen;

    /** What a closer look (Probe.whole) came out at: this one it is, until another stream is played. */
    void choose(Hit h) { chosen = h; }

    boolean knows(String url) {
        for (Hit h : manifests) if (h.url.equals(url)) return true;
        return false;
    }

    /** The streams that came with the one that best() picks: a main playlist under another name, or its sound. */
    List<Hit> others(String than) {
        List<Hit> out = new java.util.ArrayList<>();
        Hit[] all = manifests.toArray(new Hit[0]);
        int from = since < all.length ? since : 0;
        for (int i = 0; i < from; i++) if (all[i].url.equals(than)) from = 0;   // the one handed over: what came with it counts too
        for (int i = from; i < all.length; i++) if (!all[i].url.equals(than) && !all[i].progressive) out.add(all[i]);
        return out;
    }

    List<String> subtitles() {
        return subs;
    }

    // A proxy carries the real address in its query (/proxy/hls?url=https%3A%2F%2Fcdn/.../master.m3u8): that address is the stream
    static final java.util.regex.Pattern CARRIED = java.util.regex.Pattern.compile("[?&][^=&]+=(https?(?::|%3A)[^&]+)", java.util.regex.Pattern.CASE_INSENSITIVE);

    static final java.util.regex.Pattern MEDIA = java.util.regex.Pattern.compile("(?i)\\.(m3u8|mpd|flv|vtt|srt)$");

    static String path(String url) {
        java.util.regex.Matcher m = CARRIED.matcher(url);
        // not when the address itself is the stream (master.m3u8?ref=https://site): that query only says where it was asked from
        if (!MEDIA.matcher(plain(url)).find() && m.find()) {
            try {
                String inner = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                if (inner.startsWith("http")) url = inner;
            } catch (Exception ignored) { }
        }
        return plain(url).toLowerCase(java.util.Locale.ROOT);
    }

    /** The address without its query and fragment. */
    static String plain(String url) {
        int q = url.length();
        for (char c : new char[]{'?', '#'}) {
            int i = url.indexOf(c);
            if (i >= 0 && i < q) q = i;
        }
        return url.substring(0, q);
    }
}
