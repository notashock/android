package me.champdev.weblock;

import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One search for every type of content: movies, series, anime, documentaries, matches, channels and sites, each under its own filter (Find says which is which). */
public class SearchActivity extends Home {
    static final int MAX_SITES = 120, DEBOUNCE = 450;   // ms of quiet after the last key
    // Its own threads: the shared pool is often busy with poster downloads, and the answer would wait behind them
    static final ExecutorService lane = Executors.newCachedThreadPool();
    EditText box;
    LinearLayout results;
    String query = "";
    boolean keyboardShown;
    final Runnable render = this::showResults;
    final Runnable fetchTitles = this::searchTitles;
    String kind = "";      // the picked type (Find.KINDS), "" = all of them
    String first = "";     // the type said in the search ("batman movie"): its section comes first
    java.util.Map<String, Find.Group> groups = new java.util.HashMap<>();   // what was found, by type
    String localFor = "", titlesFor = "", docsFor = "";   // the searches the channels, sites and matches, the titles, and the documentaries in `groups` belong to
    boolean titlesFailed;   // the catalog could not be reached for titlesFor
    LinearLayout kinds;     // the row of types
    final java.util.Map<View, Object> shown = new java.util.HashMap<>();   // what each card in the results is of

    @Override boolean tabs() { return false; }

    @Override boolean ownBack() { return true; }

    @Override protected void onDestroy() {
        App.main.removeCallbacks(render);   // a pending redraw must not outlive the screen
        App.main.removeCallbacks(fetchTitles);
        super.onDestroy();
    }

    @Override void build() {
        col.removeAllViews();
        firstCard = null;
        // The box drops down the recent searches that start the same while typing; all of them are under it while it is empty
        android.widget.AutoCompleteTextView ac = new android.widget.AutoCompleteTextView(this) {
            @Override public boolean enoughToFilter() { return getText().length() > 0; }   // an empty box has them all as buttons under it
        };
        ac.setHint(App.t(R.string.search_hint));
        ac.setInputType(InputType.TYPE_CLASS_TEXT);
        ac.setTypeface(android.graphics.Typeface.DEFAULT);
        ac.setThreshold(1);
        ac.setAdapter(recentAdapter());
        ac.setDropDownBackgroundDrawable(rounded(CARD, dp(14)));
        ac.setDropDownVerticalOffset(dp(6));
        ac.setOnItemClickListener((p, v, i, id) -> searchNow());
        // A click listener makes TextView skip the keyboard on OK (DPAD_CENTER), so a remote could not open it (Fire TV): show it here
        ac.setOnClickListener(v -> { ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(v, 0); });
        box = ac;
        box.setSingleLine(true);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setTextColor(TEXT);
        box.setHintTextColor(MUTED);
        box.setTextSize(sp(20, 17));
        box.setBackground(rounded(CARD, dp(14)));
        box.setPadding(u(18, 14), u(14, 10), u(18, 14), u(14, 10));
        iconize(box, R.drawable.ic_search, MUTED);
        box.setTextColor(TEXT);
        focusable(box, dp(14));
        if (!App.tv) box.setForeground(null);   // a finger put the cursor there: no ring needed
        String asked = getIntent().getStringExtra("q");   // anantplay://search?q=...: searched at once, once (the page is drawn again later)
        if (asked != null) { getIntent().removeExtra("q"); query = asked; box.post(this::searchNow); }
        box.setText(query);
        box.setSelection(query.length());
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                query = e.toString();
                if (App.tv) return;   // a TV searches on Enter (the keyboard's Search key): the page stays still while the remote types
                // Nothing is searched or redrawn until typing pauses
                App.main.removeCallbacks(render);
                App.main.removeCallbacks(fetchTitles);
                App.main.postDelayed(render, DEBOUNCE);
                App.main.postDelayed(fetchTitles, DEBOUNCE);
            }
        });
        // "Search" on the keyboard (or Enter on a real one): hide it so the arrows can move over the results. OK on a remote is DPAD_CENTER
        // and reaches this listener as IME_NULL: it must open the keyboard (the default), not search an empty box (Fire TV never showed it)
        box.setOnEditorActionListener((v, action, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER && ev.getDevice() != null
                && ev.getDevice().getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC;   // not a remote whose OK sends Enter
            if (action != EditorInfo.IME_ACTION_SEARCH && !enter) return false;
            searchNow();
            return true;
        });
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView mic = iconButton(R.drawable.ic_mic, App.t(R.string.search_voice), v -> listen(this::spoken));
        ((LinearLayout.LayoutParams) mic.getLayoutParams()).setMargins(0, 0, App.tv ? dp(10) : -dp(8), 0);
        mic.setColorFilter(TEXT);
        if (App.tv) bar.addView(mic);   // left of the box
        else {
            android.widget.ImageView back = backButton();
            ((LinearLayout.LayoutParams) back.getLayoutParams()).setMargins(-dp(11), 0, dp(3), 0);
            bar.addView(back);
        }
        bar.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        if (!App.tv) bar.addView(mic);
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setClipChildren(false);
        holder.setPadding(0, u(10, 8), 0, 0);
        col.addView(holder, new LinearLayout.LayoutParams(-1, -2));
        kinds = row(holder);
        int[] icons = {R.drawable.ic_movie, R.drawable.ic_tv, R.drawable.ic_sparkle, R.drawable.ic_doc, R.drawable.ic_trophy, R.drawable.ic_live, R.drawable.ic_language};
        for (int i = -1; i < Find.KINDS.length; i++) {
            String k = i < 0 ? "" : Find.KINDS[i];
            TextView c = chip(v -> choose(k));
            c.setTag(k);
            if (i >= 0) iconize(c, icons[i], MUTED);
            kinds.addView(c);
            if (!k.isEmpty() && k.equals(kind)) inView(c);
        }
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        col.addView(results, new LinearLayout.LayoutParams(-1, -2));
        showResults();

        // Keyboard up on the first visit only, not every time you come back from a site
        if (!keyboardShown) {
            keyboardShown = true;
            box.requestFocus();
            if (getIntent().getBooleanExtra("voice", false)) box.post(() -> listen(this::spoken));   // opened from the mic chip
            else if (!App.tv) getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
    }

    /** What was said goes in the box and is searched at once (no Enter to press after speaking). */
    void spoken(String said) {
        box.setText(said);
        box.setSelection(said.length());
        searchNow();
    }

    /** Search pressed (or a recent search picked): no waiting, the search is kept, the keyboard goes so the arrows reach the results. */
    boolean focusResults;   // TV: Enter was pressed, the results are on their way

    void searchNow() {
        query = box.getText().toString();
        focusResults = App.tv;
        remember(query);
        App.main.removeCallbacks(render);
        App.main.removeCallbacks(fetchTitles);
        ((android.widget.AutoCompleteTextView) box).dismissDropDown();
        showResults();
        searchTitles();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(box.getWindowToken(), 0);
    }

    // ---- recent searches: prefs "searches", newest first ----

    static final int RECENT = 15;

    static List<String> recent() {
        List<String> out = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(App.prefs.getString("searches", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (org.json.JSONException ignored) { }
        return out;
    }

    /** Kept when it was searched for real: Search pressed, a recent one picked, or something in the results opened. */
    static void remember(String q) {
        q = q.trim().replaceAll("\\s+", " ");
        if (q.length() < 2) return;
        List<String> all = recent();
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).equalsIgnoreCase(q)) all.remove(i);
        all.add(0, q);
        App.prefs.edit().putString("searches", new org.json.JSONArray(all.subList(0, Math.min(RECENT, all.size()))).toString()).apply();
    }

    android.widget.ArrayAdapter<String> recentAdapter() {
        return new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_dropdown_item_1line, recent()) {
            @Override public View getView(int i, View v, android.view.ViewGroup parent) {
                TextView t = (TextView) super.getView(i, v, parent);
                t.setTextColor(TEXT);
                t.setTextSize(sp(17, 15));
                t.setPadding(u(18, 14), u(12, 10), u(18, 14), u(12, 10));
                android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_search).mutate();
                d.setTint(MUTED);
                d.setBounds(0, 0, dp(20), dp(20));
                t.setCompoundDrawablesRelative(d, null, null, null);
                t.setCompoundDrawablePadding(dp(14));
                return t;
            }
        };
    }

    /** Opening a result (a title, a site, a channel) keeps the search; a screen lock, Home or the voice dialog does not. */
    @Override public void startActivity(android.content.Intent in) {
        remember(query);
        super.startActivity(in);
    }

    static String kindName(String k) {
        switch (k) {
            case Find.MOVIE: return App.t(R.string.home_tab_movies);
            case Find.SERIES: return App.t(R.string.home_tab_series);
            case Find.ANIME: return App.t(R.string.home_tab_anime);
            case Find.DOC: return App.t(R.string.home_documentaries);
            case Find.SPORT: return App.t(R.string.home_tab_sports);
            case Find.LIVE: return App.t(R.string.search_kind_live);
            case Find.SITE: return App.t(R.string.search_kind_sites);
            default: return App.t(R.string.home_all);
        }
    }

    /** Your own lists answer at once; movies, series, anime and documentaries wait for the catalog. */
    static boolean ownKind(String k) { return k.equals(Find.SPORT) || k.equals(Find.LIVE) || k.equals(Find.SITE); }

    int count(String k) {
        Find.Group g = groups.get(k);
        return g == null ? 0 : g.items.size();
    }

    void choose(String k) {
        kind = k;
        draw();
        for (int i = 0; i < kinds.getChildCount(); i++) if (k.equals(kinds.getChildAt(i).getTag())) inView(kinds.getChildAt(i));
    }

    /** The types with how much each found. They are always all there, so the row keeps still while answers come in; one that found nothing is dim. */
    void drawKinds() {
        String q = query.trim();
        for (int i = 0; i < kinds.getChildCount(); i++) {
            TextView c = (TextView) kinds.getChildAt(i);
            String k = (String) c.getTag(), name = kindName(k);
            int n = k.isEmpty() ? 0 : count(k);
            android.text.SpannableString s = new android.text.SpannableString(name + (n == 0 ? "" : n > 99 ? "  99+" : "  " + n));
            s.setSpan(new android.text.style.RelativeSizeSpan(0.82f), name.length(), s.length(), 0);
            c.setText(s);
            dress(c, k.equals(kind));
            boolean answered = q.equals(ownKind(k) ? localFor : k.equals(Find.DOC) ? docsFor : titlesFor);
            c.setAlpha(q.length() > 1 && !k.isEmpty() && n == 0 && answered && !k.equals(kind) ? 0.45f : 1f);
        }
    }

    /** Every form the search is asked in: as typed, and without the type said in it. */
    static List<String> forms(String q) {
        String[] say = Find.hint(q);
        List<String> out = new ArrayList<>();
        out.add(q);
        if (!say[1].isEmpty()) out.add(say[0]);
        return out;
    }

    /** Looks through your channels, sites and matches off the main thread (there can be thousands), then draws. */
    void showResults() {
        final String q = query.trim();
        if (q.length() < 2) { groups.clear(); localFor = titlesFor = docsFor = ""; }
        if (q.length() < 2 || q.equals(localFor)) { draw(); return; }
        if (!q.equals(titlesFor)) groups.clear();
        localFor = "";
        first = Find.hint(q)[1];
        draw();
        List<Iptv.Channel> channels = new ArrayList<>(Iptv.list("all", ""));
        List<Sites.Site> sites = Sites.all();
        lane.execute(() -> {
            List<String> asked = forms(q);
            long now = System.currentTimeMillis() / 1000;
            List<Events.Event> games = new ArrayList<>();
            for (Events.Event e : Sources.events()) if (e.start < now + 12 * 3600) games.add(e);   // a card says the hour only, as on the Sports tab
            games.sort((a, b) -> (a.start <= now) != (b.start <= now) ? (a.start <= now ? -1 : 1) : Double.compare(b.score, a.score));
            Find.Group game = Find.pick(games, e -> e.title, e -> e.league + " " + e.sport, asked);
            Find.Group live = Find.pick(channels, c -> c.name, c -> c.group + " " + c.source, asked);
            sites.sort((a, b) -> Boolean.compare(b.pick, a.pick));   // the lists' picks first among equals
            Find.Group site = Find.pick(sites, s -> s.name, s -> s.tags + " " + s.group + " " + Sites.hostOf(s.url), asked);
            runOnUiThread(() -> {
                if (!q.equals(query.trim())) return;
                groups.put(Find.SPORT, game);
                groups.put(Find.LIVE, live);
                groups.put(Find.SITE, site);
                localFor = q;
                draw();
            });
        });
    }

    /** Draws what is known now. The remote stays in the results when it was there (or Enter just sent it there). */
    void draw() {
        View at = getCurrentFocus();
        boolean had = inside(at, results), wanted = focusResults && !inside(at, kinds);
        drawKinds();
        Object on = shown.get(at);
        shown.clear();
        results.removeAllViews();
        firstCard = null;
        fill();
        String q = query.trim();
        if (App.tv && firstCard != null && (had || wanted)) {
            View same = null;   // the card the remote was on, when it is still there
            if (on != null) for (java.util.Map.Entry<View, Object> e : shown.entrySet()) if (e.getValue() == on) same = e.getKey();
            (same != null ? same : firstCard).requestFocus();
        }
        if (q.equals(titlesFor) && q.equals(localFor)) focusResults = false;
    }

    void fill() {
        String q = query.trim();
        if (q.length() < 2) {
            if (q.isEmpty() && !recent().isEmpty()) {   // the recent searches, one press each (a remote reaches them with Down from the box)
                LinearLayout row = row(results);
                for (String r : recent()) {
                    TextView c = chip(v -> { box.setText(r); box.setSelection(r.length()); searchNow(); });
                    c.setText(r);
                    c.setBackground(rounded(CARD, dp(14)));
                    focusable(c, dp(14));
                    row.addView(c);
                    if (firstCard == null) firstCard = c;
                }
            }
            TextView tip = text(App.t(R.string.search_try), sp(14, 13), MUTED, false);
            tip.setPadding(dp(4), dp(16), 0, 0);
            results.addView(tip);
            return;
        }
        List<String> found = Find.order(groups, first);
        int total = 0;
        for (String k : found) total += count(k);
        boolean waitTitles = !q.equals(titlesFor), waitOwn = !q.equals(localFor), failed = !waitTitles && titlesFailed;
        if (!kind.isEmpty()) {   // one type: all of it in a grid
            if (count(kind) > 0) { grid(kind); return; }
            if (ownKind(kind) ? waitOwn : kind.equals(Find.DOC) ? !q.equals(docsFor) : waitTitles) { results.addView(searching()); return; }
            if (failed && !ownKind(kind)) { results.addView(note(App.t(R.string.search_catalog_failed))); return; }
            results.addView(note(App.t(R.string.search_none_kind, kindName(kind), q)));
            if (total == 0) return;
            LinearLayout line = new LinearLayout(this);   // a button in a column of its own would be as wide as the page
            TextView all = facet(App.t(R.string.search_show_all, total), R.drawable.ic_search, false, v -> choose(""));
            line.addView(all);
            results.addView(line);
            firstCard = all;
            return;
        }
        // All: a row for each type, the one that fits the search best on top
        for (String k : found) section(k);
        if (waitTitles) results.addView(searching());
        else if (failed) results.addView(note(App.t(R.string.search_catalog_failed)));
        List<History.Entry> seen = new ArrayList<>();
        String[] words = q.toLowerCase(Locale.ROOT).split("\\s+");
        for (History.Entry e : History.list()) if (matches(e.title + " " + e.site + " " + e.episode, words)) seen.add(e);
        if (!seen.isEmpty()) {
            results.addView(heading(App.t(R.string.search_you_watched)));
            LinearLayout row = row(results);
            for (History.Entry e : seen) row.addView(historyCard(e));
        } else if (total == 0 && !waitTitles && !waitOwn && !failed) results.addView(note(App.t(R.string.search_nothing, q)));
    }

    /** One type's best finds in a sideways row; more of them are a press away, under its own filter. */
    void section(String k) {
        List<Object> items = groups.get(k).items;
        int most = k.equals(Find.SITE) ? 8 : 14, cols = across(6, 3, 150);
        results.addView(heading(kindName(k), String.valueOf(items.size())));
        LinearLayout row = row(results);
        for (Object o : items.subList(0, Math.min(most, items.size()))) row.addView(card(k, o, cols, posterW()));
        if (items.size() <= most) return;
        TextView more = text(App.t(R.string.search_all_n, items.size()), sp(16, 14), TEXT, true);
        more.setGravity(Gravity.CENTER);
        View like = row.getChildAt(0);   // as big as the cards beside it (a poster's picture, without its text)
        boolean poster = !ownKind(k);
        LinearLayout.LayoutParams lp = cardParams(1, 1);
        lp.width = like.getLayoutParams().width;
        lp.height = poster ? dp(posterW() * 3 / 2) : like.getLayoutParams().height;
        more.setLayoutParams(lp);
        more.setBackground(rounded(CARD, dp(12)));
        focusable(more, dp(12));
        more.setOnClickListener(v -> { choose(k); if (App.tv && firstCard != null) firstCard.requestFocus(); });
        row.addView(more);
    }

    View card(String k, Object o, int cols, int w) {
        View c = newCard(k, o, cols, w);
        shown.put(c, o);
        return c;
    }

    View newCard(String k, Object o, int cols, int w) {
        switch (k) {
            case Find.SPORT: return eventCard((Events.Event) o, System.currentTimeMillis() / 1000);
            case Find.LIVE: return channelCard((Iptv.Channel) o, cols, "search");
            case Find.SITE: return siteCard((Sites.Site) o, true);
            default: return posterCard((Catalog.Title) o, w);
        }
    }

    /** Everything of one type. Channels past the first screens are in the channel grid, which holds thousands. */
    void grid(String k) {
        List<Object> items = groups.get(k).items;
        String q = query.trim();
        int cols = k.equals(Find.SITE) ? 0 : k.equals(Find.SPORT) ? across(4, 2, 250) : k.equals(Find.LIVE) ? across(6, 3, 150) : posterCols();
        LinearLayout into = new LinearLayout(this);
        into.setOrientation(LinearLayout.VERTICAL);
        into.setPadding(0, u(14, 12), 0, 0);
        results.addView(into);
        Grid grid = cols == 0 ? new Grid(into) : new Grid(into, cols);
        int most = k.equals(Find.LIVE) ? 60 : MAX_SITES;
        for (Object o : items.subList(0, Math.min(most, items.size()))) {
            View c = card(k, o, cols, grid.cell);
            if (k.equals(Find.SPORT)) c.getLayoutParams().width = dp(grid.cell);
            grid.add(c);
        }
        if (k.equals(Find.LIVE) && items.size() > most) {
            LinearLayout line = new LinearLayout(this);
            line.addView(facet(App.t(R.string.search_all_n, items.size()), R.drawable.ic_live, false, v -> startActivity(new android.content.Intent(this, IptvActivity.class)
                .putExtra("type", "all").putExtra("key", "").putExtra("title", App.t(R.string.search_channels_for, q)).putExtra("q", first.equals(Find.LIVE) ? Find.hint(q)[0] : q))));
            into.addView(line);
        }
    }

    /** Asks the catalog for movies and series matching what is typed (after a short pause), then redraws. */
    void searchTitles() {
        final String q = query.trim();
        if (q.length() < 2 || q.equals(titlesFor)) return;
        String[] say = Find.hint(q);
        // Movies, series and Kitsu's anime list (only for the Anime type) at the same time. A type said in the search is looked for
        // without that word too, first: "batman movie" also as "batman" among the movies
        List<CompletableFuture<List<Catalog.Title>>> asks = new ArrayList<>();
        List<CompletableFuture<java.util.Set<String>>> anime = new ArrayList<>();
        for (String form : forms(q)) {
            anime.add(0, CompletableFuture.supplyAsync(() -> Catalog.animeIds(form), lane));
            for (String type : new String[]{"series", "movie"}) {
                boolean spare = !form.equals(q) && (ownKind(say[1]) || say[1].equals(Find.MOVIE) && !type.equals("movie") || say[1].equals(Find.SERIES) && !type.equals("series"));
                if (!spare) asks.add(0, CompletableFuture.supplyAsync(() -> Catalog.list(type, "search=" + android.net.Uri.encode(form)), lane));
            }
        }
        lane.execute(() -> {
            java.util.Map<String, Catalog.Title> all = new java.util.LinkedHashMap<>();
            boolean reached = false;
            for (CompletableFuture<List<Catalog.Title>> ask : asks) {
                List<Catalog.Title> got = ask.join();
                if (got == null) continue;
                reached = true;
                for (Catalog.Title t : got) all.putIfAbsent(t.id, t);
            }
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (CompletableFuture<java.util.Set<String>> a : anime) ids.addAll(a.join());
            for (Catalog.Title t : all.values()) if (ids.contains(t.id)) t.anime = true;
            java.util.function.Supplier<java.util.Map<String, Find.Group>> sort = () -> Find.sortOut(new ArrayList<>(all.values()), t -> t.name, t -> Find.kindOf(t.series(), t.genres, t.anime), forms(q));
            java.util.Map<String, Find.Group> sorted = sort.get();
            boolean failed = !reached;
            runOnUiThread(() -> {
                if (!q.equals(query.trim())) return;
                putTitles(sorted);
                titlesFor = q;
                titlesFailed = failed;
                first = say[1];
                draw();
            });
            // The titles are on screen; the documentaries among them move to their own type once their genres are known
            CompletableFuture<Boolean> series = CompletableFuture.supplyAsync(() -> Catalog.addGenres(all.values(), "series"), lane);
            boolean films = Catalog.addGenres(all.values(), "movie"), docs = series.join() || films;
            java.util.Map<String, Find.Group> again = docs ? sort.get() : null;
            runOnUiThread(() -> {
                if (!q.equals(query.trim())) return;
                docsFor = q;
                if (docs) putTitles(again);
                if (docs || kind.equals(Find.DOC)) draw(); else drawKinds();
            });
        });
    }

    void putTitles(java.util.Map<String, Find.Group> sorted) {
        for (String k : Find.KINDS) if (!ownKind(k)) groups.remove(k);
        groups.putAll(sorted);
    }

    /** A spinner and a line while the catalog answers. */
    LinearLayout searching() {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(4), dp(8), 0, dp(8));
        line.addView(new Spinner(this), new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView t = text(App.t(R.string.search_searching), sp(15, 13), MUTED, false);
        t.setPadding(dp(12), 0, 0, 0);
        line.addView(t);
        return line;
    }

    /** Every typed word must appear somewhere in the text, accents ignored ("amelie" finds Amélie). */
    static boolean matches(String text, String[] words) {
        String t = plain(text);
        for (String w : words) if (!w.isEmpty() && !t.contains(plain(w))) return false;
        return true;
    }

    static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
