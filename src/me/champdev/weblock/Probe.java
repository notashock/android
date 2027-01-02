package me.champdev.weblock;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks at a stream before the player is opened on it: its playlist answers, its first piece is video, and how fast that piece comes.
 * Only a clear "no" counts against a stream; anything it does not understand is left for the player to judge. No Android here
 * (test/EngineTest.java); desktop/core/src/engine.rs is the same.
 */
final class Probe {
    enum Verdict { GOOD, SLOW, DEAD }

    static final class Result {
        final Verdict verdict;
        final int status;       // the HTTP answer that decided it, 0 when it was something else
        final double mbps;      // how fast the piece came, 0 = not measured
        final String why;
        java.util.Set<String> langs = java.util.Collections.emptySet();   // the audio languages its playlist says it has; most say none
        /** The ones written in its first piece. Many encoders write "English" into everything: these count for a language, never against it. */
        java.util.Set<String> spoken = java.util.Collections.emptySet();

        Result(Verdict verdict, int status, double mbps, String why) { this.verdict = verdict; this.status = status; this.mbps = mbps; this.why = why; }

        /** Its sound is in this language, as far as can be told. `pressed`: the page's button for it was pressed; `assumed`: the site has that language. */
        boolean speaks(String code, boolean pressed, boolean assumed) {
            return langs.contains(code) || spoken.contains(code) || pressed && langs.size() < 2 || assumed && langs.isEmpty();
        }

        boolean refused() { return status == 401 || status == 403; }

        @Override public String toString() { return verdict + " " + why + (mbps > 0 ? String.format(Locale.ROOT, " %.1f Mbit/s", mbps) : ""); }
    }

    static final class Answer {
        final int status;
        final byte[] body;
        final long ms;
        final String url;   // where redirects led: relative addresses in a playlist start here

        Answer(int status, byte[] body, long ms, String url) { this.status = status; this.body = body; this.ms = ms; this.url = url; }
    }

    interface Http {
        /** At most `max` bytes of `url` from byte `from`; an IOException when no answer came. */
        Answer get(String url, long from, int max) throws java.io.IOException;
    }

    static final int PLAYLIST_MAX = 2 << 20, PIECE_MAX = 768 << 10;

    static Result test(Http http, String url, boolean dash, boolean progressive) {
        String[] list = {null};
        Result r = look(http, url, dash, progressive, list);
        r.langs = Lang.of(list[0]);
        return r;
    }

    /** A master playlist names a language, but its sound is a stream of its own: whether that one really comes. */
    static boolean voice(Http http, String master, String code) {
        try {
            Answer a = http.get(master, 0, PLAYLIST_MAX);
            String uri = Lang.soundOf(new String(a.body, "UTF-8"), code);
            return uri == null || test(http, resolve(a.url, uri), false, false).verdict != Verdict.DEAD;
        } catch (java.io.IOException e) { return true; }   // nothing against it
    }

    private static Result look(Http http, String url, boolean dash, boolean progressive, String[] list) {
        try {
            if (progressive) return piece(http, url, 0, true, 0);
            Answer a = http.get(url, 0, PLAYLIST_MAX);
            if (a.status >= 400) return dead(a.status, "playlist");
            String text = list[0] = new String(a.body, "UTF-8");
            if (dash) return text.contains("<MPD") ? good("dash") : dead(0, "not a playlist");
            if (!text.contains("#EXTM3U")) return a.body.length > 0 && media(a.body) ? good("plain video") : dead(0, "not a playlist");
            String base = a.url;
            long need = 0;
            if (text.contains("#EXT-X-STREAM-INF")) {
                Variant v = lowest(text, base);
                if (v == null) return dead(0, "empty playlist");
                need = v.bandwidth;
                a = http.get(v.url, 0, PLAYLIST_MAX);
                if (a.status >= 400) return dead(a.status, "quality playlist");
                text = new String(a.body, "UTF-8");
                if (!text.contains("#EXTM3U")) return dead(0, "not a playlist");
                base = a.url;
            }
            Piece p = first(text, base);
            if (p == null) return text.contains("#EXT-X-ENDLIST") ? dead(0, "empty playlist") : good("live, no pieces yet");
            return piece(http, p.url, p.from, p.plain, need);
        } catch (java.io.IOException e) {
            return dead(0, "no answer: " + e.getMessage());
        } catch (RuntimeException e) {
            return good("not understood: " + e);
        }
    }

    private static Result piece(Http http, String url, long from, boolean plain, long need) throws java.io.IOException {
        Answer a = http.get(url, from, PIECE_MAX);
        if (a.status >= 400) return dead(a.status, "first piece");
        if (a.body.length == 0) return dead(0, "empty piece");
        if (plain && webPage(a.body)) return dead(0, "a web page instead of video");
        // a tiny piece says more about the round trip than about the line
        double mbps = a.body.length >= 128 << 10 && a.ms > 0 ? a.body.length * 8 / 1000.0 / a.ms : 0;
        Result r = need > 0 && mbps > 0 && mbps * 1e6 < need * 0.8 ? new Result(Verdict.SLOW, 0, mbps, "slower than its lowest quality") : new Result(Verdict.GOOD, 0, mbps, "first piece came");
        if (plain) r.spoken = Lang.spoken(a.body);
        return r;
    }

    private static Result good(String why) { return new Result(Verdict.GOOD, 0, 0, why); }
    private static Result dead(int status, String why) { return new Result(Verdict.DEAD, status, 0, why + (status > 0 ? " HTTP " + status : "")); }

    static final class Variant { String url; long bandwidth; }

    static final class Piece {
        String url;
        long from;
        boolean plain;   // not encrypted: its first bytes can be looked at
    }

    private static final Pattern BANDWIDTH = Pattern.compile("[:,]BANDWIDTH=(\\d+)");

    static Variant lowest(String master, String base) {
        Variant best = null;
        long bw = -1;
        for (String raw : master.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                Matcher m = BANDWIDTH.matcher(line);
                bw = m.find() ? Long.parseLong(m.group(1)) : 0;
            } else if (!line.isEmpty() && !line.startsWith("#") && bw >= 0) {
                if (best == null || bw < best.bandwidth) { best = new Variant(); best.url = resolve(base, line); best.bandwidth = bw; }
                bw = -1;
            }
        }
        return best;
    }

    static Piece first(String media, String base) {
        boolean plain = true;
        long from = 0;
        for (String raw : media.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-KEY")) plain = line.contains("METHOD=NONE");
            else if (line.startsWith("#EXT-X-BYTERANGE:")) { int at = line.indexOf('@'); from = at > 0 ? Long.parseLong(line.substring(at + 1).trim()) : 0; }
            else if (!line.isEmpty() && !line.startsWith("#")) {
                Piece p = new Piece();
                p.url = resolve(base, line);
                p.from = from;
                p.plain = plain;
                return p;
            }
        }
        return null;
    }

    /** The start of a TS, MP4, WebM or FLV file. */
    static boolean media(byte[] b) {
        if (b.length > 188 && b[0] == 0x47 && b[188] == 0x47) return true;
        if (b.length > 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return true;
        if (b.length > 4 && (b[0] & 255) == 0x1A && (b[1] & 255) == 0x45) return true;
        return b.length > 3 && b[0] == 'F' && b[1] == 'L' && b[2] == 'V';
    }

    /** HTML or JSON where video should be. Pieces dressed up as pictures are not: the player unpacks those (Unpng). */
    static boolean webPage(byte[] b) {
        String s = new String(b, 0, Math.min(b.length, 256), java.nio.charset.StandardCharsets.ISO_8859_1).trim().toLowerCase(Locale.ROOT);
        return s.startsWith("<!doctype") || s.startsWith("<html") || s.startsWith("{\"");
    }

    static String resolve(String base, String ref) {
        if (ref.matches("(?i)^https?://.*")) return ref;
        try { return URI.create(base).resolve(ref).toString(); } catch (IllegalArgumentException e) {   // odd characters in the address: by hand
            String b = Sniffer.plain(base);
            if (ref.startsWith("//")) return b.substring(0, b.indexOf(':') + 1) + ref;
            int host = b.indexOf('/', b.indexOf("//") + 2);
            if (ref.startsWith("/")) return (host < 0 ? b : b.substring(0, host)) + ref;
            return b.substring(0, b.lastIndexOf('/') + 1) + ref;
        }
    }

    private Probe() { }
}
