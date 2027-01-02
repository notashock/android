package me.champdev.weblock;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which language an audio track, a site's button or a server is in. Streams tag their tracks ("hin", "en-US") or only name them
 * ("Hindi 5.1"), and most servers hold one track and say its language on their button. No Android here (test/EngineTest.java);
 * desktop/core/src/lang.rs is the same.
 */
final class Lang {
    private static Map<String, String> words, three;

    private static synchronized void ready() {
        if (words != null) return;
        Map<String, String> w = new HashMap<>(), t = new HashMap<>();
        for (String code : Locale.getISOLanguages()) {
            Locale l = new Locale(code);
            String c = old(code);
            for (String n : new String[]{l.getDisplayLanguage(Locale.ENGLISH), l.getDisplayLanguage(l)}) {
                n = n.toLowerCase(Locale.ROOT);
                if (n.length() > 3 && n.matches("[\\p{L}\\p{M}]+")) w.putIfAbsent(n, c);
            }
            try { t.put(l.getISO3Language(), c); } catch (java.util.MissingResourceException ignored) { }
        }
        String[][] also = {{"castellano", "es"}, {"latino", "es"}, {"castilian", "es"}, {"brazilian", "pt"}, {"mandarin", "zh"}, {"cantonese", "zh"}, {"bangla", "bn"},
            {"farsi", "fa"}, {"tagalog", "tl"}, {"filipino", "tl"}, {"flemish", "nl"}, {"english", "en"}, {"hindi", "hi"}, {"tamil", "ta"}, {"telugu", "te"}, {"malayalam", "ml"}, {"kannada", "kn"}};
        for (String[] a : also) w.put(a[0], a[1]);
        String[][] bib = {{"fre", "fr"}, {"ger", "de"}, {"chi", "zh"}, {"dut", "nl"}, {"gre", "el"}, {"per", "fa"}, {"rum", "ro"}, {"slo", "sk"}, {"cze", "cs"}, {"may", "ms"}, {"fil", "tl"}};
        for (String[] b : bib) t.put(b[0], b[1]);
        three = t;
        words = w;
    }

    // what Java calls them (and older Android versions still do)
    private static String old(String c) { return c.equals("in") ? "id" : c.equals("iw") ? "he" : c.equals("ji") ? "yi" : c; }

    /** A track's tag as two letters: "hin", "hi-IN" and "HI" are "hi"; "" when it says nothing ("und", null). */
    static String code(String tag) {
        if (tag == null) return "";
        String c = tag.trim().toLowerCase(Locale.ROOT).replaceAll("[-_].*$", "");
        if (c.length() > 3) { ready(); c = words.getOrDefault(c, c); }   // some write the whole name
        if (c.length() == 3) { ready(); c = three.getOrDefault(c, c.matches("und|mul|mis|zxx|qaa") ? "" : c); }
        return c.matches("[a-z]{2,3}") ? old(c) : "";
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}]+");
    private static final Pattern SUBS = Pattern.compile("(?i)\\b(soft|hard)?sub(s|bed|titles?|titled)?\\b"), DUB = Pattern.compile("(?i)\\b(dub(s|bed)?|audio)\\b"),
        SUBBED = Pattern.compile("(?i)[\\p{L}\\p{M}]+[\\s-]*\\b(soft|hard)?[\\s-]?sub(s|bed|titles?|titled)?\\b");

    /**
     * The languages a label names as its audio: "Hindi Dub", "Server 3 (Tamil)", "HIN", a name in its own script. "English Sub" names the
     * subtitles and not the audio. Sub and Dub alone mean Japanese and English, on `anime` only.
     */
    static Set<String> named(String label, boolean anime) {
        ready();
        Set<String> out = new LinkedHashSet<>();
        if (label == null) return out;
        boolean sub = SUBS.matcher(label).find(), dub = DUB.matcher(label).find();
        // "Hindi (Eng Sub)" is Hindi: the language right before the word goes with it
        String heard = sub && !dub ? SUBBED.matcher(label).replaceAll(" ") : label;
        if (!SUBS.matcher(heard).find() || dub) {
            Matcher m = WORD.matcher(heard);
            while (m.find()) {
                String raw = m.group(), c = words.get(raw.toLowerCase(Locale.ROOT));
                if (c == null && raw.length() == 3 && raw.equals(raw.toUpperCase(Locale.ROOT)) && !raw.matches("DUB|SUB|CAM|RAW|VIP|PRO|NEW|HLS|MPD")) c = three.get(raw.toLowerCase(Locale.ROOT));
                if (c != null) out.add(c);
            }
        }
        if (anime && out.isEmpty()) {
            if (dub && !sub) out.add("en");
            else if (sub || label.trim().equalsIgnoreCase("raw")) out.add("ja");
        }
        return out;
    }

    static boolean names(String label, String code, boolean anime) { return !code.isEmpty() && named(label, anime).contains(code(code)); }

    /** What a site may call this language (small letters, also in its own script), for its buttons; Sub and Dub too on `anime`. */
    static java.util.List<String> names(String code, boolean anime) {
        ready();
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Map.Entry<String, String> e : words.entrySet()) if (e.getValue().equals(code)) out.add(e.getKey());
        if (anime && code.equals("en")) { out.add("dub"); out.add("dubbed"); }
        if (anime && code.equals("ja")) { out.add("sub"); out.add("subbed"); }
        return out;
    }

    /** Its three letters, one or two spellings: "hin". */
    static java.util.List<String> short3(String code) {
        ready();
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Map.Entry<String, String> e : three.entrySet()) if (e.getValue().equals(code)) out.add(e.getKey());
        return out;
    }

    /** Where an HLS master keeps the sound in this language, when that is a stream of its own; else null. */
    static String soundOf(String master, String code) {
        for (String line : master.split("\\r?\\n")) {
            if (!line.startsWith("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO")) continue;
            String tag = "", name = "";
            Matcher m = ATTR.matcher(line), u = URI.matcher(line);
            while (m.find()) if (m.group(1).equals("NAME")) name = m.group(2); else tag = m.group(2);
            if (track(tag, name, code)) return u.find() ? u.group(1) : null;
        }
        return null;
    }

    /** The languages a piece of video says its sound is in: a tag per stream in MPEG-TS, per track in the header of an MP4. */
    static Set<String> spoken(byte[] b) {
        Set<String> out = new LinkedHashSet<>();
        try {
            if (b.length > 8 && at(b, 4, "ftyp") || at(b, 4, "moov")) mp4(b, out); else ts(b, out);
        } catch (IndexOutOfBoundsException ignored) { }   // cut off in the middle
        return out;
    }

    private static final String PICTURES = ",1,2,16,27,36,51,219,", SOUNDS = ",3,4,15,17,28,129,135,207,";

    /** Which tracks a piece holds: MPEG-TS, the header of an MP4, or plain AAC and MP3. 1 picture, 2 sound, 3 both; 0 when that is not certain. */
    static int tracks(byte[] b) {
        try {
            if (at(b, 0, "ID3") || b.length > 2 && (b[0] & 255) == 0xFF && (b[1] & 0xE0) == 0xE0 && (b[1] & 6) != 6) return 2;
            if (!at(b, 4, "ftyp") && !at(b, 4, "moov")) return Math.max(0, ts(b, new LinkedHashSet<>()));
            int holds = 0;
            boolean header = false, pieces = false;
            for (int i = 0; i + 4 <= b.length; i++) {
                if (b[i] == 'm') { header |= at(b, i, "moov"); pieces |= at(b, i, "mvex"); }
                else if (b[i] == 'h' && at(b, i, "hdlr")) holds |= at(b, i + 12, "vide") ? 1 : at(b, i + 12, "soun") ? 2 : 0;
            }
            return header && (pieces || holds == 3) ? holds : 0;   // a header that is cut off may hold more
        } catch (IndexOutOfBoundsException e) { return 0; }
    }

    private static boolean at(byte[] b, int i, String s) {
        if (i + s.length() > b.length) return false;
        for (int k = 0; k < s.length(); k++) if (b[i + k] != s.charAt(k)) return false;
        return true;
    }

    private static void add(Set<String> out, String tag) { String c = code(tag); if (!c.isEmpty()) out.add(c); }

    // each track: "mdhd" with the language as three times five bits, then "hdlr" with its kind
    private static void mp4(byte[] b, Set<String> out) {
        String tag = null;
        for (int i = 0; i + 16 < b.length; i++) {
            if (b[i] == 'm' && at(b, i, "mdhd")) {
                int p = i + 4 + (b[i + 4] == 1 ? 32 : 20), l = (b[p] & 255) << 8 | b[p + 1] & 255;
                tag = "" + (char) ((l >> 10 & 31) + 0x60) + (char) ((l >> 5 & 31) + 0x60) + (char) ((l & 31) + 0x60);
            } else if (b[i] == 'h' && at(b, i, "hdlr") && at(b, i + 12, "soun") && tag != null) { add(out, tag); tag = null; }
        }
    }

    // packets of 188 bytes: the table of programs names the packets that hold the map of streams
    // the languages of the sound go to `out`; returns what it holds, as tracks() does, or -1: something of an unknown kind
    private static int ts(byte[] b, Set<String> out) {
        int start = 0, holds = 0;
        while (start < Math.min(b.length, 64 << 10) && !(b[start] == 0x47 && start + 376 < b.length && b[start + 188] == 0x47 && b[start + 376] == 0x47)) start++;
        int map = -1;
        for (int p = start; p + 188 <= b.length; p += 188) {
            if (b[p] != 0x47) return 0;
            int id = (b[p + 1] & 31) << 8 | b[p + 2] & 255, s = p + 4, kind = b[p + 3] >> 4 & 3;
            if ((b[p + 1] & 0x40) == 0 || (kind & 1) == 0 || id != 0 && id != map) continue;
            if ((kind & 2) != 0) s += 1 + (b[s] & 255);
            s += 1 + (b[s] & 255);   // where the table begins
            int end = Math.min(p + 188, s + 3 + ((b[s + 1] & 15) << 8 | b[s + 2] & 255) - 4);
            if (id == 0) { if (b[s] == 0) map = (b[s + 10] & 31) << 8 | b[s + 11] & 255; continue; }
            if (b[s] != 2) continue;
            for (int e = s + 12 + ((b[s + 10] & 15) << 8 | b[s + 11] & 255); e + 5 <= end; ) {
                int next = e + 5 + ((b[e + 3] & 15) << 8 | b[e + 4] & 255);
                String kind2 = "," + (b[e] & 255) + ",";
                if (PICTURES.contains(kind2)) holds |= holds < 0 ? 0 : 1; else if (SOUNDS.contains(kind2)) holds |= holds < 0 ? 0 : 2; else if ((b[e] & 255) != 0x15) holds = -1;   // 0x15: tags
                boolean picture = "1,2,16,27,36,51,219,".contains((b[e] & 255) + ",") && !"3,4,6,15,17,28,".contains((b[e] & 255) + ",");
                for (int d = e + 5; !picture && d + 2 <= Math.min(next, end); d += 2 + (b[d + 1] & 255))
                    if (b[d] == 0x0A && d + 5 <= end) add(out, "" + (char) b[d + 2] + (char) b[d + 3] + (char) b[d + 4]);
                e = next;
            }
            return holds;
        }
        return 0;
    }

    /** A track is in this language: its tag decides, its name when it has none. */
    static boolean track(String tag, String label, String code) {
        String c = code(tag);
        return c.isEmpty() ? names(label, code, false) : c.equals(code(code));
    }

    private static final Pattern ATTR = Pattern.compile("(LANGUAGE|NAME)=\"([^\"]*)\""), SET = Pattern.compile("(?s)<AdaptationSet\\b([^>]*)>(.*?)</AdaptationSet>"),
        URI = Pattern.compile("\\bURI=\"([^\"]*)\""), XML_LANG = Pattern.compile("\\blang=\"([^\"]*)\"");

    /** The audio languages a playlist says it has (an HLS master, a DASH manifest); empty when it does not say. */
    static Set<String> of(String playlist) {
        if (playlist == null) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<>();
        for (String line : playlist.startsWith("#EXTM3U") ? playlist.split("\\r?\\n") : new String[0]) {
            if (!line.startsWith("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO")) continue;
            String tag = "", name = "";
            Matcher m = ATTR.matcher(line);
            while (m.find()) if (m.group(1).equals("NAME")) name = m.group(2); else tag = code(m.group(2));
            if (!tag.isEmpty()) out.add(tag); else out.addAll(named(name, false));
        }
        if (playlist.contains("<MPD")) {
            Matcher m = SET.matcher(playlist);
            while (m.find()) {
                if (!m.group(1).contains("\"audio") && !m.group(2).contains("mimeType=\"audio")) continue;
                Matcher l = XML_LANG.matcher(m.group(1));
                if (l.find() && !code(l.group(1)).isEmpty()) out.add(code(l.group(1)));
            }
        }
        return out;
    }

    private Lang() { }
}
