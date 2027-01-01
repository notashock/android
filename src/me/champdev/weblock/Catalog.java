package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Movies and series from Cinemeta (Stremio's public catalog, no key): popular lists, search, details with episodes. */
final class Catalog {
    static final String BASE = "https://v3-cinemeta.strem.io";
    static final long TTL = 6L * 3600 * 1000;
    static final String[] GENRES = {"Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family",
        "Fantasy", "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western"};
    /** Genre chips that are really other lists: popular titles out lately (see fresh), and Cinemeta's catalog of this year's releases. */
    static final String NEW = "New";
    /** A row's `extra` for New anime (see newAnime). */
    static final String NEW_ANIME = "anime=new", TRENDING_ANIME = "anime=trending";
    /** The Anime tab's grid: Kitsu's most popular anime (paged), every title marked as anime. Used as the tab's genre. */
    static final String POPULAR_ANIME = "anime-popular";

    /** Kitsu's page for the grid's skip: Kitsu repeats page one at skip=20, so later pages start at 40 (20 per page). */
    static List<Title> popularAnime(String extra, boolean diskOnly) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("skip=(\\d+)").matcher(extra);
        int skip = m.find() ? Integer.parseInt(m.group(1)) : 0;
        return kitsu("kitsu-anime-popular", new int[]{skip == 0 ? 0 : skip + 20}, 0, diskOnly);
    }
    static final String KITSU = "https://anime-kitsu.strem.fun";

    static final class Episode {
        int season, number;
        String title = "", overview = "", thumb = "";
    }

    static final class Title {
        String tmdb = "";   // TheMovieDB id (Cinemeta meta only): many sites key their pages by it
        String id = "", type = "movie", name = "", year = "", rating = "", poster = "", background = "", overview = "", runtime = "", genres = "";
        String cast = "", director = "", writer = "", country = "", awards = "", status = "";   // from the detail page
        String trailer = "";   // YouTube id (detail page)
        String logo = "", age = "";   // AIOMetadata only: the title's logo, the age rating for the viewer's country
        final List<String[]> people = new ArrayList<>();   // AIOMetadata only: {name, role, photo}
        String released = "";   // "2026-10-02T00:00:00.000Z": cinema release for a movie, first episode for a series
        boolean anime;   // set by search, from Kitsu's anime list
        String tags = "";   // a brand list's groups this title is in, space-separated ("mcu animation")
        float pop;          // brand lists: TMDB popularity now and how many voted (Popular)
        int votes = -1;     // -1: the list does not say
        String lang = "";   // the language whose list it is on ("Hindi"), "" when it is on none
        final List<Episode> episodes = new ArrayList<>();

        boolean series() { return type.equals("series"); }

        /**
         * Not out yet: its release day (a movie's cinema release, a series' first episode) is still ahead, or, with no day known,
         * its year is. Such a title is left out of every list, the row on top of Home and search included; what the viewer
         * saved (My list, history) and a title page opened by its link are not lists.
         */
        boolean upcoming() { return upcoming(java.time.LocalDate.now()); }

        boolean upcoming(java.time.LocalDate today) {
            if (released.length() >= 10) return released.substring(0, 10).compareTo(today.toString()) > 0;   // ISO dates sort as text
            return startYear(year) > today.getYear();
        }

        boolean tagged(String tag) { return (" " + tags + " ").contains(" " + tag + " "); }

        String kind() { return anime ? "Anime" : series() ? "TV Series" : "Movie"; }
    }

    /** One catalog page. type = movie|series; extra = "" | "genre=Comedy" | "skip=50" | "search=text". Null when offline with nothing cached. */
    static List<Title> list(String type, String extra) {
        if (extra.startsWith(ForYou.ROW)) return ForYou.list(type, extra);
        if (extra.startsWith(Aio.ROW)) return Aio.list(extra.substring(Aio.ROW.length()), false);
        if (extra.startsWith(BRAND)) return brandPage(extra, false);
        if (extra.startsWith("search=") && Aio.on()) {   // the viewer's own setup first, Cinemeta when it finds nothing
            List<Title> hit = Aio.search(type, extra);
            if (hit != null) return hit;
        }
        String aio = Aio.forList(type, extra);   // the viewer's setup has this list: from there (age ratings, its pictures); the built-in one when it can't be reached
        if (aio != null) {
            List<Title> got = Aio.read(type, extra, false);
            if (got != null && (!got.isEmpty() || extra.contains("skip="))) return got;   // a later page that is empty: the end of the setup's list
        }
        if (extra.startsWith("local=")) return local(type, extra.substring(6), false);
        if (extra.startsWith("rank=")) return rank(type, extra.substring(5), false);
        if (extra.startsWith("genre=" + LANG)) return language(type, extra.substring(6 + LANG.length()), false);
        if (extra.equals(NEW_ANIME)) return newAnime(false);
        if (extra.equals(TRENDING_ANIME)) return kitsu("kitsu-anime-trending", new int[]{0}, 0, false);
        if (extra.startsWith("genre=" + POPULAR_ANIME)) return popularAnime(extra, false);
        if (extra.startsWith("genre=" + NEW)) return extra.contains("skip=") ? new ArrayList<>() : fresh(type, false);   // one page only
        if (extra.startsWith("genre=" + PLATFORM)) {   // one list of about 100 per service and kind, no pages
            if (extra.contains("skip=") || extra.substring(6 + PLATFORM.length()).contains(":")) return new ArrayList<>();   // pages and genres: the setup's only
            String text = get(platformPath(type, extra.substring(6 + PLATFORM.length())), true);
            return text == null ? null : parseList(text, type);
        }
        String text = get(path(type, extra), !extra.startsWith("search="));
        return text == null ? null : parseList(text, type);
    }

    static String path(String type, String extra) {
        return "/catalog/" + type + "/top" + (extra.isEmpty() ? "" : "/" + extra) + ".json";
    }

    /**
     * New: the newest releases, newest first. The first 100 of this year's catalog (and last year's while the 200-day window reaches
     * back into it), keeping what is already out: a movie from its cinema release (sites have a CAM copy within days), a series from its
     * first episode. Upcoming titles are left out. `diskOnly`: null unless every page is already cached. Null when offline with nothing cached.
     */
    static List<Title> fresh(String type, boolean diskOnly) {
        if (Aio.forYear(type, java.time.LocalDate.now().getYear(), 0) != null) {   // the viewer's setup has its year lists: from there
            List<Title> got = fresh(type, diskOnly, true);
            if (got != null && !got.isEmpty()) return got;   // empty (nothing out lately there): the built-in list, from disk too
        }
        return fresh(type, diskOnly, false);
    }

    static List<Title> fresh(String type, boolean diskOnly, boolean aio) {
        java.time.LocalDate now = java.time.LocalDate.now();
        long today = now.toEpochDay();
        java.util.Map<String, Title> found = new java.util.LinkedHashMap<>();
        boolean any = false;
        for (int year = now.getYear(); year >= now.minusDays(200).getYear(); year--) {
            for (int skip = 0; skip < 100; skip += aio ? 20 : 50) {   // the setup's pages are 20
                String path = aio ? Aio.forYear(type, year, skip) : "/catalog/" + type + "/year/genre=" + year + (skip == 0 ? "" : "&skip=" + skip) + ".json";
                if (path == null) continue;   // the setup has no such year
                String text = diskOnly ? disk(path) : get(path, true);
                if (text == null) { if (diskOnly) return null; continue; }
                any = true;
                for (Title t : aio ? Aio.parse(text, type, App.region()) : parseList(text, type)) if (isNew(t, today)) found.putIfAbsent(t.id, t);
            }
        }
        if (!any) return null;
        List<Title> out = new ArrayList<>(found.values());
        out.sort((a, b) -> b.released.compareTo(a.released));   // ISO dates sort as text
        return out;
    }

    /**
     * New anime: Kitsu's top airing shows (five pages) that started this year (or last year, early in the year), most popular first.
     * Only ones with an IMDb id, so the title page and the sites' search work as for any series. `diskOnly`/null as in fresh().
     */
    static List<Title> newAnime(boolean diskOnly) {
        // Kitsu's skip=20 repeats page one; 40 onwards are the next pages
        return kitsu("kitsu-anime-airing", new int[]{0, 40, 60, 80, 100}, java.time.LocalDate.now().minusDays(120).getYear(), diskOnly);
    }

    /** A Kitsu catalog's shows with an IMDb id, those that started in `from` or later (0 = all), each once, in Kitsu's order. */
    static List<Title> kitsu(String catalog, int[] skips, int from, boolean diskOnly) {
        java.util.Map<String, Title> out = new java.util.LinkedHashMap<>();
        boolean any = false;
        for (int skip : skips) {
            String path = KITSU + "/catalog/anime/" + catalog + (skip == 0 ? "" : "/skip=" + skip) + ".json";
            String text = diskOnly ? disk(path) : get(path, true);
            if (text == null) { if (diskOnly) return null; continue; }
            any = true;
            try {
                JSONArray metas = new JSONObject(text).getJSONArray("metas");
                for (int i = 0; i < metas.length(); i++) {
                    JSONObject o = metas.getJSONObject(i);
                    String imdb = o.optString("imdb_id");
                    if (!imdb.startsWith("tt") || startYear(o.optString("releaseInfo")) < from) continue;
                    Title t = parse(o, o.optString("type").equals("movie") ? "movie" : "series");
                    t.id = imdb;
                    t.anime = true;
                    out.putIfAbsent(t.id, t);
                }
            } catch (JSONException ignored) { }
        }
        return any ? released(new ArrayList<>(out.values())) : null;
    }

    // ---- ratings: Rotten Tomatoes and the age rating, from Wikidata (open data, no key) ----

    /** Our country -> the Wikidata property of its film rating board. */
    static final String[][] BOARDS = {{"US", "P1657"}, {"GB", "P2629"}, {"DE", "P1981"}, {"AT", "P1981"}, {"IN", "P6452"}, {"JP", "P2756"}, {"KR", "P3818"},
        {"AU", "P3156"}, {"FR", "P2758"}, {"ES", "P3306"}, {"NL", "P2684"}, {"IE", "P7573"}, {"PH", "P8889"}, {"ID", "P13773"}, {"HU", "P2363"}, {"RU", "P2637"}};

    /** {Rotten Tomatoes "87%" or "", age rating "PG-13" or ""} for an IMDb id: the viewer's country's board, else the US one, else the UK's. Cached a day. Off the main thread. */
    static String[] ratings(String imdb, String country) {
        String[] out = {"", ""};
        if (imdb == null || !imdb.matches("tt\\d{1,10}")) return out;
        StringBuilder boards = new StringBuilder();
        for (String[] b : BOARDS) boards.append("(wdt:").append(b[1]).append(" \"").append(b[0]).append("\")");
        String q = "SELECT ?k ?v ?w WHERE { ?f wdt:P345 \"" + imdb + "\". { ?f p:P444 ?s. ?s ps:P444 ?v; pq:P447 wd:Q105584. BIND(\"rt\" AS ?k) OPTIONAL { ?s pq:P585 ?w } }"
            + " UNION { VALUES (?p ?k) {" + boards + "} ?f ?p ?c. ?c rdfs:label ?v. FILTER(lang(?v) = \"en\") } }";
        try {
            String url = "https://query.wikidata.org/sparql?format=json&query=" + java.net.URLEncoder.encode(q, "UTF-8");
            File f = file(url);
            String text = f.exists() && System.currentTimeMillis() - f.lastModified() < 24 * 3600_000L ? Sites.readAll(new java.io.FileInputStream(f)) : null;
            if (text == null) {
                java.net.HttpURLConnection c = Warp.connect(url, java.net.Proxy.NO_PROXY, 6000, 15000);
                c.setRequestProperty("User-Agent", "LetsPlay (https://github.com/notashock/letsplay)");   // Wikidata asks every client to say who it is
                c.setRequestProperty("Accept", "application/sparql-results+json");
                try (java.io.InputStream in = c.getInputStream()) { text = Sites.readAll(in); } finally { c.disconnect(); }
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(text.getBytes(StandardCharsets.UTF_8)); }
            }
            JSONArray rows = new JSONObject(text).getJSONObject("results").getJSONArray("bindings");
            String when = "", mine = "", us = "", gb = "";
            String board = country == null ? "" : country.toUpperCase(java.util.Locale.ROOT);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject r = rows.getJSONObject(i);
                String k = r.getJSONObject("k").getString("value"), v = r.getJSONObject("v").getString("value");
                if (k.equals("rt")) {   // the Tomatometer (a percentage), the newest one when it was measured more than once
                    String w = r.has("w") ? r.getJSONObject("w").getString("value") : "";
                    if (v.endsWith("%") && (out[0].isEmpty() || w.compareTo(when) > 0)) { out[0] = v; when = w; }
                } else {
                    v = v.replaceFirst("(?i)\\s*(certificate|rating)$", "").trim();
                    if (k.equals(board)) mine = v;
                    if (k.equals("US")) us = v;
                    if (k.equals("GB")) gb = v;
                }
            }
            out[1] = !mine.isEmpty() ? mine : !us.isEmpty() ? us : gb;
        } catch (IOException | JSONException e) {
            android.util.Log.w("Catalog", "ratings " + imdb + ": " + e.getMessage());
        }
        return out;
    }

    /** A fresh cached copy of a catalog path, else null (no network). */
    static String disk(String path) {
        File f = file(path);
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > TTL) return null;
        try {
            return Sites.readAll(new java.io.FileInputStream(f));
        } catch (IOException e) {
            return null;
        }
    }

    static boolean isNew(Title t, long today) {
        if (t.released.length() < 10) return false;
        try {
            long age = today - java.time.LocalDate.parse(t.released.substring(0, 10)).toEpochDay();
            return age >= 0 && age <= 200;
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** The first year in "2019", "2002-2007" or "2020–", 0 when there is none: for newest-first sorting. */
    static int startYear(String releaseInfo) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d{4}").matcher(releaseInfo);
        return m.find() ? Integer.parseInt(m.group()) : 0;
    }

    /** IMDb ids of the anime Kitsu finds for a search, empty when it can't be reached. Call off the main thread. */
    static java.util.Set<String> animeIds(String query) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        try {
            // only labels depend on it: never hold the results up for long
            JSONArray metas = new JSONObject(Sites.readAll(Warp.openPublic("https://anime-kitsu.strem.fun/catalog/anime/kitsu-anime-list/search=" + android.net.Uri.encode(query) + ".json", 5000, 5000))).getJSONArray("metas");
            for (int i = 0; i < metas.length(); i++) {
                String id = metas.getJSONObject(i).optString("imdb_id");
                if (id.startsWith("tt")) ids.add(id);
            }
        } catch (IOException | JSONException ignored) { }
        return ids;
    }

    /**
     * Search answers come without genres, so nothing in them says "documentary": asks for those of all the titles at once, one request
     * for each type. True when a documentary is among them. An obscure series can be missing from the answer; it stays a series.
     */
    static boolean addGenres(java.util.Collection<Title> titles, String type) {
        java.util.Map<String, Title> want = new java.util.LinkedHashMap<>();
        for (Title t : titles) if (t.type.equals(type) && !t.anime && t.genres.isEmpty() && t.id.startsWith("tt")) want.put(t.id, t);
        if (want.isEmpty()) return false;
        boolean found = false;
        try {
            String text = get("/catalog/" + type + "/last-videos/lastVideosIds=" + String.join(",", want.keySet()) + ".json", false);
            if (text == null) return false;
            JSONArray metas = new JSONObject(text).getJSONArray("metasDetailed");
            for (int i = 0; i < metas.length(); i++) {
                JSONObject o = metas.optJSONObject(i);   // null: a title it has no details of
                Title t = o == null ? null : want.get(o.optString("id"));
                if (t == null) continue;
                t.genres = parse(o, type).genres;
                if (t.genres.contains("Documentary")) found = true;
            }
        } catch (JSONException ignored) { }
        return found;
    }

    // ---- local titles: TMDB's lists by original language, through the public Stremio TMDB addon (no key) ----

    static final String TMDB = "https://tmdb.elfhosted.com";
    /** A genre chip that is a language list: LANG + the addon's language name ("lang:Hindi"). */
    static final String LANG = "lang:";
    // ponytail: language stands in for country (Spain also gets Mexican films); a per-country list needs a TMDB key
    static final String[] LOCAL = {"IN=Hindi,Tamil,Telugu,Malayalam,Kannada,Bengali,Marathi,Punjabi,Gujarati", "PK=Urdu,Punjabi", "BD=Bengali", "LK=Sinhalese,Tamil",
        "NP=Nepali,Hindi", "JP=Japanese", "KR=Korean", "CN=Mandarin", "TW=Mandarin", "HK=Mandarin", "SG=Mandarin,Malay,Tamil", "TH=Thai", "VN=Vietnamese",
        "ID=Indonesian", "MY=Malay,Mandarin,Tamil", "PH=Tagalog", "TR=Turkish", "IR=Persian", "IL=Hebrew", "SA=Arabic", "AE=Arabic", "EG=Arabic", "MA=Arabic,French",
        "DZ=Arabic,French", "TN=Arabic,French", "IQ=Arabic,Kurdish", "JO=Arabic", "KW=Arabic", "QA=Arabic", "LB=Arabic", "SY=Arabic", "RU=Russian", "UA=Ukrainian",
        "BY=Belarusian,Russian", "KZ=Kazakh,Russian", "UZ=Uzbek", "GE=Georgian", "AM=Armenian", "PL=Polish", "CZ=Czech", "SK=Slovak", "HU=Hungarian", "RO=Romanian",
        "BG=Bulgarian", "GR=Greek", "RS=Serbian", "HR=Croatian", "SI=Slovenian", "AL=Albanian", "DE=German", "AT=German", "CH=German,French,Italian", "FR=French",
        "BE=French,Dutch", "NL=Dutch", "IT=Italian", "ES=Spanish,Catalan", "MX=Spanish", "AR=Spanish", "CO=Spanish", "CL=Spanish", "PE=Spanish", "VE=Spanish",
        "PT=Portuguese", "BR=Portuguese", "SE=Swedish", "NO=Norwegian", "DK=Danish", "FI=Finnish", "EE=Estonian", "LV=Latvian", "LT=Lithuanian", "ZA=Afrikaans,Zulu",
        "KE=Swahili", "TZ=Swahili", "SO=Somali",
        // English-speaking countries: their row is English-language titles (the lists are by language, so they share one)
        "GB=English", "US=English", "CA=English,French", "AU=English", "NZ=English", "IE=English,Irish"};

    /** The languages a country's own films and series are made in ("IN" -> Hindi, Tamil...); none for a country that is not in the table. */
    static String[] languages(String country) {
        for (String row : LOCAL) if (row.startsWith(country + "=") && !country.isEmpty()) return row.substring(3).split(",");
        return new String[0];
    }

    /** Our language names the addon spells its own way; "" = a language it doesn't have (the scraper's file then has the full list). */
    static final java.util.Map<String, String> ADDON_NAMES = new java.util.HashMap<>();
    static {
        ADDON_NAMES.put("Sinhalese", "Sinhala");
        ADDON_NAMES.put("Mandarin", "Chinese");
        ADDON_NAMES.put("Dutch", "Dutch; Flemish");
        ADDON_NAMES.put("Catalan", "Catalan; Valencian");
        ADDON_NAMES.put("Gujarati", "");
    }

    /** One page of a language's most popular titles. `rest` = "Hindi" or "Hindi&skip=20". Null when it can't be reached. */
    static List<Title> language(String type, String rest, boolean diskOnly) {
        try {
            String[] parts = rest.split("&", 2);
            String aio = Aio.forLanguage(type, parts[0], parts.length > 1 && parts[1].matches("skip=\\d+") ? Integer.parseInt(parts[1].substring(5)) : 0);
            if (aio != null) {   // the viewer's setup has this language: from there; the built-in list when it can't be reached
                List<Title> got = Aio.read(aio, diskOnly);
                if (got != null && !got.isEmpty()) return got;
            }
            String name = ADDON_NAMES.getOrDefault(parts[0], parts[0]);
            if (name.isEmpty()) {   // an unknown name gets the addon's default list (Iron Man under "Gujarati"): page the scraper's own
                List<Title> all = rank(type, "all:" + parts[0], diskOnly);
                int skip = parts.length > 1 && parts[1].matches("skip=\\d+") ? Integer.parseInt(parts[1].substring(5)) : 0;
                return all == null ? null : new ArrayList<>(all.subList(Math.min(skip, all.size()), Math.min(skip + 20, all.size())));
            }
            String path = TMDB + "/catalog/" + type + "/tmdb.language/genre=" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                + (parts.length > 1 ? "&" + parts[1] : "") + ".json";
            String text = diskOnly ? disk(path) : get(path, true);
            if (text == null) return null;
            List<Title> out = parseTmdb(text, type);
            if (out.isEmpty() && !diskOnly) file(path).delete();   // an error page: don't keep it for six hours
            return out;
        } catch (java.io.UnsupportedEncodingException e) {
            return null;
        }
    }

    /** A country's row: the newest titles of each of its languages (five at most), taken in turns. Null when none could be read. */
    static List<Title> local(String type, String country, boolean diskOnly) {
        String[] langs = languages(country);
        // only what is new: the scraper's New list of each language (AIOMetadata's and the TMDB addon's are all-time popular)
        List<List<Title>> lists = java.util.Arrays.stream(langs).limit(5).parallel()
            .map(l -> rank(type, "new:" + l, diskOnly)).collect(java.util.stream.Collectors.toList());
        java.util.Map<String, Title> out = new java.util.LinkedHashMap<>();
        boolean any = false;
        for (List<Title> l : lists) {
            if (l == null && diskOnly) return null;
            any |= l != null;
        }
        for (int i = 0; i < 20 && out.size() < 30; i++) for (List<Title> l : lists) if (l != null && i < l.size()) out.putIfAbsent(l.get(i).id, l.get(i));
        return any ? new ArrayList<>(out.values()) : null;
    }

    /** Our own per-language lists, built weekly by the scraper repo's job: a file per language with new and popular titles. */
    static final String LANGUAGE_FILES = "https://raw.githubusercontent.com/AnantPlay/scraper/main/languages/";

    /** A language's New or Popular row. `spec` = "new:Hindi" or "popular:Hindi". Null when the file is not here (yet) or the row is empty. */
    static List<Title> rank(String type, String spec, boolean diskOnly) {
        String[] parts = spec.split(":", 2);
        try {
            String url = LANGUAGE_FILES + java.net.URLEncoder.encode(parts[1], "UTF-8").replace("+", "%20") + ".json";
            String text = diskOnly ? disk(url) : get(url, true);
            JSONArray a = text == null ? null : new JSONObject(text).getJSONObject(type).optJSONArray(parts[0]);
            if (a == null || a.length() == 0) return null;
            List<Title> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                Title t = brandTitle(a.getJSONObject(i));
                if (t == null) continue;
                if (!parts[1].equals("All")) t.lang = parts[1];
                out.add(t);
            }
            return out;
        } catch (java.io.UnsupportedEncodingException | JSONException e) {
            return null;
        }
    }

    /** The TMDB addon's titles under their IMDb ids (from each one's IMDb link), so title pages, subtitles and site links work as for Cinemeta's. */
    static List<Title> parseTmdb(String json, String type) {
        List<Title> out = new ArrayList<>();
        try {
            JSONArray metas = new JSONObject(json).getJSONArray("metas");
            for (int i = 0; i < metas.length(); i++) {
                JSONObject o = metas.getJSONObject(i);
                JSONArray links = o.optJSONArray("links");
                String imdb = "";
                for (int k = 0; links != null && k < links.length() && imdb.isEmpty(); k++) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("imdb\\.com/title/(tt\\d+)").matcher(links.getJSONObject(k).optString("url"));
                    if (m.find()) imdb = m.group(1);
                }
                if (imdb.isEmpty() || o.optString("name").isEmpty()) continue;
                Title t = parse(o, type);
                t.tmdb = o.optString("id").replaceFirst("^tmdb:", "");
                t.id = imdb;
                t.poster = t.poster.replace("/t/p/w342/", "/t/p/w500/");   // sharp on a TV card
                out.add(t);
            }
        } catch (JSONException ignored) { }
        return released(out);
    }

    /** A wide picture for a title: its own, else Cinemeta's by IMDb id ("" when there is no id to ask by). */
    static String backdrop(Title t) {
        return !t.background.isEmpty() ? t.background : t.id.startsWith("tt") ? "https://images.metahub.space/background/medium/" + t.id + "/img" : "";
    }

    /** The list if a fresh copy is already on disk (no network), else null: lets a row draw without waiting. */
    static List<Title> cached(String type, String extra) {
        String key = type + "|" + extra;
        Object[] hit = memo.get(key);
        if (hit != null && System.currentTimeMillis() - (Long) hit[0] < 10 * 60000) { @SuppressWarnings("unchecked") List<Title> l = (List<Title>) hit[1]; return l; }
        List<Title> list = fromDisk(type, extra);
        if (list != null && !list.isEmpty()) memo.put(key, new Object[]{System.currentTimeMillis(), list});
        return list;
    }

    /** Everything cached counts as old from now: the next read asks the network (and still falls back to the old copy offline). */
    static void expire() {
        memo.clear();
        File[] all = new File(App.app.getFilesDir(), "catalog").listFiles();
        if (all != null) for (File f : all) f.setLastModified(1000);
    }

    // Lists already read and parsed, for ten minutes: a tab switch does not read and parse its files again
    static final java.util.Map<String, Object[]> memo = new java.util.concurrent.ConcurrentHashMap<>();

    static List<Title> fromDisk(String type, String extra) {
        if (extra.startsWith(ForYou.ROW)) return null;   // worked out off the main thread; list() leaves it in the memo
        if (extra.startsWith(Aio.ROW)) return Aio.list(extra.substring(Aio.ROW.length()), true);
        if (extra.startsWith(BRAND)) return brandPage(extra, true);
        String aio = Aio.forList(type, extra);
        if (aio != null) {   // as list(): an empty first page of the setup falls back to the built-in copy
            List<Title> got = Aio.read(type, extra, true);
            if (got != null && (!got.isEmpty() || extra.contains("skip="))) return got;
        }
        if (extra.startsWith("local=")) return local(type, extra.substring(6), true);
        if (extra.startsWith("rank=")) return rank(type, extra.substring(5), true);
        if (extra.startsWith("genre=" + LANG)) return language(type, extra.substring(6 + LANG.length()), true);
        if (extra.equals(NEW_ANIME)) return newAnime(true);
        if (extra.equals(TRENDING_ANIME)) return kitsu("kitsu-anime-trending", new int[]{0}, 0, true);
        if (extra.startsWith("genre=" + POPULAR_ANIME)) return popularAnime(extra, true);
        if (extra.startsWith("genre=" + NEW)) return extra.contains("skip=") ? new ArrayList<>() : fresh(type, true);
        if (extra.startsWith("genre=" + PLATFORM) && extra.contains("skip=")) return new ArrayList<>();
        File f = file(extra.startsWith("genre=" + PLATFORM) ? platformPath(type, extra.substring(6 + PLATFORM.length())) : path(type, extra));
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > TTL) return null;
        try {
            return parseList(Sites.readAll(new java.io.FileInputStream(f)), type);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * An anime's ids on AniList, MyAnimeList, Kitsu and AniDB for one season, with the episode numbered the way those sites count it:
     * they have one entry per season, or one entry for the whole run (One Piece), counted from its first episode.
     * From arm.haglund.dev (by IMDb id); empty when unknown. Call off the main thread.
     */
    /** Whether an IMDb title is an anime (the anime databases know it): for an animated title that came from Cinemeta. Off the main thread. */
    static boolean isAnime(String imdb) {
        String text = imdb != null && imdb.startsWith("tt") ? get("https://arm.haglund.dev/api/v2/imdb?id=" + imdb, true) : null;
        return text != null && text.trim().startsWith("[{");
    }

    static java.util.Map<String, String> animeEntry(Title t, int season, int episode) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        String text = t.id.startsWith("tt") ? get("https://arm.haglund.dev/api/v2/imdb?id=" + t.id, true) : null;
        if (text == null) return out;
        try {
            JSONArray all = new JSONArray(text);
            List<JSONObject> tv = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) if (!"OVA".equals(all.getJSONObject(i).optString("media")) && !"SPECIAL".equals(all.getJSONObject(i).optString("media"))) tv.add(all.getJSONObject(i));
            JSONObject pick = null;
            // ponytail: a season aired in two parts (Attack on Titan S3) gets the first part's id; placing part 2 needs AniList's episode counts
            for (JSONObject o : tv) if (o.optInt("thetvdb-season", -1) == season) { pick = o; break; }
            boolean whole = pick == null && tv.size() == 1;
            if (whole) pick = tv.get(0);
            if (pick == null) return out;
            String[][] keys = {{"anilist", "anilist"}, {"myanimelist", "mal"}, {"kitsu", "kitsu"}, {"anidb", "anidb"}};
            for (String[] k : keys) if (!pick.isNull(k[0]) && pick.has(k[0])) out.put(k[1], String.valueOf(pick.get(k[0])));
            int n = 0;
            if (whole) for (Episode e : t.episodes) if (e.season < season || (e.season == season && e.number <= episode)) n++;
            out.put("episode", String.valueOf(n > 0 ? n : episode));
        } catch (JSONException ignored) { }
        return out;
    }

    /**
     * Fills in the overview, runtime, backdrop and episodes of a title from its detail page. With an AIOMetadata link, that is asked at
     * the same time and adds its artwork, logo, cast and age rating (see merge); it gets 8 seconds, then the page goes on without it.
     */
    static void fill(Title t) {
        java.util.concurrent.Future<Title> aio = Aio.on() ? Aio.lane.submit(() -> Aio.meta(t.type, t.id)) : null;
        long until = System.currentTimeMillis() + 8000;
        String text = get("/meta/" + t.type + "/" + t.id + ".json", true);
        Title extra = null;
        if (aio != null) try {
            extra = aio.get(Math.max(0, until - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception slowOrFailed) {
            aio.cancel(false);   // not interrupted: the answer is still cached for the next visit
        }
        Title full = null;
        if (text != null) try { full = parse(new JSONObject(text).getJSONObject("meta"), t.type); } catch (JSONException ignored) { }
        if (full == null) full = extra;   // Cinemeta down, or it doesn't know the title
        else if (extra != null) merge(full, extra);
        if (full == null) return;
        if (t.name.isEmpty()) t.name = full.name;   // opened by its id alone (an anantplay://title link)
        t.overview = full.overview;
        t.runtime = full.runtime;
        t.background = full.background;
        t.genres = full.genres;
        t.cast = full.cast;
        t.director = full.director;
        t.writer = full.writer;
        t.country = full.country;
        t.awards = full.awards;
        t.status = full.status;
        t.trailer = full.trailer;
        if (!full.tmdb.isEmpty()) t.tmdb = full.tmdb;
        if (!full.year.isEmpty()) t.year = full.year;
        if (!full.rating.isEmpty()) t.rating = full.rating;
        t.episodes.clear();
        t.episodes.addAll(full.episodes);
        if (!full.logo.isEmpty()) t.logo = full.logo;   // a slow setup (no answer in 8 s) leaves what the list's tile had
        if (!full.age.isEmpty()) t.age = full.age;
        if (!full.people.isEmpty()) { t.people.clear(); t.people.addAll(full.people); }
        if (t.poster.isEmpty() || t.poster.equals("null")) t.poster = full.poster;
        if (!t.anime && (full.anime || t.genres.contains("Animation") && isAnime(t.id))) t.anime = true;   // also a title known only by its page's name (Continue watching)
    }

    /**
     * Cinemeta's data (`base`) with AIOMetadata's on top. Cinemeta keeps its genres (Recs and the genre chips use its names), rating
     * and awards; the addon's artwork, overview, logo, cast and age rating win. Of the two episode lists the longer is kept (a setup
     * that takes anime from MAL lists one season only), and the other fills in its missing pictures and overviews.
     */
    static void merge(Title base, Title aio) {
        if (!aio.background.isEmpty()) base.background = aio.background;
        if (!aio.overview.isEmpty()) base.overview = aio.overview;
        if (base.poster.isEmpty()) base.poster = aio.poster;
        base.logo = aio.logo;
        base.age = aio.age;
        base.people.addAll(aio.people);
        base.anime |= aio.anime;
        if (base.tmdb.isEmpty()) base.tmdb = aio.tmdb;
        if (base.cast.isEmpty()) base.cast = aio.cast;
        if (base.director.isEmpty()) base.director = aio.director;
        if (base.writer.isEmpty()) base.writer = aio.writer;
        if (base.country.isEmpty()) base.country = aio.country;
        if (base.status.isEmpty()) base.status = aio.status;
        if (base.runtime.isEmpty()) base.runtime = aio.runtime;
        if (base.trailer.isEmpty()) base.trailer = aio.trailer;
        if (base.year.isEmpty()) base.year = aio.year;
        if (base.rating.isEmpty()) base.rating = aio.rating;
        if (base.genres.isEmpty()) base.genres = aio.genres;
        List<Episode> keep = aio.episodes.size() > base.episodes.size() ? aio.episodes : base.episodes, other = keep == aio.episodes ? base.episodes : aio.episodes;
        java.util.Map<String, Episode> byNumber = new java.util.HashMap<>();
        for (Episode e : other) byNumber.put(e.season + ":" + e.number, e);
        for (Episode e : keep) {
            Episode o = byNumber.get(e.season + ":" + e.number);
            if (o == null) continue;
            if (e.thumb.isEmpty()) e.thumb = o.thumb;
            if (e.overview.isEmpty()) e.overview = o.overview;
            if (e.title.isEmpty()) e.title = o.title;
        }
        if (keep != base.episodes) {
            base.episodes.clear();
            base.episodes.addAll(keep);
        }
    }

    /** The first `max` names of a list, comma separated ("" when there is none). */
    static String joined(JSONArray a, int max) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length() && out.size() < max; i++) if (!a.optString(i).isEmpty()) out.add(a.optString(i));
        return String.join(", ", out);
    }

    /**
     * Takes out what is not out yet (Title.upcoming). A list whose titles carry their release day (four in five or more) also
     * loses this year's titles that have none: announced, no day set yet. A list without days (anime, some addons) is judged
     * by the year alone, or everything new in it would go.
     */
    static <L extends List<Title>> L released(L list) {
        int dated = 0, year = java.time.LocalDate.now().getYear();
        for (Title t : list) if (t.released.length() >= 10) dated++;
        boolean days = dated * 5 >= list.size() * 4;
        list.removeIf(t -> t.upcoming() || days && t.released.length() < 10 && startYear(t.year) == year);
        return list;
    }

    static List<Title> parseList(String json, String type) {
        List<Title> out = new ArrayList<>();
        try {
            JSONArray metas = new JSONObject(json).getJSONArray("metas");
            for (int i = 0; i < metas.length(); i++) {
                Title t = parse(metas.getJSONObject(i), type);
                if (!t.id.isEmpty() && !t.name.isEmpty()) out.add(t);
            }
        } catch (JSONException ignored) { }
        return released(out);
    }

    static Title parse(JSONObject o, String type) throws JSONException {
        Title t = new Title();
        t.type = type;
        t.id = o.optString("id");
        t.tmdb = o.optInt("moviedb_id") > 0 ? String.valueOf(o.optInt("moviedb_id")) : "";
        t.name = o.optString("name");
        t.year = o.optString("releaseInfo", o.optString("year"));
        t.released = o.optString("released");
        t.rating = o.optString("imdbRating");
        // "small" posters are blurry on a TV card
        t.poster = o.optString("poster").replace("/poster/small/", "/poster/medium/");
        t.background = o.optString("background");
        t.overview = o.optString("description");
        t.runtime = o.optString("runtime");
        JSONArray g = o.optJSONArray("genres");
        if (g == null) g = o.optJSONArray("genre");
        java.util.Set<String> names = new java.util.LinkedHashSet<>();   // TMDB can name one twice
        for (int i = 0; g != null && i < g.length(); i++) names.add(g.getString(i));
        t.genres = String.join(" · ", names);
        t.cast = joined(o.optJSONArray("cast"), 6);
        t.director = joined(o.optJSONArray("director"), 3);
        t.writer = joined(o.optJSONArray("writer"), 3);
        t.country = o.optString("country");
        t.awards = o.optString("awards");
        t.status = o.optString("status");
        JSONArray trailers = o.optJSONArray("trailers");
        if (trailers != null && trailers.length() > 0) t.trailer = trailers.getJSONObject(0).optString("source");
        JSONArray videos = o.optJSONArray("videos");
        for (int i = 0; videos != null && i < videos.length(); i++) {
            JSONObject v = videos.getJSONObject(i);
            Episode e = new Episode();
            // AIOMetadata counts some anime its source's way (One Piece: 1100 in season 1) and gives IMDb's numbers beside them
            boolean imdb = !v.isNull("imdbSeason") && !v.isNull("imdbEpisode");   // null where the setup could not place it: its own numbers
            e.season = imdb ? v.optInt("imdbSeason") : v.optInt("season");
            e.number = imdb ? v.optInt("imdbEpisode") : v.optInt("episode", v.optInt("number"));
            // Season 0 is "Specials" and entries without a number are placeholders
            if (e.season < 1 || e.number < 1) continue;
            e.title = v.optString("name", v.optString("title"));
            e.overview = v.optString("overview", v.optString("description"));
            e.thumb = v.optString("thumbnail");
            t.episodes.add(e);
        }
        return t;
    }

    static int seasons(Title t) {
        int n = 0;
        for (Episode e : t.episodes) n = Math.max(n, e.season);
        return n;
    }

    // ---- disk cache: a stale copy is used when the network fails, so the home screen still has posters offline ----

    static File file(String path) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest(path.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder();
            for (byte x : sha) name.append(String.format("%02x", x));
            File dir = new File(App.app.getFilesDir(), "catalog");
            dir.mkdirs();
            return new File(dir, name.toString());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String get(String path, boolean keep) {
        File f = file(path);
        try {
            if (f.exists() && System.currentTimeMillis() - f.lastModified() < TTL) return Sites.readAll(new java.io.FileInputStream(f));
            String text = Sites.readAll(Warp.openPublic(path.startsWith("http") ? path : BASE + path, 6000, 20000));   // Kitsu passes a full URL
            if (keep) {   // written beside it, then swapped in: a reader never sees half a file
                File tmp = new File(f.getPath() + ".tmp" + Thread.currentThread().getId());
                try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
                if (!tmp.renameTo(f)) tmp.delete();
            }
            return text;
        } catch (IOException e) {
            try {
                return f.exists() ? Sites.readAll(new java.io.FileInputStream(f)) : null;
            } catch (IOException again) {
                return null;
            }
        }
    }

    // ---- platforms and brands ----

    /** What is popular on each streaming service: the Streaming Catalogs Stremio add-on (no key). Its lists are the same in every country. */
    static final String PLATFORMS = "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club";
    static final String PLATFORM = "platform:";   // as a list's genre: "platform:dnp"
    /** {id, name, color, countries it is shown in ("" = everywhere)}, in the order of the tiles. */
    // India: Disney+ and Hotstar are one service, so one tile there (it carries Disney+'s brands)
    static final String[][] SERVICES = {
        {"nfx", "Netflix", "#E50914", ""}, {"amp", "Prime Video", "#1A98FF", ""}, {"dnp", "Disney+", "#4E8DFF", "!IN"},
        {"jhs", "Hotstar+", "#E6399B", "IN"}, {"hbm", "HBO Max", "#9B6BFF", ""}, {"atp", "Apple TV+", "#FFFFFF", ""},
        {"zee", "Zee5", "#B36BFF", "IN"}, {"hlu", "Hulu", "#1CE783", "US"}, {"pcp", "Peacock", "#FFD21F", "US"},
        {"pmp", "Paramount+", "#3D8BFF", ""}, {"cru", "Crunchyroll", "#F47521", ""}};

    /** The services to offer in a country ("" = no country set: the ones that are everywhere). A service's "IN" = only there, "!IN" = not there. */
    static List<String[]> services(String region) {
        List<String[]> out = new ArrayList<>();
        for (String[] s : SERVICES) if (s[3].isEmpty() || (s[3].startsWith("!") ? !s[3].substring(1).equalsIgnoreCase(region) : s[3].equalsIgnoreCase(region))) out.add(s);
        return out;
    }

    static String[] service(String id) {
        for (String[] s : SERVICES) if (s[0].equals(id)) return s;
        return null;
    }

    /** The add-on reads its settings from the address: base64 of "providers:rpdbKey:country:timestamp:0:0:". */
    static String platformPath(String type, String id) {
        String cfg = java.util.Base64.getEncoder().encodeToString((id + "::US:0:0:0:").getBytes(StandardCharsets.UTF_8));
        return PLATFORMS + "/" + cfg.replace("=", "%3D").replace("+", "%2B").replace("/", "%2F") + "/catalog/" + type + "/" + id + ".json";
    }

    /** A brand's whole list of a kind, 100 to a file (brands/<brand>/<movie|series>-<n>.json), built weekly by the scraper repo's job. */
    static final String BRAND_PAGES = "https://raw.githubusercontent.com/AnantPlay/scraper/main/brands/";
    /** A list's `extra` for one of them: BRAND + "marvel/movie", a later page "...&skip=200". */
    static final String BRAND = "brand=";
    /** The 18+ tab's Erotic list: the scraper's list of that name (the built-in catalog has no such genre), + "movie" or "series". */
    static final String EROTIC = BRAND + "erotic/";

    /** One file of a brand's whole list; an empty page past its end; null when the first can't be had. */
    static List<Title> brandPage(String extra, boolean diskOnly) {
        String[] parts = extra.substring(BRAND.length()).split("&skip=", 2);
        int skip = parts.length > 1 && parts[1].matches("\\d+") ? Integer.parseInt(parts[1]) : 0;
        Aio.Page out = new Aio.Page();
        if (skip % 100 != 0) return out;   // the last file was short: that was all
        String url = BRAND_PAGES + parts[0] + "-" + (skip / 100 + 1) + ".json";
        String text = diskOnly ? disk(url) : get(url, true);
        if (text == null) return skip > 0 && !diskOnly ? out : null;
        try {
            JSONArray a = new JSONObject(text).getJSONArray("titles");
            out.served = a.length();
            for (int i = 0; i < a.length(); i++) {
                Title t = brandTitle(a.getJSONObject(i));
                if (t != null) out.add(t);
            }
        } catch (JSONException e) {
            return skip > 0 ? out : null;
        }
        return out;
    }

    /** Brand lists inside a platform (Disney+ > Marvel, Pixar...), built weekly by the scraper repo's job. Our own metadata, no site links. */
    static final String COLLECTIONS = "https://raw.githubusercontent.com/AnantPlay/scraper/main/collections.json";

    static final class Brand {
        String id = "", name = "", color = "";
        final List<String[]> groups = new ArrayList<>();   // {id, name}: what its page can be narrowed to (Marvel: MCU, Animation)
        final List<Title> titles = new ArrayList<>();

        /**
         * One of the page's rows, of one kind ("" both, movie | series): new, popular, rated (only titles enough people voted
         * on), movie | series, or a group ("mcu"); the last three newest first.
         */
        List<Title> list(String kind, String row) {
            List<Title> out = new ArrayList<>();
            for (Title t : titles) {
                if (!kind.isEmpty() && !kind.equals(t.type)) continue;
                boolean in;
                switch (row) {
                    case "new": case "popular": in = true; break;
                    case "rated": in = t.votes >= 200; break;
                    case "movie": case "series": in = t.type.equals(row); break;
                    default: in = t.tagged(row);
                }
                if (in) out.add(t);
            }
            switch (row) {
                case "popular": out.sort((x, y) -> y.votes - x.votes); break;
                case "rated": out.sort((x, y) -> Float.compare(number(y.rating), number(x.rating))); break;
                default: out.sort((x, y) -> y.year.compareTo(x.year));   // the job lists them so already, this keeps it true
            }
            return out;
        }

        static float number(String s) {
            try { return Float.parseFloat(s); } catch (NumberFormatException e) { return 0; }
        }
    }

    /** A platform's brands; empty when it has none or the file is not here yet. Network on the first call of every 6 hours: off the main thread. */
    static List<Brand> brands(String platform) {
        String text = get(COLLECTIONS, true);
        return text == null ? new ArrayList<>() : parseBrands(text, platform.equals("jhs") ? "dnp" : platform);
    }

    static String brandsText;   // the file as it was read last, parsed once: Home asks for several of its lists in a row
    static JSONObject brandsRoot;

    static synchronized JSONObject brandsRoot(String json) throws JSONException {
        if (!json.equals(brandsText)) {
            brandsRoot = new JSONObject(json);
            brandsText = json;
        }
        return brandsRoot;
    }

    /** `platform` is a service ("dnp") or one of the file's other lists of brands ("studios", "kids"). */
    static List<Brand> parseBrands(String json, String platform) {
        List<Brand> out = new ArrayList<>();
        try {
            JSONObject p = brandsRoot(json).getJSONObject("platforms").optJSONObject(platform);
            JSONArray brands = p == null ? null : p.optJSONArray("brands");
            for (int i = 0; brands != null && i < brands.length(); i++) {
                JSONObject o = brands.getJSONObject(i);
                Brand b = new Brand();
                b.id = o.optString("id");
                b.name = o.optString("name");
                b.color = o.optString("color", "#FFFFFF");
                JSONArray groups = o.optJSONArray("groups");
                for (int j = 0; groups != null && j < groups.length(); j++) {
                    JSONObject g = groups.getJSONObject(j);
                    if (!g.optString("id").isEmpty() && !g.optString("name").isEmpty()) b.groups.add(new String[]{g.optString("id"), g.optString("name")});
                }
                JSONArray titles = o.optJSONArray("titles");
                for (int j = 0; titles != null && j < titles.length(); j++) {
                    Title t = brandTitle(titles.getJSONObject(j));
                    if (t != null) b.titles.add(t);
                }
                if (!b.id.isEmpty() && !b.name.isEmpty() && !b.titles.isEmpty()) out.add(b);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    /** One title of the scraper's files (collections.json, languages/*.json); null without an IMDb id or a name, or when it is not out yet. */
    static Title brandTitle(JSONObject x) throws JSONException {
        Title t = new Title();
        t.id = x.optString("id");
        t.type = x.optString("type").equals("series") ? "series" : "movie";
        t.name = x.optString("name");
        t.year = x.optString("year");
        t.released = x.optString("date");   // "2026-10-02" (the scraper leaves out what was not out when it ran)
        t.poster = x.optString("poster");
        t.tmdb = x.optString("tmdb");
        t.rating = x.optString("rating");
        t.pop = (float) x.optDouble("pop", 0);
        t.votes = x.optInt("votes");
        JSONArray g = x.optJSONArray("genres");
        if (g != null) t.genres = joined(g, 20).replace(", ", " \u00B7 ");
        JSONArray tags = x.optJSONArray("tags");
        if (tags != null) t.tags = tags.join(" ").replace("\"", "");
        return t.id.startsWith("tt") && !t.name.isEmpty() && !t.upcoming() ? t : null;
    }

    // ---- My list ----

    static List<Title> mine() {
        List<Title> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(App.prefs.getString("mylist", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Title t = new Title();
                t.id = o.getString("id");
                t.type = o.optString("type", "movie");
                t.name = o.optString("name");
                t.year = o.optString("year");
                t.poster = o.optString("poster");
                out.add(t);
            }
        } catch (JSONException ignored) { }
        return out;
    }

    static boolean isMine(String id) {
        for (Title t : mine()) if (t.id.equals(id)) return true;
        return false;
    }

    /** Adds (newest first) or removes; true if the title is now in the list. */
    static boolean toggleMine(Title t) {
        try {
            JSONArray old = new JSONArray(App.prefs.getString("mylist", "[]")), now = new JSONArray();
            boolean had = false;
            now.put(new JSONObject().put("id", t.id).put("type", t.type).put("name", t.name).put("year", t.year).put("poster", t.poster));
            for (int i = 0; i < old.length(); i++) {
                if (old.getJSONObject(i).getString("id").equals(t.id)) had = true;
                else now.put(old.get(i));
            }
            if (had) {
                now = new JSONArray();
                for (int i = 0; i < old.length(); i++) if (!old.getJSONObject(i).getString("id").equals(t.id)) now.put(old.get(i));
            }
            App.prefs.edit().putString("mylist", now.toString()).apply();
            return !had;
        } catch (JSONException e) {
            return false;
        }
    }
}
