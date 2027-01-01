package me.champdev.weblock;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * What Search does with an answer: which type of content each title is, how well it fits what was typed, and in which order the types
 * are shown. Same rules as desktop/ui/js/find.js; tests/search-cases.tsv is run against both. No Android classes here, so the test runs on a PC.
 */
final class Find {
    /** The types, in the order they are shown when they fit equally well. */
    static final String MOVIE = "movie", SERIES = "series", ANIME = "anime", DOC = "doc", SPORT = "sport", LIVE = "live", SITE = "site";
    static final String[] KINDS = {MOVIE, SERIES, ANIME, DOC, SPORT, LIVE, SITE};
    static final int LOOSE = 4;        // score of a title that does not have the typed words in its name (the catalog knew another name for it)
    static final int KEEP_LOOSE = 3;   // how many of those stay in a type when something else fits by name

    /** What one type found, best fit first, and how well the best one fits. */
    static final class Group {
        final List<Object> items = new ArrayList<>();
        int best = LOOSE, loose;
    }

    private static final Pattern MARKS = Pattern.compile("\\p{M}+"), QUOTES = Pattern.compile("['\u2019]"), OTHER = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Map<String, String> plains = new ConcurrentHashMap<>();   // thousands of channel names, looked at again with every search

    /** Lower case, no accents, "&" as "and", punctuation as spaces: "Spider-Man" and "spider man" are the same. */
    static String plain(String s) {
        String hit = plains.get(s);
        if (hit != null) return hit;
        String t = MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
        t = OTHER.matcher(QUOTES.matcher(t).replaceAll("").replace("&", " and ")).replaceAll(" ").trim();
        if (plains.size() > 40000) plains.clear();
        plains.put(s, t);
        return t;
    }

    private static final Pattern DOCUMENTARY = Pattern.compile("(?i)\\bdocumentary\\b");

    static String kindOf(boolean series, String genres, boolean anime) {
        return anime ? ANIME : DOCUMENTARY.matcher(genres).find() ? DOC : series ? SERIES : MOVIE;
    }

    private static final String[] WORD_KINDS = {DOC, ANIME, LIVE, SERIES, MOVIE, SPORT, SITE};
    private static final Pattern[] WORDS = {
        Pattern.compile("^(?:documentary|documentaries) | (?:documentary|documentaries)$"), Pattern.compile("^anime | anime$"), Pattern.compile(" (?:tv channel|channel|channels|live tv)$"),
        Pattern.compile(" (?:tv series|tv shows?|web series|series|shows?)$"), Pattern.compile(" (?:movies?|films?)$"), Pattern.compile(" (?:live match|match)$"), Pattern.compile(" (?:sites?|websites?)$"),
    };

    /** A type said in the search: "batman movie" is {"batman", "movie"}; no type: {text, ""}. The type never hides anything ("Scary Movie" is a name). */
    static String[] hint(String query) {
        String q = plain(query);
        for (int i = 0; i < WORDS.length; i++) {
            String text = WORDS[i].matcher(q).replaceFirst("").trim();
            if (!text.equals(q) && text.length() > 1) return new String[]{text, WORD_KINDS[i]};
        }
        return new String[]{q, ""};
    }

    /** How well a name fits: 0 the same (a leading "The" aside), 1 starts with it, 2 has every word (or its start), 3 has the letters somewhere, 4 none of it. */
    static int score(String name, String query) {
        String n = plain(name), q = plain(query), tight = q.replace(" ", "");
        if (q.isEmpty()) return LOOSE;
        if (n.equals(q) || n.replace(" ", "").equals(tight)) return 0;
        if (n.startsWith(q)) return 1;
        for (String the : new String[]{"the ", "a ", "an "}) if (n.startsWith(the) && n.startsWith(q, the.length())) return n.length() == the.length() + q.length() ? 0 : 1;
        boolean starts = true, has = true;
        for (String w : q.split(" ")) {
            if (!n.startsWith(w) && !n.contains(" " + w)) starts = false;
            if (!n.contains(w)) { has = false; break; }
        }
        return has ? starts ? 2 : 3 : n.replace(" ", "").contains(tight) ? 3 : LOOSE;
    }

    /** The best score among every form of the search. */
    static int score(String name, List<String> asked) {
        int best = LOOSE;
        for (String q : asked) best = Math.min(best, score(name, q));
        return best;
    }

    /** Titles into their types, best fit first and in the catalog's own order (its most popular first) among equals. */
    static <T> Map<String, Group> sortOut(List<T> titles, Function<T, String> name, Function<T, String> kind, List<String> asked) {
        Map<String, Group> out = new HashMap<>();
        List<List<T>> by = new ArrayList<>();
        for (int i = 0; i <= LOOSE; i++) by.add(new ArrayList<>());
        for (T t : titles) by.get(score(name.apply(t), asked)).add(t);
        boolean named = by.get(LOOSE).size() < titles.size();
        for (int s = 0; s <= LOOSE; s++) for (T t : by.get(s)) {
            Group g = out.computeIfAbsent(kind.apply(t), k -> new Group());
            if (s == LOOSE && named && g.loose++ >= KEEP_LOOSE) continue;
            g.best = Math.min(g.best, s);
            g.items.add(t);
        }
        return out;
    }

    /** Your own lists (channels, sites, matches): only what has every word, in its name first and then in the rest (`more`). */
    static <T> Group pick(List<T> list, Function<T, String> name, Function<T, String> more, List<String> asked) {
        Group g = new Group();
        List<List<T>> by = new ArrayList<>();
        for (int i = 0; i <= LOOSE; i++) by.add(new ArrayList<>());
        for (T t : list) {
            int s = score(name.apply(t), asked);
            if (s < LOOSE || score(name.apply(t) + " " + more.apply(t), asked) < LOOSE) by.get(s).add(t);
        }
        for (int s = LOOSE; s >= 0; s--) if (!by.get(s).isEmpty()) g.best = Math.min(s, 3);
        for (List<T> x : by) g.items.addAll(x);
        return g;
    }

    /** The types that found something, in the order to show them: the one asked for, then by their best fit. */
    static List<String> order(Map<String, Group> groups, String asked) {
        List<String> out = new ArrayList<>();
        for (String k : KINDS) if (groups.containsKey(k) && !groups.get(k).items.isEmpty()) out.add(k);
        Collections.sort(out, (a, b) -> (a.equals(asked) ? -1 : groups.get(a).best) - (b.equals(asked) ? -1 : groups.get(b).best));   // stable: equals keep the order above
        return out;
    }
}
