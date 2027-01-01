package me.champdev.weblock;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The streaming sites of the "sites" sources the user added (Settings, Sources), merged, plus the user's own sites. */
final class Sites {
    static final int ROW_MAX = 14;

    static final class Site {
        String name, url, tags = "", group = "";   // group = the section of its list it came from
        List<String> tagList = new ArrayList<>();

        /** Its list says that its films come in several audio languages. */
        boolean multiAudio() { for (String t : tagList) if (t.matches("(?i).*(dual|multi)[ -]?(audio|lang).*")) return true; return false; }

        final List<String> mirrors = new ArrayList<>();
        boolean pick, index, adult;
        private String key;

        /** Its host without the ending ("7movies" of 7movies.ws), read off the address once: Home asks for every site per card. */
        String key() {
            if (key == null) key = url == null ? "" : name(hostOf(url));
            return key;
        }
    }

    private static org.json.JSONObject deeplinks;

    /** Title links: host -> {movie, tv, episode, anime} URL templates, merged from every "deeplinks" source (the first added wins a host). */
    private static synchronized org.json.JSONObject deeplinks() {
        if (deeplinks == null) {
            deeplinks = new org.json.JSONObject();
            for (Sources.Source src : Sources.added(Sources.DEEPLINKS)) {
                try {
                    org.json.JSONObject o = new org.json.JSONObject(Sources.read(Sources.data(src)));
                    for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                        String host = it.next();
                        if (!deeplinks.has(host)) deeplinks.put(host, o.get(host));
                        if (!host.startsWith("@") && !deeplinks.has("~" + name(host))) deeplinks.put("~" + name(host), o.get(host));
                    }
                } catch (JSONException ignored) { }
            }
        }
        return deeplinks;
    }

    /** Sites that check fetch and friends as they start, so frame.js hooks them late: the table's "@late" list of host names without the ending. */
    static String lateHosts() {
        org.json.JSONArray out = new org.json.JSONArray(), late = deeplinks().optJSONArray("@late");
        for (int i = 0; late != null && i < late.length(); i++) if (late.optString(i).matches("[a-z0-9-]+")) out.put(late.optString(i));
        return out.toString();
    }

    /** Re-read the table after a refresh brought a new one. */
    static synchronized void reloadDeeplinks() {
        deeplinks = null;
        ruleCache.clear();
        checkedAt = 0;   // the sources changed: the next look at the site lists goes to the files
    }

    /** The title's own page on a site we know the address pattern of (by TMDB or IMDb id); null means search for the name instead. */
    static String deeplink(String siteUrl, Catalog.Title t) {
        Map<String, String> v = new java.util.HashMap<>();
        v.put("tmdb", t.tmdb);
        v.put("imdb", t.id.startsWith("tt") ? t.id : "");
        return link(siteUrl, t.series() ? "tv" : "movie", v);
    }

    /** Whether the site has an address of this kind ("episode" for one TV episode, "anime" for one anime episode). */
    static boolean hasLink(String siteUrl, String key) {
        org.json.JSONObject site = rules(siteUrl);
        return site != null && !site.optString(key).isEmpty();
    }

    /**
     * Sites that make you pass Cloudflare's "verify you are human" check first: marked in the title links ("cloudflare": true) or
     * seen by the app (a "Just a moment" page). Listed last. By name, so a move to a new ending keeps the mark.
     */
    static boolean cloudflare(String siteUrl) {
        org.json.JSONObject site = rules(siteUrl);
        if (site != null && site.optBoolean("cloudflare")) return true;
        String seen = App.prefs.getString("cfSites", "|");
        return !seen.equals("|") && seen.contains("|" + name(hostOf(siteUrl)) + "|");   // none seen yet (the usual case): no address to read
    }

    static void markCloudflare(String siteUrl) {
        String list = App.prefs.getString("cfSites", "|"), key = "|" + name(hostOf(siteUrl)) + "|";
        if (!list.contains(key)) App.prefs.edit().putString("cfSites", list + key.substring(1)).apply();
    }

    /** Whether the title-links table marks the site as checked to play in the app ("stable": true). */
    static boolean stable(String siteUrl) {
        org.json.JSONObject site = rules(siteUrl);
        return site != null && site.optBoolean("stable");
    }

    /** Whether the site's anime address says Sub or Dub. */
    static boolean hasAudioLink(String siteUrl) {
        org.json.JSONObject site = rules(siteUrl);
        return site != null && site.optString("anime").contains("{audio}");
    }

    /**
     * Whether a site is for live sports or TV only (in the Sports or Live TV list and no other, also under another ending:
     * matchora.pro is matchora.st): what plays there is not Continue watching.
     */
    static boolean live(String siteUrl) {
        if (siteUrl == null) return false;
        String key = name(hostOf(siteUrl));
        boolean live = false;
        for (Map.Entry<String, List<Site>> c : load().entrySet())
            for (Site s : c.getValue())
                if (s.url != null && s.key().equals(key)) {
                    if (!c.getKey().equals(Cats.SPORTS) && !c.getKey().equals(Cats.LIVE)) return false;
                    live = true;
                }
        return live;
    }

    /** Whether a site is in one of the lists for movies, series, anime or more (any but Sports and Live TV), under any ending. */
    static boolean general(String siteUrl) {
        if (siteUrl == null) return false;
        String key = name(hostOf(siteUrl));
        for (Map.Entry<String, List<Site>> c : load().entrySet())
            if (!c.getKey().equals(Cats.SPORTS) && !c.getKey().equals(Cats.LIVE))
                for (Site s : c.getValue()) if (s.url != null && s.key().equals(key)) return true;
        return false;
    }

    // ---- the sites you use: how many different titles you played on each (by name: a move to a new ending keeps them) ----

    private static Map<String, Integer> plays;   // site name -> titles played, read once

    /** A title played on a site (once per title). Main thread. */
    static synchronized void played(String siteUrl, String title) {
        if (siteUrl == null || title == null || title.isEmpty()) return;
        try {
            JSONObject all = playsJson(), site = all.optJSONObject(name(hostOf(siteUrl)));
            if (site == null) all.put(name(hostOf(siteUrl)), site = new JSONObject());
            if (site.has(title)) return;
            site.put(title, 1);
            App.prefs.edit().putString("sitePlays", all.toString()).apply();
            plays = null;
        } catch (JSONException ignored) { }
    }

    /** How many different titles you played on the site. */
    static synchronized int plays(Site s) {
        if (plays == null) {
            plays = new java.util.HashMap<>();
            JSONObject all = playsJson();
            for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject titles = all.optJSONObject(k);
                if (titles != null) plays.put(k, titles.length());
            }
        }
        Integer n = plays.get(s.key());
        return n == null ? 0 : n;
    }

    /** {site name: {title: 1}}; the first time, made from Continue watching (what you played before this was counted). */
    private static JSONObject playsJson() {
        try {
            if (App.prefs.contains("sitePlays")) return new JSONObject(App.prefs.getString("sitePlays", "{}"));
            JSONObject all = new JSONObject();
            for (History.Entry e : History.list()) {
                if (e.siteUrl == null || e.title == null || e.title.isEmpty()) continue;
                String k = name(hostOf(e.siteUrl));
                if (!all.has(k)) all.put(k, new JSONObject());
                all.getJSONObject(k).put(History.same(e.title), 1);
            }
            App.prefs.edit().putString("sitePlays", all.toString()).apply();
            return all;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static String hostOf(String url) {
        return String.valueOf(Uri.parse(url).getHost()).replaceFirst("^www\\.", "");
    }

    /** A host without its ending: "7movies.ac" and "7movies.ws" are the same site moved to a new address. */
    // ponytail: two different sites sharing a name (moonflix.website, moonflix.com) would share rules; key by mirrors if that bites
    static String name(String host) {
        return host.replaceFirst("\\.[^.]+$", "");
    }

    /** A site's link rules: by its host, else by the same name under another ending (the list moved it, the table still has the old one). */
    private static org.json.JSONObject rules(String siteUrl) {
        org.json.JSONObject got = ruleCache.get(siteUrl);   // the host is read off the address once per site: ranking a title's sites asks hundreds of times
        if (got == null) {
            org.json.JSONObject all = deeplinks(), hit = all.optJSONObject(hostOf(siteUrl));
            got = hit != null ? hit : all.optJSONObject("~" + name(hostOf(siteUrl)));
            ruleCache.put(siteUrl, got == null ? NO_RULES : got);
        }
        return got == NO_RULES ? null : got;
    }

    private static final java.util.Map<String, org.json.JSONObject> ruleCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static final org.json.JSONObject NO_RULES = new org.json.JSONObject();

    /** Whether two addresses are the same site, also after it moved to a new ending (a pick saved before the move still counts). */
    static boolean same(String a, String b) {
        return a.equals(b) || !a.isEmpty() && !b.isEmpty() && name(hostOf(a)).equals(name(hostOf(b))) && path(a).equals(path(b));
    }

    private static String path(String url) {
        String p = Uri.parse(url).getPath();
        return p == null ? "" : p.replaceFirst("/$", "");
    }

    /**
     * A site's address of one kind (movie, tv, episode, anime) with its {placeholders} filled from vars: tmdb, imdb, season, episode,
     * anilist, mal, kitsu, anidb, audio (sub or dub; the site's "audio" map turns it into what its address says). Null when the site
     * has no such address or a value it needs is missing.
     */
    static String link(String siteUrl, String key, Map<String, String> vars) {
        Uri u = Uri.parse(siteUrl);
        org.json.JSONObject site = rules(siteUrl);
        String tpl = site == null ? "" : site.optString(key);
        if (tpl.isEmpty()) return null;
        org.json.JSONObject audio = site.optJSONObject("audio");
        java.util.regex.Matcher m = Pattern.compile("\\{(\\w+)\\}").matcher(tpl);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String v = vars.get(m.group(1));
            if (m.group(1).equals("audio") && v != null && audio != null) v = audio.optString(v, v);
            if (v == null || v.isEmpty()) return null;
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(Uri.encode(v)));
        }
        m.appendTail(out);
        String path = out.toString();
        return path.startsWith("http") ? path : u.getScheme() + "://" + u.getHost() + path;
    }

    /** Row -> sites and language -> sites, in display order. Parsed once per file version: every tab asks for these. */
    static Map<String, List<Site>> loaded, langs;
    static long loadedAt = -1;

    static long stamp() {
        long n = 0;
        for (Sources.Source src : Sources.added(Sources.SITES)) {
            File f = Sources.data(src);
            n = n * 31 + f.lastModified() + f.length() + src.url.hashCode();
        }
        return n;
    }

    private static long checkedAt;

    static synchronized void ensure() {
        // the files are looked at once in 2 s at most: a Home build asks for the lists twice per Continue watching card, and
        // each look read the sources list and the files' dates (ponytail: a refresh shows up to 2 s late)
        long t = android.os.SystemClock.uptimeMillis();
        if (loaded != null && t - checkedAt < 2000) return;
        checkedAt = t;
        long now = stamp();
        if (loaded != null && now == loadedAt) return;
        loaded = new LinkedHashMap<>();
        langs = new LinkedHashMap<>();
        for (String c : Cats.ORDER) loaded.put(c, new ArrayList<>());
        for (Sources.Source src : Sources.added(Sources.SITES)) parse(Sources.read(Sources.data(src)), loaded, langs, src.adult);
        loaded.values().removeIf(List::isEmpty);
        langs.values().removeIf(List::isEmpty);
        loadedAt = now;
    }

    /** Row title (Cats) -> sites. Empty until a sites source is added and downloaded. */
    static synchronized Map<String, List<Site>> load() {
        ensure();
        return loaded;
    }

    /** Language -> its streaming sites. */
    static synchronized Map<String, List<Site>> languages() {
        ensure();
        return langs;
    }

    /** One sites.json ({"rows": {"movies": [...], ...}, "languages": {"Spanish": [...]}}) merged in; an address already there keeps its place. */
    static void parse(String json, Map<String, List<Site>> rows, Map<String, List<Site>> langs, boolean adultSource) {
        try {
            JSONObject o = new JSONObject(json);
            JSONObject r = o.optJSONObject("rows");
            for (int i = 0; r != null && i < Cats.ORDER.length; i++) merge(r.optJSONArray(Cats.KEYS[i]), rows.get(Cats.ORDER[i]), adultSource || Cats.ORDER[i].equals(Cats.ADULT));
            JSONObject l = o.optJSONObject("languages");
            for (java.util.Iterator<String> it = l == null ? null : l.keys(); it != null && it.hasNext(); ) {
                String lang = it.next();
                if (!langs.containsKey(lang)) langs.put(lang, new ArrayList<>());
                merge(l.optJSONArray(lang), langs.get(lang), false);
            }
        } catch (JSONException ignored) { }
    }

    static void merge(JSONArray a, List<Site> into, boolean adult) {
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Site s = new Site();
            s.name = o.optString("name").trim();
            s.url = o.optString("url").trim();
            if (s.name.isEmpty() || !s.url.matches("(?i)https?://.+") || has(into, s.url)) continue;
            JSONArray m = o.optJSONArray("mirrors"), t = o.optJSONArray("tags");
            for (int j = 0; m != null && j < m.length(); j++) if (m.optString(j).matches("(?i)https?://.+")) s.mirrors.add(m.optString(j));
            for (int j = 0; t != null && j < t.length(); j++) if (!t.optString(j).isEmpty()) s.tagList.add(t.optString(j));
            s.tags = String.join(" · ", s.tagList);
            s.group = o.optString("group");
            s.pick = o.optBoolean("pick");
            s.index = o.optBoolean("index");
            s.adult = adult || o.optBoolean("adult");
            into.add(s);
        }
    }

    /** Whether this address is an 18+ site (an adult-marked site, or one typed in on the 18+ tab), by address or host. */
    static boolean adultSite(String url) {
        if (url == null || url.isEmpty()) return false;
        if (isAdultCustom(url)) return true;
        String host = hostOf(url);
        for (Site s : adultCustom()) if (hostOf(s.url).equals(host)) return true;
        for (Site s : adultSites()) if (s.url.equals(url) || hostOf(s.url).equals(host)) return true;
        return false;
    }

    /** The 18+ sites: a sites source's own adult row, plus any site it marks adult, once each (the 18+ tab shows them when Mature is on). */
    static List<Site> adultSites() {
        List<Site> out = new ArrayList<>();
        for (List<Site> list : load().values()) for (Site s : list) if (s.adult && !has(out, s.url)) out.add(s);
        return out;
    }

    /** Every site we know (all rows and languages), once each, for search. 18+ sites stay out while Mature is off. */
    static List<Site> all() {
        boolean adult = Iptv.adultShown();
        List<Site> out = new ArrayList<>();
        for (List<Site> list : load().values()) for (Site s : list) if ((!s.adult || adult) && !has(out, s.url)) out.add(s);
        for (List<Site> list : languages().values()) for (Site s : list) if ((!s.adult || adult) && !has(out, s.url)) out.add(s);
        for (Site s : favorites()) if (!has(out, s.url)) out.add(s);
        if (adult) for (Site s : adultCustom()) if (!has(out, s.url)) out.add(s);   // your Adult Sites, while 18+ shows
        return out;
    }

    static boolean has(List<Site> list, String url) {
        for (Site s : list) if (s.url.equals(url)) return true;
        return false;
    }

    static String readAll(InputStream in) throws IOException {
        try (InputStream src = in) {   // closed also when the read fails half way
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            for (int n; (n = src.read(b)) > 0; ) buf.write(b, 0, n);
            return buf.toString("UTF-8");
        }
    }

    /** A site the user typed in; it lands in Favorites. */
    static void addCustom(String raw) {
        Site s = new Site();
        s.url = raw.trim().matches("(?i)https?://.*") ? raw.trim() : "https://" + raw.trim();
        s.name = String.valueOf(Uri.parse(s.url).getHost()).replaceFirst("^www\\.", "");
        if (!isFavorite(s.url)) toggleFavorite(s);
    }

    static List<Site> favorites() {
        List<Site> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(App.prefs.getString("favs", "[]"));
            for (int i = 0; i < a.length(); i++) {
                Site s = new Site();
                s.name = a.getJSONObject(i).getString("name");
                s.url = a.getJSONObject(i).getString("url");
                s.tags = a.getJSONObject(i).optString("tags");
                out.add(s);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    static void clearFavorites() {
        App.prefs.edit().remove("favs").apply();
    }

    // ---- sites typed in on the 18+ tab (Adult Sites): kept apart from Favorites, shown only there ----

    static List<Site> adultCustom() {
        List<Site> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(App.prefs.getString("adultSites", "[]"));
            for (int i = 0; i < a.length(); i++) {
                Site s = new Site();
                s.name = a.getJSONObject(i).getString("name");
                s.url = a.getJSONObject(i).getString("url");
                s.tags = a.getJSONObject(i).optString("tags");
                s.adult = true;
                out.add(s);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    static boolean isAdultCustom(String url) {
        for (Site s : adultCustom()) if (s.url.equals(url)) return true;
        return false;
    }

    /** A site typed in on the 18+ tab; it lands in Adult Sites. */
    static void addAdultCustom(String raw) {
        Site s = new Site();
        s.url = raw.trim().matches("(?i)https?://.*") ? raw.trim() : "https://" + raw.trim();
        s.name = String.valueOf(Uri.parse(s.url).getHost()).replaceFirst("^www\\.", "");
        if (isAdultCustom(s.url)) return;
        try {
            JSONArray a = new JSONArray(App.prefs.getString("adultSites", "[]")), front = new JSONArray();
            front.put(new JSONObject().put("name", s.name).put("url", s.url).put("tags", s.tags));   // newest first in Adult Sites
            for (int i = 0; i < a.length(); i++) front.put(a.get(i));
            App.prefs.edit().putString("adultSites", front.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static void removeAdultCustom(String url) {
        try {
            JSONArray a = new JSONArray(App.prefs.getString("adultSites", "[]")), kept = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).getString("url").equals(url)) kept.put(a.get(i));
            App.prefs.edit().putString("adultSites", kept.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static boolean isFavorite(String url) {
        for (Site s : favorites()) if (s.url.equals(url)) return true;
        return false;
    }

    /** Adds or removes; name and tags are kept so a favorite survives its list dropping the site. */
    static void toggleFavorite(Site site) {
        try {
            JSONArray a = new JSONArray(App.prefs.getString("favs", "[]")), kept = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < a.length(); i++) {
                if (a.getJSONObject(i).getString("url").equals(site.url)) removed = true;
                else kept.put(a.get(i));
            }
            if (!removed) {   // newest first in Favorites, next to the + button
                JSONArray front = new JSONArray();
                front.put(new JSONObject().put("name", site.name).put("url", site.url).put("tags", site.tags));
                for (int i = 0; i < kept.length(); i++) front.put(kept.get(i));
                kept = front;
            }
            App.prefs.edit().putString("favs", kept.toString()).apply();
        } catch (JSONException ignored) { }
    }
}
