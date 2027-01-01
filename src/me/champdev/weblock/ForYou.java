package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Home's own rows (desktop/ui/js/foryou.js on Windows): what fits what you watched, and films, series and anime by language.
 * This class fetches, Taste decides. Everything is worked out on the device: the history is not sent anywhere.
 * The rows are lists of the catalog like any other, named by `extra`: ROW + state + "|me|movie", "|because|tt123|anime", "|in|Hindi|series".
 */
final class ForYou {
    static final String ROW = "foryou=";
    static final String MOVIE = "movie", SERIES = "series", ANIME = "anime";

    /** Names a row; what you watched is part of the name, so a row is worked out again after you watched something. */
    static String row(String... what) { return ROW + Integer.toHexString(state().hashCode()) + "|" + String.join("|", what); }

    private static String state() {
        StringBuilder s = new StringBuilder();
        for (History.Entry e : watchedTitles()) s.append(e.id).append(e.episode).append(e.done).append(e.dur > 0 ? 10 * e.pos / e.dur : 0);
        for (Catalog.Title t : Catalog.mine()) s.append(t.id);
        return s.toString();
    }

    /** The history's catalog titles, newest first, without 18+ and live sites. */
    static List<History.Entry> watchedTitles() {
        List<History.Entry> out = new ArrayList<>();
        for (History.Entry e : History.list())
            if (e.id.startsWith("tt") && out.size() < 60 && (e.siteUrl == null || !Sites.adultSite(e.siteUrl) && !Sites.live(e.siteUrl))) out.add(e);
        return out;
    }

    /** Something to go by: a title watched or on My list. */
    static boolean any() { return !watchedTitles().isEmpty() || !Catalog.mine().isEmpty(); }

    /** The title "Because you watched" is about: the newest one you did not leave at once; null when there is none. */
    static History.Entry because() {
        for (History.Entry e : watchedTitles()) if (vote(e) >= 0.3) return e;
        return null;
    }

    /** Its episode, 2 for any of a later season; 0 for a film. */
    private static int episode(History.Entry e) {
        java.util.regex.Matcher m = History.SEASON_EP.matcher(String.valueOf(e.episode));
        return !m.find() ? 0 : m.group(1) != null && Integer.parseInt(m.group(1)) > 1 ? 2 : Integer.parseInt(m.group(2));
    }

    static double vote(History.Entry e) {
        return Taste.weight((System.currentTimeMillis() - e.time) / 86400000.0, e.done, e.dur > 0 ? (double) e.pos / e.dur : 0, episode(e));
    }

    /** A row's titles, best first. Null when nothing could be read. Off the main thread. */
    static List<Catalog.Title> list(String type, String extra) {
        String[] x = extra.split("\\|");
        if (x.length < 3) return null;
        Me me = me(x[0]);
        List<Catalog.Title> out = x[1].equals("me") ? forYou(me, x[2]) : x[1].equals("because") ? like(me, x[2], x[3]) : inLanguage(me, x[2], x[3]);
        if (!out.isEmpty()) Catalog.memo.put(type + "|" + extra, new Object[]{System.currentTimeMillis(), out});
        return out;
    }

    // ---- what you watched ----

    private static final class Me {
        String state = "";
        final List<Taste.Item> seen = new ArrayList<>();
        final Set<String> skip = new HashSet<>();
    }

    private static Me last = new Me();

    /** Your titles as votes, and the ids not to recommend. One thread works it out, the other rows wait for it. */
    private static synchronized Me me(String state) {
        if (last.state.equals(state)) return last;
        Me me = new Me();
        List<Taste.Item> votes = new ArrayList<>();
        for (History.Entry e : watchedTitles()) {
            Taste.Item v = vote(e.id, e.type.equals("series"), e.anime, vote(e));
            v.left = Taste.weight(0, e.done, e.dur > 0 ? (double) e.pos / e.dur : 0, episode(e)) < 0.2;
            votes.add(v);
        }
        for (Taste.Item v : votes) me.skip.add(v.id);
        for (Catalog.Title t : Catalog.mine()) if (t.id.startsWith("tt") && me.skip.add(t.id) && votes.size() < 75) votes.add(vote(t.id, t.series(), false, 0.4));
        votes.parallelStream().forEach(ForYou::describe);
        boolean all = true;
        for (Taste.Item v : votes) if (v.genres.isEmpty() && v.lang.isEmpty()) all = false; else me.seen.add(v);
        if (all) { me.state = state; last = me; }   // one that did not load is asked for again with the next row
        return me;
    }

    private static Taste.Item vote(String id, boolean series, boolean anime, double w) {
        Taste.Item v = new Taste.Item();
        v.id = id;
        v.kind = anime ? ANIME : series ? SERIES : MOVIE;
        v.w = w;
        return v;
    }

    /** Fills in a watched title's genres and language. Its page is read from disk however old it is: these do not change. */
    private static void describe(Taste.Item v) {
        String path = "/meta/" + (v.kind.equals(MOVIE) ? "movie" : "series") + "/" + v.id + ".json";
        File f = Catalog.file(path);
        try {
            String text = f.exists() ? Sites.readAll(new java.io.FileInputStream(f)) : Catalog.get(path, true);
            if (text == null) return;
            JSONObject meta = new JSONObject(text).optJSONObject("meta");
            if (meta == null) return;
            Catalog.Title t = Catalog.parse(meta, "series");
            v.genres = t.genres;
            v.year = t.year;
            v.lang = language(v.id, t.country);
            if (v.lang.equals("Japanese") && v.genres.contains("Animation")) v.kind = ANIME;
        } catch (IOException | JSONException ignored) { }
    }

    /** The language a title was made in: its country's, or the one of them whose list it is on; "" when that does not say. */
    private static String language(String id, String countries) {
        String name = countries.split(",")[0].trim();
        if (name.isEmpty()) return "";
        for (String iso : Locale.getISOCountries()) {
            if (!new Locale("", iso).getDisplayCountry(Locale.ENGLISH).equalsIgnoreCase(name)) continue;
            String[] own = Catalog.languages(iso);
            if (own.length == 1) return own[0];
            for (String l : own) for (String type : new String[]{"movie", "series"}) for (String part : new String[]{"popular", "top", "classic", "new"}) {
                List<Catalog.Title> list = file(type, part, l);
                for (Catalog.Title t : list) if (t.id.equals(id)) return l;
            }
        }
        return "";
    }

    /** The languages to offer, yours first: the audio you set, those you watch (known once a row was worked out), your country's, English; `all` adds every other one. */
    static List<String> languages(boolean all) {
        Set<String> out = new LinkedHashSet<>(), every = new java.util.TreeSet<>();
        for (String row : Catalog.LOCAL) every.addAll(Arrays.asList(row.substring(3).split(",")));
        String audio = App.prefs.getString("audioLang", "");
        if (!audio.isEmpty() && !audio.equals(PlayerActivity.ORIGINAL)) out.add(new Locale(audio).getDisplayLanguage(Locale.ENGLISH).replace("Chinese", "Mandarin"));
        out.addAll(Arrays.asList(App.prefs.getString("tasteLangs", "").split(",")));
        out.addAll(Arrays.asList(Catalog.languages(App.region())));
        out.add("English");
        out.retainAll(every);
        if (all) out.addAll(every);
        return new ArrayList<>(out);
    }

    // ---- rows ----

    /** "For you", one kind. Empty until something of that sort was watched. */
    private static List<Catalog.Title> forYou(Me me, String kind) {
        Object[] hit = Catalog.memo.get((kind.equals(MOVIE) ? "movie" : "series") + "|" + me.state + "|me|" + kind);
        if (hit != null) { @SuppressWarnings("unchecked") List<Catalog.Title> l = (List<Catalog.Title>) hit[1]; return l; }
        boolean some = false;
        for (Taste.Item s : me.seen) some |= s.kind.equals(ANIME) == kind.equals(ANIME);
        if (!some) return new ArrayList<>();
        Taste.Profile p = Taste.profile(me.seen, kind);
        List<String> langs = Taste.top(p.lang, 0.15);
        if (!kind.equals(ANIME)) App.prefs.edit().putString("tasteLangs", String.join(",", langs)).apply();   // the language line offers them first next time
        return rank(kind.equals(ANIME) ? animePool() : pool(kind, p, langs), p, me.skip, 40, me.seen, kind);
    }

    private static List<Catalog.Title> like(Me me, String id, String kind) {
        if (kind.equals(ANIME)) {   // what AniList's members recommend for it
            List<Catalog.Title> a = new ArrayList<>(Recs.anime(id));
            a.removeIf(t -> me.skip.contains(t.id));
            if (!a.isEmpty()) return a;
        }
        for (Taste.Item s : me.seen) {
            if (!s.id.equals(id)) continue;
            Taste.Profile p = Taste.profile(Collections.singletonList(s), s.kind);
            return rank(s.kind.equals(ANIME) ? animePool() : pool(s.kind, p, Taste.top(p.lang, 0)), p, me.skip, 40, null, "");   // one title is no history to learn from
        }
        return new ArrayList<>();
    }

    /** A language's films, series or anime, what fits you first. */
    private static List<Catalog.Title> inLanguage(Me me, String lang, String kind) {
        Set<String> skip = new HashSet<>(me.skip);
        List<Catalog.Title> above = forYou(me, kind);
        for (Catalog.Title t : above.subList(0, Math.min(14, above.size()))) skip.add(t.id);   // not what the row above shows
        return rank(!kind.equals(ANIME) ? part(kind, lang) : lang.equals("Japanese") ? animePool() : dubbed(lang), Taste.profile(me.seen, kind), skip, 60, me.seen, kind);
    }

    private static List<Catalog.Title> rank(Collection<Catalog.Title> list, Taste.Profile p, Set<String> skip, int max, List<Taste.Item> seen, String kind) {
        List<Taste.Item> items = new ArrayList<>();
        for (Catalog.Title t : list) {
            Taste.Item x = new Taste.Item();
            x.id = t.id;
            x.genres = t.genres;
            x.lang = t.lang;
            x.year = t.year;
            x.votes = t.votes;
            x.pop = t.pop;
            try { x.rating = Double.parseDouble(t.rating); } catch (NumberFormatException none) { x.rating = 0; }
            x.of = t;
            items.add(x);
        }
        List<Catalog.Title> out = new ArrayList<>();
        int year = java.time.LocalDate.now().getYear();
        for (Taste.Item x : Taste.rank(items, p, skip, year, seen == null ? null : Taste.learn(seen, items, kind, year))) if (out.size() < max) out.add((Catalog.Title) x.of);
        return out;
    }

    private static List<Catalog.Title> file(String type, String part, String lang) {
        List<Catalog.Title> l = Catalog.cached(type, "rank=" + part + ":" + lang);   // read once in ten minutes, not for every title
        if (l == null) l = Catalog.list(type, "rank=" + part + ":" + lang);
        return l == null ? new ArrayList<>() : l;
    }

    /** A language's popular, new and best rated titles in turns; the new ones include films nobody has heard of, and Japanese cartoons are anime. */
    private static List<Catalog.Title> part(String type, String lang) {
        List<Catalog.Title> fresh = new ArrayList<>();
        for (Catalog.Title t : file(type, "new", lang)) if (fresh.size() < 60 && (t.pop >= 2 || t.votes >= 10)) fresh.add(t);
        List<Catalog.Title> out = turns(Arrays.asList(file(type, "popular", lang), fresh, file(type, "top", lang)));
        if (lang.equals("Japanese")) out.removeIf(t -> t.genres.contains("Animation"));
        return out;
    }

    private static List<Catalog.Title> turns(List<List<Catalog.Title>> lists) {
        Map<String, Catalog.Title> out = new LinkedHashMap<>();
        int most = 0;
        for (List<Catalog.Title> l : lists) if (l != null) most = Math.max(most, l.size());
        for (int i = 0; i < most; i++) for (List<Catalog.Title> l : lists) if (l != null && i < l.size()) out.putIfAbsent(l.get(i).id, l.get(i));
        return new ArrayList<>(out.values());
    }

    /** Titles worth a look for a profile: the lists of its languages, its genres' most popular and what is popular now. */
    private static Collection<Catalog.Title> pool(String type, Taste.Profile p, List<String> langs) {
        List<String> extras = new ArrayList<>();
        extras.add("");
        for (String g : Taste.top(p.genre, 0)) for (String known : Catalog.GENRES) if (known.equalsIgnoreCase(g) && extras.size() < 4) extras.add("genre=" + known);
        Map<String, Catalog.Title> out = new LinkedHashMap<>();
        for (List<Catalog.Title> l : langs.stream().limit(3).parallel().map(l -> part(type, l)).collect(Collectors.toList())) for (Catalog.Title t : l) out.putIfAbsent(t.id, t);
        for (List<Catalog.Title> l : extras.parallelStream().map(x -> Catalog.list(type, x)).collect(Collectors.toList())) {
            if (l != null) for (Catalog.Title t : l) {
                if (out.containsKey(t.id)) continue;
                if (t.lang.isEmpty()) t.lang = "English";   // the catalog does not say: what is on none of your languages' lists mostly is
                out.put(t.id, t);
            }
        }
        return out.values();
    }

    private static List<Catalog.Title> animePool() {
        List<Catalog.Title> out = turns(Arrays.asList(Catalog.list("series", Catalog.TRENDING_ANIME), Catalog.kitsu("kitsu-anime-airing", new int[]{0}, 0, false),
            Catalog.kitsu("kitsu-anime-popular", new int[]{0, 40, 60, 80}, 0, false)));
        out.removeIf(t -> t.rating.isEmpty() || t.name.matches(".*\\bCMs?\\b.*"));   // Kitsu lists adverts too
        for (Catalog.Title t : out) t.lang = "Japanese";
        return out;
    }

    // ---- anime with a dub ----

    /** The anime of assets/dubs.json (made by scripts/anime-dubs.py) that have a dub in the language, most popular first. */
    private static List<Catalog.Title> dubbed(String lang) {
        List<String> names = lang.equals("Mandarin") ? Arrays.asList("Chinese") : lang.equals("Malay") ? Arrays.asList("Malaysian") : lang.equals("Tagalog") ? Arrays.asList("Filipino", "Tagalog") : Arrays.asList(lang);
        List<Catalog.Title> out = new ArrayList<>();
        try {
            JSONArray all = new JSONArray(Sites.readAll(App.app.getAssets().open("dubs.json")));
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.getJSONObject(i);
                if (Collections.disjoint(Arrays.asList(Catalog.joined(o.getJSONArray("dubs"), 40).split(", ")), names)) continue;
                Catalog.Title t = Catalog.brandTitle(o);
                if (t == null) continue;
                t.anime = true;
                out.add(t);
            }
        } catch (IOException | JSONException e) {
            android.util.Log.w("ForYou", "dubs: " + e.getMessage());
        }
        return out;
    }

    private ForYou() { }
}
