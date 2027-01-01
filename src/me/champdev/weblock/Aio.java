package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * AIOMetadata: the app's own setup on a public instance, or the viewer's own link (Settings). Title pages get its artwork, logo, cast
 * and age rating on top of Cinemeta's, the app's lists come from it where it has them, search asks it first, and the viewer's own
 * setup adds its home catalogs to Home. Cinemeta and the built-in lists are what is left when it can't be reached.
 */
final class Aio {
    /** A Home row's `extra`: ROW + "movie/tmdb.top" (the catalog's type and id). */
    static final String ROW = "aio=";
    static final java.util.concurrent.ExecutorService lane = java.util.concurrent.Executors.newCachedThreadPool();

    /** A page of the setup's titles, with how many it served: its skip counts those, also the ones left out here (no IMDb id). */
    static final class Page extends ArrayList<Catalog.Title> {
        int served;
    }

    /** The app's own setup on a public instance (TMDB, TVDB and Fanart keys of its own): only the lists the app uses, none on Home. */
    // ponytail: one public instance for everyone; host our own if it slows down or goes away
    static final String DEFAULT = "https://aiometadata.elfhosted.com/stremio/c4de7c76-33cf-4043-bea0-aa539117a10d";

    /** The viewer's own setup ("https://host/stremio/<uuid>"), "" = none. Private (anyone with it can use the setup): never logged. */
    static String own() {
        return App.prefs.getString("aioUrl", "");
    }

    /** The setup in use: the viewer's own, else the app's. */
    static String base() {
        return own().isEmpty() ? DEFAULT : own();
    }

    static boolean on() {
        return !base().isEmpty();
    }

    /** Settings value: the own setup's host, else "Built-in". */
    static String host() {
        return own().isEmpty() ? App.t(R.string.aio_default) : own().replaceFirst("^https?://", "").replaceFirst("/.*$", "");
    }

    /** A pasted link as a base address: stremio:// is https://, /manifest.json and /configure go. "" when it is not a web address. */
    static String clean(String link) {
        String s = link.trim().replaceFirst("(?i)^stremio://", "https://").replaceAll("/+$", "").replaceFirst("/(manifest\\.json|configure)$", "").replaceAll("/+$", "");
        try {
            java.net.URI u = new java.net.URI(s);
            boolean web = ("https".equals(u.getScheme()) || "http".equals(u.getScheme())) && u.getHost() != null;
            return web && u.getRawQuery() == null && u.getRawFragment() == null && u.getUserInfo() == null ? s : "";
        } catch (java.net.URISyntaxException e) {
            return "";
        }
    }

    // ---- what the setup offers ----

    /** Whether a manifest serves title data (its resources name "meta", as text or as {name}). */
    static boolean hasMeta(String manifest) {
        try {
            JSONArray r = new JSONObject(manifest).getJSONArray("resources");
            for (int i = 0; i < r.length(); i++) {
                Object o = r.get(i);
                if ("meta".equals(o instanceof JSONObject ? ((JSONObject) o).optString("name") : String.valueOf(o))) return true;
            }
        } catch (JSONException ignored) { }
        return false;
    }

    /** {type, id, name} of the catalogs a manifest shows on home: marked showInHome (or unmarked) and needing nothing typed or picked. */
    static List<String[]> homeCatalogs(String manifest) {
        List<String[]> out = new ArrayList<>();
        try {
            JSONArray cats = new JSONObject(manifest).getJSONArray("catalogs");
            for (int i = 0; i < cats.length(); i++) {
                JSONObject c = cats.getJSONObject(i);
                if (!c.optBoolean("showInHome", true) || c.optString("id").isEmpty() || required(c, null)) continue;
                out.add(new String[]{c.optString("type"), c.optString("id"), plain(c.optString("name", c.optString("id")))});
            }
        } catch (JSONException ignored) { }
        return out;
    }

    /** A catalog's name without the data source in front ("TMDB Popular" -> "Popular", "MAL Airing Now" -> "Airing Now"): rows don't name where the data comes from. */
    static String plain(String name) {
        String s = name.replaceFirst("(?i)^(TMDB|TVDB|MAL|MyAnimeList|AniList|Trakt|MDBList|Simkl|Letterboxd|IMDb|Kitsu|TVmaze|LumiereDB|Lumiere|StremThru|FlixPatrol|PublicMetaDB|MovieLens|AIOMetadata|AIOM)\\b\\s*[:\\-\u2013\u00b7|]?\\s*", "").trim();
        return s.isEmpty() ? name : s;
    }

    /** Whether a catalog needs an extra (`name` = that one only; null = any) before it lists anything. */
    static boolean required(JSONObject catalog, String name) {
        JSONArray extra = catalog.optJSONArray("extra");
        for (int i = 0; extra != null && i < extra.length(); i++) {
            JSONObject e = extra.optJSONObject(i);
            if (e != null && e.optBoolean("isRequired") && (name == null || name.equals(e.optString("name")))) return true;
        }
        return name == null && catalog.optJSONArray("extraRequired") != null && catalog.optJSONArray("extraRequired").length() > 0;
    }

    /** A person's titles of a kind (the setup's People Search) as a list's extra for loadPage; null when the setup has no such search. */
    static String person(String type, String name) {
        JSONObject r = root();
        JSONArray cats = r == null ? null : r.optJSONArray("catalogs");
        for (int i = 0; cats != null && i < cats.length(); i++) {
            JSONObject c = cats.optJSONObject(i);
            if (c != null && c.optString("type").equals(type) && c.optString("id").startsWith("people_search."))
                return ROW + type + "/" + c.optString("id") + "/search=" + android.net.Uri.encode(name);
        }
        return null;
    }

    /** The id of the manifest's search catalog for a kind ("search.movie"), "" when it has none. */
    static String searchCatalog(String manifest, String type) {
        try {
            JSONArray cats = new JSONObject(manifest).getJSONArray("catalogs");
            for (int i = 0; i < cats.length(); i++) {
                JSONObject c = cats.getJSONObject(i);
                if (c.optString("type").equals(type) && c.optString("id").startsWith("search.") && required(c, "search")) return c.optString("id");
            }
        } catch (JSONException ignored) { }
        return "";
    }

    static final java.util.concurrent.atomic.AtomicBoolean refreshing = new java.util.concurrent.atomic.AtomicBoolean();
    static String manifestText, manifestUrl;   // the file as read last, and which one: read again only when it changed
    static long manifestStamp;

    /**
     * The manifest as last read (any age, so Home can draw its rows at once); a copy older than the catalog's six hours is read again
     * behind, one download at a time (every list asks this, a title page once per cast member).
     */
    static synchronized String manifest() {
        if (!on()) return null;
        String url = base() + "/manifest.json";
        java.io.File f = Catalog.file(url);
        long stamp = f.exists() ? f.lastModified() : 0;
        if ((stamp == 0 || System.currentTimeMillis() - stamp > Catalog.TTL) && refreshing.compareAndSet(false, true))
            App.io.execute(() -> { try { Catalog.get(url, true); } finally { refreshing.set(false); } });
        if (stamp == 0) return null;
        if (!url.equals(manifestUrl) || stamp != manifestStamp) {
            try {
                manifestText = Sites.readAll(new java.io.FileInputStream(f));
                manifestUrl = url;
                manifestStamp = stamp;
            } catch (java.io.IOException e) {
                return manifestText;
            }
        }
        return manifestText;
    }

    /** The Home rows: {type, id, name}; none without a link or before its manifest was first read. Not the lists Home already has from the setup (see forList). */
    static List<String[]> rows() {
        String m = manifest();
        List<String[]> out = m == null ? new ArrayList<>() : homeCatalogs(m);
        out.removeIf(c -> OWN.contains(c[1]) || c[1].startsWith("streaming."));
        return out;
    }

    // ---- the app's own lists (Popular, genres, languages, New, anime, platforms), from the setup when it has them ----

    /** The setup's catalogs the app's own rows and tabs are built from. */
    static final java.util.Set<String> OWN = new java.util.HashSet<>(java.util.Arrays.asList(
        "tmdb.top", "tmdb.trending", "tmdb.year", "tmdb.language", "mal.airing", "mal.season_top", "mal.most_popular", "mal.top_anime"));

    static String rootText;   // the manifest as parsed last: every list asks it, so it is parsed once
    static JSONObject root;

    static synchronized JSONObject root() {
        String m = manifest();
        if (m == null) return null;
        if (m != rootText) {   // the same text object until the file changes (manifest())
            try { root = new JSONObject(m); } catch (JSONException e) { root = new JSONObject(); }
            rootText = m;
        }
        return root;
    }

    /** The setup's catalog of a kind with this id, null when it has none. */
    static JSONObject catalog(String type, String id) {
        JSONObject r = root();
        JSONArray cats = r == null ? null : r.optJSONArray("catalogs");
        for (int i = 0; cats != null && i < cats.length(); i++) {
            JSONObject c = cats.optJSONObject(i);
            if (c != null && c.optString("type").equals(type) && c.optString("id").equals(id)) return c;
        }
        return null;
    }

    /**
     * The catalog's own name for one of the app's genres, languages or years ("Sci-Fi" -> "Science Fiction", a series' "Action"
     * -> "Action & Adventure"); "" = none asked for ("None" when the catalog wants one); null when it has no such option.
     */
    static String option(JSONObject catalog, String want) {
        JSONArray extra = catalog.optJSONArray("extra"), opts = null;
        boolean required = false;
        for (int i = 0; extra != null && i < extra.length(); i++) {
            JSONObject e = extra.optJSONObject(i);
            if (e != null && e.optString("name").equals("genre")) { opts = e.optJSONArray("options"); required = e.optBoolean("isRequired"); }
        }
        List<String> all = new ArrayList<>();
        for (int i = 0; opts != null && i < opts.length(); i++) all.add(opts.optString(i));
        if (want.isEmpty()) return !required ? "" : all.contains("None") ? "None" : null;
        String alias = want.equalsIgnoreCase("Sci-Fi") ? "Science Fiction" : want;
        for (String o : all) if (o.equalsIgnoreCase(want) || o.equalsIgnoreCase(alias)) return o;
        for (String o : all) for (String part : o.split("\\s*&\\s*")) if (part.equalsIgnoreCase(want)) return o;
        return null;
    }

    /** A catalog's address with a genre option ("" none) and a skip; null when the setup has no such catalog or option. */
    static String url(String type, String id, String want, int skip) {
        JSONObject c = catalog(type, id);
        String genre = c == null ? null : option(c, want);
        if (genre == null) return null;
        String extra = (genre.isEmpty() ? "" : "genre=" + android.net.Uri.encode(genre)) + (skip > 0 ? (genre.isEmpty() ? "" : "&") + "skip=" + skip : "");
        return base() + "/catalog/" + type + "/" + id + (extra.isEmpty() ? "" : "/" + extra) + ".json";
    }

    /**
     * The setup's address for one of the app's lists (Catalog.list's type and extra): Popular from TMDB Trending, its genres from TMDB Popular,
     * anime from MAL, a platform from its streaming catalog. Null when the setup lacks it (the built-in source is used then), and
     * for the lists built from several (languages: forLanguage, New: forYear).
     */
    static String forList(String type, String extra) {
        if (!on()) return null;
        // "genre=X&skip=N": X may hold an & of its own (a series' "Action & Adventure"), so skip is read off the end
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^|&)skip=(\\d+)$").matcher(extra);
        int skip = m.find() ? Integer.parseInt(m.group(1)) : 0;
        String rest = extra.replaceFirst("(?:^|&)skip=\\d+$", ""), genre = rest.startsWith("genre=") ? rest.substring(6) : "";
        if (extra.equals(Catalog.NEW_ANIME)) return url("anime", "mal.airing", "", 0);
        if (extra.equals(Catalog.TRENDING_ANIME)) return first(new String[]{"mal.season_top", "mal.most_popular", "mal.top_anime"}, 0);
        if (genre.equals(Catalog.POPULAR_ANIME)) return first(new String[]{"mal.most_popular", "mal.top_anime"}, skip);
        if (genre.startsWith(Catalog.PLATFORM)) {   // "platform:nfx", one genre of it "platform:nfx:Action"
            String[] p = genre.substring(Catalog.PLATFORM.length()).split(":", 2);
            return url(type, "streaming." + (p[0].equals("jhs") ? "hst" : p[0]), p.length > 1 ? p[1] : "", skip);   // the setup calls JioHotstar hst
        }
        if (rest.startsWith("search=") || genre.startsWith(Catalog.LANG) || genre.equals(Catalog.NEW) || extra.startsWith("local=") || extra.startsWith("rank=")) return null;
        // Popular is what is watched this week: the setup's "TMDB Popular" is newest first (the same titles as New)
        String trending = genre.isEmpty() ? url(type, "tmdb.trending", "Week", skip) : null;
        return trending != null ? trending : url(type, "tmdb.top", genre, skip);
    }

    static String first(String[] ids, int skip) {
        for (String id : ids) {
            String u = url("anime", id, "", skip);
            if (u != null) return u;
        }
        return null;
    }

    /** A language's most popular titles (`name` as the app calls it: "Mandarin", "Gujarati"), null when the setup lacks the list or the language. */
    static String forLanguage(String type, String name, int skip) {
        if (!on()) return null;
        String n = Catalog.ADDON_NAMES.getOrDefault(name, name), u = n.isEmpty() || name.isEmpty() ? null : url(type, "tmdb.language", n, skip);
        return u != null || name.isEmpty() ? u : url(type, "tmdb.language", name, skip);   // "Gujarati": the TMDB addon lacks it, the setup may not
    }

    /** A year's titles, most popular first; null when the setup lacks the list or the year. */
    static String forYear(String type, int year, int skip) {
        return on() ? url(type, "tmdb.year", String.valueOf(year), skip) : null;
    }

    /**
     * One of those lists, read (`diskOnly`: only a fresh copy on disk); null when it can't be had. A platform's whole list is five
     * of the setup's pages (about 100, as the built-in list had): its page splits them into Popular, Top rated, New and genres.
     */
    static List<Catalog.Title> read(String type, String extra, boolean diskOnly) {
        if (!extra.startsWith("genre=" + Catalog.PLATFORM) || extra.contains("skip=")) {
            String u = forList(type, extra);
            return u == null ? null : read(u, diskOnly);
        }
        List<List<Catalog.Title>> pages = java.util.stream.IntStream.range(0, 5).parallel().mapToObj(i -> {
            String u = forList(type, extra + (i == 0 ? "" : "&skip=" + i * 20));
            return u == null ? null : read(u, diskOnly);
        }).collect(java.util.stream.Collectors.toList());
        if (pages.get(0) == null || diskOnly && pages.contains(null)) return null;
        java.util.Map<String, Catalog.Title> all = new java.util.LinkedHashMap<>();
        Page out = new Page();
        for (List<Catalog.Title> p : pages) if (p != null) {
            for (Catalog.Title t : p) all.putIfAbsent(t.id, t);
            out.served += p instanceof Page ? ((Page) p).served : p.size();
        }
        out.addAll(all.values());
        return out;
    }

    /** One page of the setup, read (`diskOnly`: only a fresh copy on disk); null when it can't be had. */
    static List<Catalog.Title> read(String url, boolean diskOnly) {
        String text = diskOnly ? Catalog.disk(url) : Catalog.get(url, true);
        String type = url.replaceFirst("^.*/catalog/([^/]+)/.*$", "$1");
        return text == null ? null : parse(text, type, App.region());
    }

    // ---- lists ----

    /**
     * One of the setup's lists (`spec` = "movie/tmdb.top", with what it asks "movie/people_search.people_search_movie/search=Chris%20Pratt",
     * a later page "...&skip=40"). Null when it can't be reached.
     */
    static List<Catalog.Title> list(String spec, boolean diskOnly) {
        String[] parts = spec.split("&skip=", 2), p = parts[0].split("/", 3);
        if (!on() || p.length < 2) return null;
        boolean later = parts.length > 1 && parts[1].matches("\\d+") && !parts[1].equals("0");
        String extra = p.length > 2 ? "/" + p[2] + (later ? "&skip=" + parts[1] : "") : later ? "/skip=" + parts[1] : "";
        String url = base() + "/catalog/" + android.net.Uri.encode(p[0]) + "/" + android.net.Uri.encode(p[1]) + extra + ".json";   // a setup may name its own types ("Up next")
        String text = diskOnly ? Catalog.disk(url) : Catalog.get(url, true);
        return text == null ? null : parse(text, p[0], App.region());
    }

    /** Search through the setup's own search for a kind; null when it has none or can't be reached (Cinemeta is asked then). */
    static List<Catalog.Title> search(String type, String extra) {
        String m = manifest(), id = m == null ? "" : searchCatalog(m, type);
        if (id.isEmpty()) return null;
        String text = Catalog.get(base() + "/catalog/" + type + "/" + id + "/" + extra + ".json", false);
        List<Catalog.Title> out = text == null ? null : parse(text, type, App.region());
        return out == null || out.isEmpty() ? null : out;
    }

    /** A catalog's titles under their IMDb ids (the sites, subtitles and trackers go by it): titles without one are left out. `region`: for the age rating. */
    static List<Catalog.Title> parse(String json, String catalogType, String region) {
        Page out = new Page();
        try {
            JSONArray metas = new JSONObject(json).getJSONArray("metas");
            out.served = metas.length();
            for (int i = 0; i < metas.length(); i++) {
                JSONObject o = metas.getJSONObject(i);
                Catalog.Title t = title(o, catalogType, region);
                if (t != null) out.add(t);
            }
        } catch (JSONException ignored) { }
        return Catalog.released(out);
    }

    /** One of the addon's metas as a Title (its videos counted the IMDb way); null without an IMDb id or a name. */
    static Catalog.Title title(JSONObject o, String catalogType, String region) throws JSONException {
        String id = o.optString("id"), imdb = id.startsWith("tt") ? id : o.optString("imdb_id", o.optString("_imdbId"));
        String kind = o.optString("type");
        if (!kind.equals("movie") && !kind.equals("series")) kind = catalogType.endsWith("movie") ? "movie" : "series";   // "anime" catalogs
        if (!imdb.startsWith("tt") || o.optString("name").isEmpty()) return null;
        Catalog.Title t = Catalog.parse(o, kind);
        t.id = imdb.replaceFirst(":.*$", "");
        if (!t.rating.matches("\\d+(\\.\\d+)?")) t.rating = "";   // "N/A" when IMDb has none
        if (t.tmdb.isEmpty() && o.optInt("_tmdbId") > 0) t.tmdb = String.valueOf(o.optInt("_tmdbId"));
        t.anime = catalogType.startsWith("anime") || o.optInt("_malId") > 0 || o.optInt("mal_id") > 0;
        t.logo = o.optString("logo");
        t.age = age(o, region);
        JSONObject x = o.optJSONObject("app_extras");
        JSONArray cast = x == null ? null : x.optJSONArray("cast");
        for (int i = 0; cast != null && i < cast.length() && t.people.size() < 20; i++) {
            JSONObject p = cast.getJSONObject(i);
            if (!p.optString("name").isEmpty()) t.people.add(new String[]{p.optString("name"), p.optString("character"), p.optString("photo")});
        }
        return t;
    }

    /** The age rating for a country ("IN" -> "U/A 16+"), else the US one, else the addon's own pick; "" when there is none. */
    static String age(JSONObject meta, String country) {
        JSONObject x = meta.optJSONObject("app_extras");
        if (x == null) return "";
        JSONObject all = x.optJSONObject("certifications");
        String v = text(all, country == null ? "" : country.toUpperCase(java.util.Locale.ROOT));
        if (v.isEmpty()) v = text(all, "US");
        if (v.isEmpty()) v = text(x, "certificationLocal");
        if (v.isEmpty()) v = text(x, "certification");
        v = v.replaceFirst("\\s+-\\s.*$", "").trim();   // MAL's "PG-13 - Teens 13 or older": the badge says PG-13
        return v.matches("(?i)NR|Not Rated|Unrated|None") ? "" : v;   // "not rated" is no rating
    }

    /** A text field, "" when it is missing or null (optString makes JSON null "null"). */
    static String text(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key).trim();
    }

    // ---- one title ----

    /** The addon's data for a title, null when it has none or can't be reached. Network: off the main thread. */
    static Catalog.Title meta(String type, String id) {
        if (!on() || id == null || id.isEmpty()) return null;
        String text = Catalog.get(base() + "/meta/" + type + "/" + android.net.Uri.encode(id) + ".json", true);
        if (text == null) return null;
        try {
            JSONObject o = new JSONObject(text).getJSONObject("meta");
            return title(o, type, App.region());
        } catch (JSONException e) {
            return null;
        }
    }

    /** What titles' own pages said, by IMDb id: {age rating, IMDb rating} ("" = none). Asked once per run. */
    static final java.util.Map<String, String[]> pages = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.util.concurrent.ExecutorService pagePool = java.util.concurrent.Executors.newFixedThreadPool(2);   // two at a time: a public instance

    /**
     * A tile's details from the title's own page in the setup, for a list that is not the setup's (AnantPlay's own lists, a list
     * entry without an age rating): its age rating and IMDb rating go into `t`, then `done` runs on the main thread.
     */
    static void details(Catalog.Title t, Runnable done) {
        String[] known = pages.get(t.id);
        if (known != null) { apply(t, known); done.run(); return; }
        pagePool.execute(() -> {
            Catalog.Title full = meta(t.type, t.id);
            String[] got = full == null ? new String[]{"", ""} : new String[]{full.age, full.rating};
            pages.put(t.id, got);
            App.main.post(() -> { apply(t, got); done.run(); });
        });
    }

    static void apply(Catalog.Title t, String[] got) {
        if (!got[0].isEmpty()) t.age = got[0];
        if (!got[1].isEmpty()) t.rating = got[1];
    }

    // ---- Settings ----

    /** Settings, AIOMetadata: asks for the link (empty turns it off) and keeps it once its manifest answers with title data; then `done` runs. */
    static void edit(android.app.Activity a, Runnable done) {
        android.widget.EditText in = WebActivity.field(a, "https://…/manifest.json", android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        in.setText(own().isEmpty() ? "" : own() + "/manifest.json");
        in.setSingleLine(true);
        android.app.AlertDialog dialog = new Popup(a).setTitle("AIOMetadata").setMessage(App.t(R.string.aio_help))
            .setView(WebActivity.box(a, in)).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).show();
        android.widget.Button ok = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        ok.setOnClickListener(v -> {
            String typed = in.getText().toString().trim(), url = clean(typed);
            if (typed.isEmpty()) { keep(""); dialog.dismiss(); done.run(); return; }
            if (url.isEmpty()) { in.setError(App.t(R.string.aio_bad)); return; }
            ok.setEnabled(false);
            App.io.execute(() -> {
                Catalog.file(url + "/manifest.json").delete();   // read it now, not a copy from before the setup changed
                String m = Catalog.get(url + "/manifest.json", true);
                boolean good = m != null && hasMeta(m);
                App.main.post(() -> {
                    if (!dialog.isShowing()) return;   // cancelled while it was checked: nothing is kept
                    ok.setEnabled(true);
                    if (!good) { in.setError(App.t(R.string.aio_bad)); return; }
                    keep(url);
                    dialog.dismiss();
                    done.run();
                });
            });
        });
    }

    static void keep(String url) {
        App.prefs.edit().putString("aioUrl", url).apply();
        Catalog.memo.clear();
    }
}
