package me.champdev.weblock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What you like, worked out from what you watched, and how well a title fits it. Same rules as desktop/ui/js/taste.js;
 * tests/taste-cases.tsv is run against both. No Android and no network here: ForYou fetches, this class decides.
 */
final class Taste {
    /** One title: a watched one (kind, w) or one to rank (id, rating, votes, year). */
    static final class Item {
        String id = "", genres = "", lang = "", kind = "", year = "";
        double w, rating, pop;
        int votes = -1;   // -1: its source does not say
        boolean left;     // a watched one that was left in its first tenth
        Object of;        // the catalog's title
    }

    static final class Profile {
        final Map<String, Double> genre = new TreeMap<>(), lang = new TreeMap<>();
        double total;
    }

    private static final Map<String, String> SAME = new HashMap<>();
    static {
        String[] s = {"science fiction", "sci-fi", "sports", "sport", "historical", "history", "politics", "war", "martial arts", "action", "super power", "action",
            "psychological", "thriller", "musical", "music"};
        for (int i = 0; i < s.length; i += 2) SAME.put(s[i], s[i + 1]);
    }

    /** A title's genres in one spelling: every source has its own ("Sci-Fi & Fantasy", "Science Fiction", "Sports"). */
    static List<String> genresOf(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String g : String.valueOf(text).toLowerCase(Locale.ROOT).split("\\s*[·,&]\\s*")) if (!g.trim().isEmpty()) out.add(SAME.getOrDefault(g.trim(), g.trim()));
        return new ArrayList<>(out);
    }

    /**
     * How much one watched title says about you. Finished, or a series past its first episode: a full vote. Left in the first tenth: nearly
     * none. `at` is how far you got (0 to 1, 0 = not known). Halves every 45 days, so what you watch now counts most.
     */
    static double weight(double days, boolean done, double at, int episode) {
        double liked = done || at >= 0.8 || episode > 1 ? 1 : at > 0 && at < 0.1 ? 0.15 : at > 0 ? 0.4 + 0.6 * at : 0.5;
        return liked * Math.pow(0.5, Math.max(0, days) / 45);
    }

    /** What the watched titles add up to, for a row of `kind` (movie, series, anime). Anime says little about films, and the other way round. */
    static Profile profile(List<Item> seen, String kind) {
        Profile p = new Profile();
        for (Item s : seen) {
            double w = s.w * (s.kind.equals(kind) ? 1 : s.kind.equals("anime") != kind.equals("anime") ? 0.2 : 0.6);
            List<String> g = genresOf(s.genres);
            for (String x : g) p.genre.merge(x, w / Math.sqrt(g.size()), Double::sum);
            if (!s.lang.isEmpty()) p.lang.merge(s.lang, w, Double::sum);
            p.total += w;
        }
        return p;
    }

    /** Keys by weight, heaviest first (by name among equals), those with at least `least` of the heaviest. */
    static List<String> top(Map<String, Double> weights, double least) {
        List<String> keys = new ArrayList<>(weights.keySet());
        Collections.sort(keys);
        keys.sort((a, b) -> Double.compare(weights.get(b), weights.get(a)));
        if (!keys.isEmpty()) { double most = weights.get(keys.get(0)); keys.removeIf(k -> weights.get(k) < least * most); }
        return keys;
    }

    private static final Pattern YEAR = Pattern.compile("\\d{4}");

    private static int first(String year) {
        Matcher m = YEAR.matcher(year);
        return m.find() ? Integer.parseInt(m.group()) : 0;
    }

    private static final class Scored {
        Item t;
        double s;
        String lead = "";
    }

    /** How much a genre tells apart the titles at hand: one that all of them have tells nothing. */
    private static double rarity(Map<String, Integer> df, int items, String genre) { return Math.log((1.0 + items) / (1 + df.getOrDefault(genre, 0))); }

    private static int age(Item t, int year) { return first(t.year) > 0 ? year - first(t.year) : 99; }

    /**
     * The fixed rule, 0 to 1: genres count half, the language a quarter, the rest is its rating, how known it is (votes, or how popular it
     * is now) and its age. `lead`: the title's genre you like most.
     */
    private static Scored rule(Item t, Profile p, Map<String, Integer> df, int items, double norm, double most, int year) {
        Scored s = new Scored();
        s.t = t;
        double dot = 0, own = 0, leads = 0;
        for (String k : genresOf(t.genres)) {
            double f = rarity(df, items, k), liked = p.genre.getOrDefault(k, 0.0);
            dot += liked * f * f;
            own += f * f;
            if (s.lead.isEmpty() || liked * f > leads) { s.lead = k; leads = liked * f; }
        }
        double like = norm > 0 && own > 0 ? dot / norm / Math.sqrt(own) : 0;
        double votes = t.votes < 0 ? 200 : t.votes, counted = t.rating > 0 ? votes : 0;
        double good = Math.min(1, Math.max(0, (counted * t.rating + 100 * 6.3) / (counted + 100) - 5) / 4);
        int age = age(t, year);
        s.s = 0.47 * like + 0.23 * (most > 0 ? p.lang.getOrDefault(t.lang, 0.0) / most : 0) + 0.13 * good
            + 0.12 * Math.min(1, Math.max(Math.log10(votes + 1) / 4, t.pop / 12)) + 0.05 * (age <= 1 ? 1 : age <= 4 ? 0.5 : 0);
        return s;
    }

    static final int LEAST = 5;   // liked titles of a kind before there is a model; until then the fixed rule works alone

    /** What learn() found: how much each mark of a title speaks for it. */
    static final class Model {
        private final Map<String, Double> w = new HashMap<>();
        private double bias;
        private boolean known;
        private int year;

        /** What the model sees of a title: its genres, its language, how old it is and (`known`) how many people rated it. */
        private List<String> marks(Item t) {
            List<String> out = new ArrayList<>();
            for (String g : genresOf(t.genres)) out.add("g:" + g);
            int age = age(t, year);
            double votes = Math.log10(Math.max(0, t.votes) + 1);
            out.add("l:" + t.lang);
            out.add("a:" + (age <= 1 ? 0 : age <= 5 ? 1 : age <= 15 ? 2 : 3));
            if (known && t.votes >= 0) out.add("v:" + (votes < 1 ? 0 : votes < 2.5 ? 1 : votes < 3.5 ? 2 : 3));
            return out;
        }

        private double chance(List<String> marks) {
            double z = bias;
            for (String k : marks) z += w.getOrDefault(k, 0.0);
            return 1 / (1 + Math.exp(-z));
        }

        double of(Item t) { return chance(marks(t)); }
    }

    /**
     * The model: a logistic regression that learns, from your history alone, what tells the titles you watched from those at hand that you
     * did not. It finds habits the fixed rule has no idea of (only new films, only famous ones). Titles you left at once count against.
     * Trained again each time the history changes; the same history always gives the same model. Null while too little was watched.
     */
    static Model learn(List<Item> seen, List<Item> list, String kind, int year) {
        Map<String, Item> own = new HashMap<>();
        for (Item t : list) own.put(t.id, t);
        Set<String> mine = new HashSet<>();
        List<Item> liked = new ArrayList<>(), others = new ArrayList<>();   // the list knows more about a watched title than the history
        List<Double> votes = new ArrayList<>();
        List<Item> left = new ArrayList<>();
        int of = 0, counted = 0;
        double total = 0;
        for (Item s : seen) {
            mine.add(s.id);
            if (!s.kind.equals(kind) || of++ >= 40) continue;
            Item t = own.getOrDefault(s.id, s);
            if (s.w >= 0.2) { liked.add(t); votes.add(s.w); total += s.w; if (t.votes >= 0) counted++; }
            else if (s.left) left.add(t);
        }
        List<Item> rest = new ArrayList<>();
        for (Item t : list) if (!mine.contains(t.id)) rest.add(t);
        for (int i = 0; i < rest.size(); i += (rest.size() + 399) / 400) others.add(rest.get(i));   // from the whole list: it starts with one language's titles
        if (liked.size() < LEAST || others.size() < 20) return null;
        Model m = new Model();
        m.year = year;
        m.known = counted * 2 >= liked.size();
        List<List<String>> marks = new ArrayList<>();
        List<double[]> want = new ArrayList<>();   // {watched or not, how much it counts}
        for (int i = 0; i < liked.size(); i++) { marks.add(m.marks(liked.get(i))); want.add(new double[]{1, votes.get(i) / total}); }
        for (Item t : left) { marks.add(m.marks(t)); want.add(new double[]{0, 0.5 / liked.size()}); }
        for (Item t : others) { marks.add(m.marks(t)); want.add(new double[]{0, 1.0 / others.size()}); }
        for (int step = 0; step < 80; step++) {
            Map<String, Double> g = new HashMap<>();
            double all = 0;
            for (int i = 0; i < marks.size(); i++) {
                double miss = (m.chance(marks.get(i)) - want.get(i)[0]) * want.get(i)[1];
                all += miss;
                for (String k : marks.get(i)) g.merge(k, miss, Double::sum);
            }
            // 0.05: pulled back to nothing, so that one title does not make a habit
            for (Map.Entry<String, Double> e : g.entrySet()) { double w = m.w.getOrDefault(e.getKey(), 0.0); m.w.put(e.getKey(), w - 0.5 * (e.getValue() + 0.05 * w)); }
            m.bias -= 0.5 * all;
        }
        return m;
    }

    /**
     * `list` in the order of how well each title fits, without the ones in `skip`: by the model and the fixed rule together, or the rule
     * alone while there is no model (null). The same genre is not shown many times in a row. With an empty profile the list keeps its own order.
     */
    static List<Item> rank(List<Item> list, Profile p, Set<String> skip, int year, Model model) {
        Set<String> have = new HashSet<>();
        List<Item> items = new ArrayList<>();
        for (Item t : list) if (!skip.contains(t.id) && have.add(t.id)) items.add(t);
        if (p.total == 0) return items;
        Map<String, Integer> df = new HashMap<>();
        for (Item t : items) for (String k : genresOf(t.genres)) df.merge(k, 1, Integer::sum);
        double norm = 0, most = 0;
        for (Map.Entry<String, Double> e : p.genre.entrySet()) norm += Math.pow(e.getValue() * rarity(df, items.size(), e.getKey()), 2);
        for (double l : p.lang.values()) most = Math.max(most, l);
        List<Scored> left = new ArrayList<>();
        for (Item t : items) {
            Scored s = rule(t, p, df, items.size(), Math.sqrt(norm), most, year);
            if (model != null) s.s = 0.7 * model.of(t) + 0.3 * s.s;
            left.add(s);
        }
        left.sort((a, b) -> Double.compare(b.s, a.s));   // stable: the list's own order among equals
        List<Scored> out = new ArrayList<>();
        while (!left.isEmpty() && out.size() < 40) {   // only the part that is seen is mixed
            int best = 0;
            double top = -9;
            for (int i = 0; i < Math.min(left.size(), 30); i++) {
                double s = left.get(i).s;
                for (Scored o : out.subList(Math.max(0, out.size() - 3), out.size())) if (o.lead.equals(left.get(i).lead)) s -= 0.06;
                if (s > top + 1e-9) { top = s; best = i; }
            }
            out.add(left.remove(best));
        }
        out.addAll(left);
        List<Item> done = new ArrayList<>();
        for (Scored s : out) done.add(s.t);
        return done;
    }

    /** Lists taken in turns, each title once: what a row shows while nothing is known about you. */
    @SafeVarargs static List<Item> turns(List<Item>... lists) {
        Map<String, Item> out = new LinkedHashMap<>();
        int most = 0;
        for (List<Item> l : lists) most = Math.max(most, l.size());
        for (int i = 0; i < most; i++) for (List<Item> l : Arrays.asList(lists)) if (i < l.size()) out.putIfAbsent(l.get(i).id, l.get(i));
        return new ArrayList<>(out.values());
    }

    private Taste() { }
}
