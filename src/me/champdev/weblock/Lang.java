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
        if (c.length() == 3) { ready(); c = three.getOrDefault(c, c.matches("und|mul|mis|zxx|qaa") ? "" : c); }
        return c.matches("[a-z]{2,3}") ? old(c) : "";
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}]+");
    private static final Pattern SUBS = Pattern.compile("(?i)\\b(soft|hard)?sub(s|bed|titles?|titled)?\\b"), DUB = Pattern.compile("(?i)\\b(dub(s|bed)?|audio)\\b");

    /**
     * The languages a label names as its audio: "Hindi Dub", "Server 3 (Tamil)", "HIN", a name in its own script. "English Sub" names the
     * subtitles and not the audio. Sub and Dub alone mean Japanese and English, on `anime` only.
     */
    static Set<String> named(String label, boolean anime) {
        ready();
        Set<String> out = new LinkedHashSet<>();
        if (label == null) return out;
        boolean sub = SUBS.matcher(label).find(), dub = DUB.matcher(label).find();
        if (!sub || dub) {
            Matcher m = WORD.matcher(label);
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

    /** A track is in this language: its tag decides, its name when it has none. */
    static boolean track(String tag, String label, String code) {
        String c = code(tag);
        return c.isEmpty() ? names(label, code, false) : c.equals(code(code));
    }

    private static final Pattern ATTR = Pattern.compile("(LANGUAGE|NAME)=\"([^\"]*)\""), SET = Pattern.compile("(?s)<AdaptationSet\\b([^>]*)>(.*?)</AdaptationSet>"),
        XML_LANG = Pattern.compile("\\blang=\"([^\"]*)\"");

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
