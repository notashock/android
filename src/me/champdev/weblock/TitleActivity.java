package me.champdev.weblock;

import android.graphics.Bitmap;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** One movie or series: poster, details, episodes by season, and Watch on the site you picked (its search box is filled in for you). */
public class TitleActivity extends Home {
    final Catalog.Title t = new Catalog.Title();
    static final int PAGE = 100;   // episode rows added at a time as the page is scrolled
    int season = 1, shownEps = PAGE;
    boolean refocus = true;   // TV: land on Watch when the screen first appears, not after every season click
    int focusKeys;   // key presses since the page opened: a press stops the Watch-focus retries below
    View watchBtn;   // the current build's Watch button (the previous build's does not count as the user having moved)

    @Override boolean tabs() { return false; }

    @Override String pageName() { return t.name; }

    @Override protected void onCreate(Bundle state) {
        t.id = getIntent().getStringExtra("id");
        t.type = getIntent().getStringExtra("type");
        t.name = getIntent().getStringExtra("name");
        t.year = String.valueOf(getIntent().getStringExtra("year"));
        t.poster = String.valueOf(getIntent().getStringExtra("poster"));
        t.anime = getIntent().getBooleanExtra("anime", false);
        if (getIntent().getStringExtra("tmdb") != null) t.tmdb = getIntent().getStringExtra("tmdb");
        if (t.name == null) t.name = "";
        super.onCreate(state);
        App.io.execute(() -> {
            Catalog.fill(t);
            // An animated title from the movie / TV catalog (or search, My list) that the anime databases know: show anime sites
            runOnUiThread(() -> {
                if (t.series() && Catalog.seasons(t) > 0 && season > Catalog.seasons(t)) season = 1;
                View f = getCurrentFocus();
                if (f != null && f != col && f != watchBtn && inside(f, col)) refocus = false;   // the user is already on a card here: this redraw must not yank them back to Watch
                else { refocus = true; parkFocus(); }
                build();
            });
        });
    }

    @Override protected void onResume() {
        refocus = focusKey == null && focusPath == null;   // back from a site: the focus returns to the card it left (Home.restoreFocus), not to Watch
        if (refocus) parkFocus();
        super.onResume();
    }

    /** Hold the (invisible) focus on the page while it is rebuilt, so the window's first focus assignment cannot land on the rail's Search button instead of Watch. */
    void parkFocus() {
        col.setFocusable(true);
        col.setDefaultFocusHighlightEnabled(false);
        col.requestFocus();
    }

    @Override void build() {
        col.removeAllViews();
        firstCard = null;
        nextPage = null;
        sitesNow = null;   // worked out again for this build (a favourite or the catalog may have changed), then shared by Watch and the list

        LinearLayout hero = new LinearLayout(this);
        int w = App.tv ? 190 : 112;
        FrameLayout poster = new FrameLayout(this);
        poster.setBackground(rounded(colorFor(t.name), dp(12)));
        poster.setClipToOutline(true);
        TextView letter = text(t.name.isEmpty() ? "?" : t.name.substring(0, 1).toUpperCase(), 40, 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        poster.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(img, new FrameLayout.LayoutParams(-1, -1));
        if (!t.poster.isEmpty() && !t.poster.equals("null")) {
            Bitmap seen = anySize(t.poster);   // the list's card had it: shown at once, the sharper size follows
            if (seen != null) show(img, seen, letter);
            loadImage(img, t.poster, letter);
        }
        hero.addView(poster, new LinearLayout.LayoutParams(dp(w), dp(w * 3 / 2)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(u(24, 14), 0, 0, 0);
        TextView name = text(t.name, sp(30, 21), TEXT, true);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        if (!t.logo.isEmpty()) {   // AIOMetadata: the title's own logo takes the name's place once it is here (the name stays for screen readers)
            ImageView logo = new ImageView(this);
            logo.setAdjustViewBounds(true);
            logo.setMaxHeight(dp(App.tv ? 84 : 56));
            logo.setScaleType(ImageView.ScaleType.FIT_START);
            logo.setContentDescription(t.name);
            info.addView(logo, 0, new LinearLayout.LayoutParams(-1, -2));   // full width: a picture still 0 wide is never loaded (Home.checkLazy)
            loadImage(logo, t.logo, name, dp(380));
        }
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty() && !t.year.equals("null")) meta.add(t.year);
        if (!t.runtime.isEmpty()) meta.add(t.runtime);
        boolean imdb = t.id.startsWith("tt");   // Cinemeta's rating is IMDb's; Kitsu's (anime) is its own
        if (!t.rating.isEmpty() && !imdb) meta.add("★ " + t.rating);
        // year, length, then badges: IMDb, Rotten Tomatoes and the age rating (the last two come from Wikidata a moment later)
        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(0, dp(6), 0, 0);
        metaRow.addView(text(String.join("  ·  ", meta), sp(15, 13), MUTED, false));
        if (!t.rating.isEmpty() && imdb) metaRow.addView(badge("IMDb", t.rating, 0xFFF5C518, 0xFF000000, 0));
        if (!t.age.isEmpty()) metaRow.addView(badge(t.age, null, 0, 0, 0));   // AIOMetadata's, at once
        info.addView(metaRow);
        if (imdb) App.io.execute(() -> {
            String[] r = Catalog.ratings(t.id, App.region());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!r[0].isEmpty()) metaRow.addView(badge(null, r[0], 0, 0, R.drawable.ic_tomato));
                if (!r[1].isEmpty() && t.age.isEmpty()) metaRow.addView(badge(r[1], null, 0, 0, 0));
            });
        });
        if (!t.genres.isEmpty()) {
            TextView genres = text(t.genres, sp(14, 12), MUTED, false);
            genres.setPadding(0, dp(3), 0, 0);
            info.addView(genres);
        }
        if (App.tv) {
            TextView overview = text(t.overview, 15, TEXT, false);
            overview.setPadding(0, dp(12), 0, 0);
            overview.setMaxLines(6);
            overview.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(overview);
        }
        hero.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        // The title's wide picture runs edge to edge behind the top of the page and fades into it
        FrameLayout top = new FrameLayout(this);
        String art = Catalog.backdrop(t);
        int lead = col.getPaddingTop() + (art.isEmpty() ? 0 : u(10, 10));   // room above the poster
        int tall = lead + dp(w * 3 / 2) + u(8, 6);   // the picture is as tall as the poster and its margins, no more
        if (!art.isEmpty()) {
            ImageView back = new ImageView(this);
            back.setScaleType(ImageView.ScaleType.CENTER_CROP);
            top.addView(back, new FrameLayout.LayoutParams(-1, tall));
            loadImage(back, art, null, 1280);
            int clear = BG & 0xFFFFFF;
            View fade = new View(this);
            fade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{clear | 0x80000000, clear | 0xB3000000, BG}));
            top.addView(fade, new FrameLayout.LayoutParams(-1, tall));
        }
        hero.setPaddingRelative(col.getPaddingStart(), lead, side, 0);
        top.addView(hero);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        bleed(tl);
        col.addView(top, tl);

        if (!App.tv && !t.overview.isEmpty()) {
            TextView overview = text(t.overview, 13, TEXT, false);
            overview.setPadding(0, dp(6), 0, dp(2));
            col.addView(overview);
        }
        // Who made it and who is in it, where it is from, awards, and for a series whether it still runs and how much there is
        // an icon for what each line is (its name stays for screen readers)
        List<Object[]> facts = new ArrayList<>();
        if (!t.cast.isEmpty()) facts.add(new Object[]{R.drawable.ic_people, App.t(R.string.title_cast), t.cast});
        if (!t.director.isEmpty()) facts.add(new Object[]{R.drawable.ic_movie, App.t(R.string.title_director), t.director});
        else if (!t.writer.isEmpty()) facts.add(new Object[]{R.drawable.ic_edit, App.t(R.string.title_writer), t.writer});
        if (t.series() && !t.episodes.isEmpty()) {
            int n = Catalog.seasons(t);
            String size = App.t(n == 1 ? R.string.title_size_one : R.string.title_size, n, t.episodes.size());
            facts.add(new Object[]{R.drawable.ic_tv, App.t(R.string.title_show), t.status.isEmpty() ? size : size + "  ·  " + t.status});
        }
        if (!t.country.isEmpty()) facts.add(new Object[]{R.drawable.ic_language, App.t(R.string.title_country), t.country});
        if (!t.awards.isEmpty()) facts.add(new Object[]{R.drawable.ic_trophy, App.t(R.string.title_awards), t.awards});
        if (!facts.isEmpty()) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(0, u(12, 8), 0, 0);
            for (Object[] f : facts) {
                TextView v = text((String) f[2], sp(14, 12), TEXT, false);
                v.setMaxLines(2);
                v.setEllipsize(TextUtils.TruncateAt.END);
                v.setPadding(0, dp(2), 0, dp(2));
                android.graphics.drawable.Drawable d = getDrawable((Integer) f[0]).mutate();
                d.setTint(MUTED);
                d.setBounds(0, 0, dp(16), dp(16));
                v.setCompoundDrawablesRelative(d, null, null, null);
                v.setCompoundDrawablePadding(dp(10));
                v.setContentDescription(f[1] + ": " + f[2]);
                box.addView(v);
            }
            info.addView(box);   // beside the poster, not a block of its own under it
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(0, u(4, 2), 0, 0);
        Sites.Site site = chosen();
        pickedUrl = site == null ? null : site.url;   // worked out once: the site cards below only compare with it
        // Where you left it (Continue watching): Resume there and Restart come first; a site below picks another place to watch it
        History.Entry left = History.of(t.id, t.name);
        boolean ep = t.series() && left != null && left.episode != null && !left.episode.isEmpty();
        if (left != null && left.siteUrl == null || left != null && !ep && left.pos < 10000) left = null;
        History.Entry was = left;
        // the episode Resume plays: the one left, or the next after a finished one (what watch() works out), once the episodes are known
        String epName = ep ? was.episode : "";
        if (ep && !t.episodes.isEmpty()) {
            List<int[]> all = new ArrayList<>();
            for (Catalog.Episode x : t.episodes) all.add(new int[]{x.season, x.number});
            int[] at = History.resume(History.list(), t.name, all);
            if (at != null) epName = "S" + at[0] + " E" + at[1];
        }
        TextView watch = chip(v -> { if (was != null) resumeAt(was, false); else watch(null); });
        watch.setText(bare(was == null ? site == null ? App.t(R.string.title_no_site) : App.t(R.string.title_watch_on, site.name)
            : ep ? App.t(R.string.title_resume_ep_on, epName, was.site) : App.t(R.string.title_resume_on, was.site, PlayerActivity.clock(was.pos))));
        watch.setTextColor(0xFFFFFFFF);
        icon(watch, R.drawable.ic_pb_play);
        watch.setBackground(rounded(ACCENT, dp(22)));
        focusable(watch, dp(22));
        TextView restart = was == null ? null : chip(v -> resumeAt(was, true));
        if (restart != null) { restart.setText(App.t(R.string.title_restart)); icon(restart, R.drawable.ic_p_restart); }
        TextView list = chip(null);
        boolean mine = Catalog.isMine(t.id);
        list.setText(bare(App.t(mine ? R.string.title_in_list : R.string.title_add_list)));
        icon(list, mine ? R.drawable.ic_p_check : R.drawable.ic_add);
        list.setOnClickListener(v -> { toast(App.t(Catalog.toggleMine(t) ? R.string.title_added : R.string.title_removed)); rebuild(); });
        watchBtn = watch;
        buttons.addView(watch);
        if (restart != null) buttons.addView(restart);
        buttons.addView(list);
        if (t.trailer.matches("[\\w-]{6,20}")) {   // the YouTube app when there is one, else YouTube's page in the app
            TextView trailer = chip(v -> {
                String link = "https://www.youtube.com/watch?v=" + t.trailer;
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)));
                } catch (android.content.ActivityNotFoundException e) {
                    startActivity(WebActivity.open(this, "YouTube", "https://www.youtube.com", link));
                }
            });
            trailer.setText(App.t(R.string.title_trailer));
            icon(trailer, R.drawable.ic_movie);
            buttons.addView(trailer);
        }
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setClipChildren(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(-slack, 0, -slack, 0);
        scroller.setLayoutParams(slp);
        scroller.setPadding(slack, 0, slack, 0);
        buttons.setClipChildren(false);
        buttons.setClipToPadding(false);   // its top padding made it clip to its own edges: the focused (grown) Watch lost its left side
        scroller.addView(buttons);
        col.addView(scroller);
        if (firstCard == null) firstCard = watch;

        if (!t.people.isEmpty()) castRow();   // above the sites, a grid

        // The sites that carry this kind of title: tap one and its own search box is filled in with the title
        List<Sites.Site> sites = options();
        if (sites.isEmpty()) sourcesNote(Sources.SITES);
        if (!sites.isEmpty()) {
            // Just "Watch on": the old line also spelled out "tap a site to open <title>", which ran long and wrapped
            col.addView(heading(App.t(R.string.title_watch_heading, "").split("\u00B7")[0].trim()));
            // chips by kind (the sites that open this title, then each section of the list), over a grid of the picked one's sites
            siteChips = siteChips(sites);
            if (!siteChips.containsKey(siteChip)) { siteChip = siteChips.keySet().iterator().next(); shownSites = 0; }
            LinearLayout chips = row(col);
            for (String k : siteChips.keySet()) {
                TextView c = chip(v -> pickSiteChip(k, chips));
                c.setTag("c" + k);
                String chipText = k.isEmpty() ? App.t(R.string.title_sites_direct) : chipName(k), n = String.valueOf(siteChips.get(k).size());
                android.text.SpannableString label = new android.text.SpannableString(chipText + "  " + n);   // the count quieter, smaller
                label.setSpan(new android.text.style.RelativeSizeSpan(0.8f), chipText.length(), label.length(), 0);
                c.setText(label);
                chips.addView(c);
            }
            styleChips(chips);
            View on = chips.findViewWithTag("c" + siteChip);   // a chip picked far along the row stays in sight when the page is drawn again
            chips.post(() -> ((android.widget.HorizontalScrollView) chips.getParent()).scrollTo(Math.max(0, on.getLeft() - slack), 0));
            sitesBox = new LinearLayout(this);   // the grid's own box: a chip or More redraws only it, and its rows stay above the episodes
            sitesBox.setOrientation(LinearLayout.VERTICAL);
            col.addView(sitesBox);
            col.setClipChildren(false);
            drawSites();
        }
        if (t.series() && !t.episodes.isEmpty()) episodes();
        similarRows();
        if (App.tv && refocus) {
            final int atTouches = touches, atKeys = focusKeys;
            final int[] tries = {0};
            final Runnable[] tryWatch = new Runnable[1];
            tryWatch[0] = () -> {
                if (watchBtn != watch) return;   // a newer build of this page superseded this one
                if (touches != atTouches || focusKeys != atKeys) return;   // the user has taken the remote: leave their place alone
                View f = getCurrentFocus();
                if (f == watch) { col.setFocusable(false); return; }
                if (f != null && f != col && inside(f, col)) return;   // already on a card in the page
                watch.requestFocus();
                if (getCurrentFocus() == watch) { col.setFocusable(false); return; }
                if (++tries[0] < 100) col.postDelayed(tryWatch[0], 100);   // the window can take seconds to attach on a slow box, and its first assignment (to the rail's Search) can land after any single request: keep taking it back until it sticks
            };
            col.post(tryWatch[0]);
        }
        refocus = false;
    }

    /** AIOMetadata's cast: round photos with name and role in a sideways row; OK on one lists what else they are in. */
    void castRow() {
        col.addView(heading(App.t(R.string.title_cast)));
        LinearLayout row = row();
        int size = App.tv ? 96 : 72;
        for (String[] p : t.people) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setLayoutParams(cardParams(size + 24, 0));
            FrameLayout face = new FrameLayout(this);
            face.setBackground(rounded(colorFor(p[0]), dp(size / 2)));
            face.setClipToOutline(true);
            TextView letter = text(p[0].substring(0, 1).toUpperCase(), sp(28, 22), 0x55FFFFFF, true);
            letter.setGravity(Gravity.CENTER);
            face.addView(letter, new FrameLayout.LayoutParams(-1, -1));
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            face.addView(img, new FrameLayout.LayoutParams(-1, -1));
            if (!p[2].isEmpty()) loadImage(img, p[2], letter, dp(size));
            face.setContentDescription(p[1].isEmpty() ? p[0] : p[0] + ", " + p[1]);
            focusable(face, dp(size / 2));
            // OK on a person: their movies, page after page (their series would be mostly talk shows they visited)
            String pages = Aio.person("movie", p[0]);
            if (pages != null) face.setOnClickListener(v -> ListActivity.open(this, p[0], new ArrayList<>(), "movie", pages));
            card.addView(face, new LinearLayout.LayoutParams(dp(size), dp(size)));
            for (int i = 0; i < 2; i++) {
                TextView line = text(p[i], sp(i == 0 ? 13 : 12, i == 0 ? 12 : 11), i == 0 ? TEXT : MUTED, false);
                line.setSingleLine();
                line.setEllipsize(TextUtils.TruncateAt.END);
                line.setGravity(Gravity.CENTER_HORIZONTAL);
                line.setPadding(0, dp(i == 0 ? 6 : 1), 0, 0);
                card.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
            row.addView(card);
        }
    }

    void episodes() {
        col.addView(heading(App.t(R.string.title_episodes)));
        LinearLayout seasons = new LinearLayout(this);
        seasons.setClipChildren(false);
        for (int s = 1; s <= Catalog.seasons(t); s++) {
            final int n = s;
            TextView c = chip(v -> { season = n; shownEps = PAGE; rebuild(); });
            c.setText(App.t(R.string.title_season, s));
            c.setTextColor(s == season ? BG : TEXT);
            c.setBackground(rounded(s == season ? TEXT : CARD, dp(22)));
            focusable(c, dp(22));
            seasons.addView(c);
        }
        android.widget.HorizontalScrollView sc = new android.widget.HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        sc.setLayoutParams(lp);
        sc.setPadding(slack, 0, slack, dp(6));
        sc.addView(seasons);
        col.addView(sc);
        epBox = new LinearLayout(this);   // the episodes' own box: later pages go in it, above the rows that end the page
        epBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(epBox);

        // A page of episodes at a time: a daily soap has 2000 in one season, and a row (with its picture) for each ran the device out of memory.
        // The next page is added below as the page is scrolled to its end (no button: it took the remote's focus away when it went).
        addEpisodes(0, shownEps);
        moreEpisodes();
    }

    /** Adds the rows for episodes [from, to) of the open season. */
    void addEpisodes(int from, int to) {
        int n = 0;
        for (Catalog.Episode e : t.episodes) {
            if (e.season != season) continue;
            if (n >= to) break;
            if (n++ < from) continue;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(u(12, 8), u(10, 7), u(14, 10), u(10, 7));
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(colorFor(e.title), dp(8)));
            thumb.setClipToOutline(true);
            if (!e.thumb.isEmpty()) loadImage(thumb, e.thumb, null, dp(App.tv ? 160 : 100));
            row.addView(thumb, new LinearLayout.LayoutParams(dp(App.tv ? 160 : 100), dp(App.tv ? 90 : 56)));
            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(u(16, 10), 0, 0, 0);
            TextView title = text(e.number + "  " + (e.title.isEmpty() ? App.t(R.string.title_episode, e.number) : e.title), sp(16, 14), TEXT, true);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(title);
            if (!e.overview.isEmpty()) {
                TextView o = text(e.overview, sp(13, 12), MUTED, false);
                o.setMaxLines(2);
                o.setEllipsize(TextUtils.TruncateAt.END);
                o.setPadding(0, dp(2), 0, 0);
                text.addView(o);
            }
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.bottomMargin = dp(8);
            row.setLayoutParams(rp);
            row.setBackground(rounded(CARD, dp(14)));
            focusable(row, dp(14));
            row.setOnClickListener(v -> watch(e));
            epBox.addView(row);
        }
    }

    LinearLayout epBox;

    /**
     * The page ends in titles like this one: AIOMetadata's More like this, the same genre, the lead's other titles, and what is new
     * from its country (movies for a movie, series for a series). A row that comes back empty goes; More pages on where the list does.
     */
    void similarRows() {
        String type = t.series() ? "series" : "movie", kind = App.t(t.series() ? R.string.home_tab_tv : R.string.home_tab_movies);
        List<String[]> rows = new ArrayList<>();   // {heading, quieter part, Catalog extra, what More pages through ("" none)}
        if (Aio.catalog(type, "aiom.similar") != null) {
            String like = Aio.ROW + type + "/aiom.similar/similar=" + t.id;
            rows.add(new String[]{App.t(R.string.player_more_like), "", like, like});
        }
        String genre = t.genres.split(" \u00B7 ")[0].trim();
        if (!genre.isEmpty()) rows.add(new String[]{genre, kind, "genre=" + genre, genre});
        // the lead's movies, also under a series: a person's series are mostly talk shows they visited (they come without genres)
        String lead = t.people.isEmpty() ? null : Aio.person("movie", t.people.get(0)[0]);
        if (lead != null) rows.add(new String[]{t.people.get(0)[0], App.t(R.string.home_tab_movies), lead, lead});
        String cc = countryCode(t.country);
        if (cc != null && Catalog.languages(cc).length > 0)
            rows.add(new String[]{kind, new java.util.Locale("", cc).getDisplayCountry(), "local=" + cc, ""});
        final int at = built;
        for (String[] r : rows) {
            android.view.View h = heading(r[0], r[1]);
            col.addView(h);
            LinearLayout row = row();
            skeleton(row, posterW());
            App.io.execute(() -> {
                List<Catalog.Title> got = Catalog.list(type, r[2]);
                runOnUiThread(() -> {
                    if (at != built) return;
                    List<Catalog.Title> list = new ArrayList<>();
                    // not this title, nor talk shows and news (an actor's guest spots count as their series)
                    if (got != null) for (Catalog.Title x : got) if (!x.id.equals(t.id) && !x.genres.matches("(?i).*\\b(Talk|News)\\b.*")) list.add(x);
                    row.removeAllViews();
                    if (list.isEmpty()) { col.removeView(h); col.removeView((android.view.View) row.getParent()); return; }
                    posterRow(row, r[0], list, type, r[3].isEmpty() ? null : r[3]);
                });
            });
        }
    }

    /** "India" or "India, United States" -> "IN" (the first); null when it is no country name. */
    static String countryCode(String names) {
        String first = names == null ? "" : names.split(",")[0].trim();
        for (String cc : java.util.Locale.getISOCountries())
            if (!first.isEmpty() && new java.util.Locale("", cc).getDisplayCountry(java.util.Locale.ENGLISH).equalsIgnoreCase(first)) return cc;
        return first.equalsIgnoreCase("USA") ? "US" : first.equalsIgnoreCase("UK") ? "GB" : null;
    }

    /** If the open season has more episodes than are shown, the next page is added when the page is scrolled near its end. */
    void moreEpisodes() {
        int inSeason = 0;
        for (Catalog.Episode e : t.episodes) if (e.season == season) inSeason++;
        if (inSeason <= shownEps) return;
        int openSeason = season;
        nextPage = () -> {
            if (season != openSeason) return;
            int from = shownEps;
            shownEps += PAGE;
            addEpisodes(from, shownEps);
            moreEpisodes();
        };
        page.postDelayed(this::nearEnd, 300);
    }

    /**
     * The sites for this kind of title: your favorites first (all of them, anime too: you added them), then the sources' sites.
     * Anime gets only dedicated anime sites from the sources, and the TV ones only if there are none.
     */
    List<Sites.Site> options() {
        if (sitesNow == null) sitesNow = rankedSites();
        return sitesNow;
    }

    List<Sites.Site> sitesNow;

    static final int SITES_SHOWN = 10;   // drawing all 200 sites at once lagged: ten, then More adds ten
    int shownSites;   // how many of the picked chip's sites the grid shows, kept while this page is open
    String siteChip;   // the picked chip: "" = the sites that open this title, else a section of the list ("Multi-Server")
    java.util.Map<String, List<Sites.Site>> siteChips;
    LinearLayout sitesBox;

    /**
     * The chips over the sites: those that open this title's own page (and your favourites), ranked as the page ranks them,
     * then one per section of the list with the rest, in the list's order. Each site shows under one chip only.
     */
    java.util.Map<String, List<Sites.Site>> siteChips(List<Sites.Site> sites) {
        java.util.Map<String, List<Sites.Site>> out = new java.util.LinkedHashMap<>();
        String[] kinds = kinds();
        java.util.Set<String> favs = new java.util.HashSet<>();   // read once: isFavorite parses the saved list on every call
        for (Sites.Site f : Sites.favorites()) favs.add(f.url);
        for (Sites.Site s : sites) if (favs.contains(s.url) || support(s.url, kinds) > 0) out.computeIfAbsent("", k -> new ArrayList<>()).add(s);
        List<Sites.Site> row = Sites.load().get(t.anime ? Cats.ANIME : t.series() ? Cats.TV : Cats.MOVIES);
        for (Sites.Site s : row == null || row.isEmpty() ? sites : row) if (!s.group.isEmpty()) out.putIfAbsent(s.group, new ArrayList<>());
        java.util.Set<Sites.Site> best = new java.util.HashSet<>(out.getOrDefault("", new ArrayList<>()));
        for (Sites.Site s : sites) if (!s.group.isEmpty() && out.containsKey(s.group) && !best.contains(s)) out.get(s.group).add(s);   // each site under one chip
        out.values().removeIf(List::isEmpty);
        if (out.isEmpty()) out.put("", sites);   // no site opens it and none has a section: all of them under the first chip
        return out;
    }

    /** A short, plain name for a section of the list ("Multi-Server" is "Many servers"); one not known here loses its " Streaming". */
    static String chipName(String section) {
        switch (section) {
            case "Stream Aggregators": return "All-in-one";
            case "P-Stream Forks": return "P-Stream";
            case "Dedicated-Server": return "One server";
            case "Multi-Server": return "Many servers";
            case "Free w/ Ads": return "Free with ads";
            case "Video Streaming": return "Video sites";
            case "Classics / Public Domain": return "Classics";
            case "Film Archives": return "Archives";
            case "Cartoon Streaming": return "Cartoons";
            case "TV Streaming": return "TV shows";
            default: return section.replaceFirst(" Streaming$", "");
        }
    }

    void pickSiteChip(String k, LinearLayout chips) {
        if (k.equals(siteChip)) return;
        siteChip = k;
        shownSites = 0;
        styleChips(chips);
        drawSites();
    }

    void styleChips(LinearLayout chips) {
        for (int i = 0; i < chips.getChildCount(); i++) {
            TextView c = (TextView) chips.getChildAt(i);
            boolean on = ("c" + siteChip).equals(c.getTag());
            c.setTextColor(on ? BG : TEXT);
            c.setBackground(rounded(on ? TEXT : CARD, dp(22)));
            focusable(c, dp(22));
        }
    }

    /** The picked chip's sites in a grid, 5 across on a TV, 2 on a phone. */
    void drawSites() {
        sitesBox.removeAllViews();
        int w = cardW;
        Grid grid = new Grid(sitesBox);   // sets cardW to its cell
        cardW = w;
        addSites(grid, siteChips.get(siteChip), 0);
    }

    /** Ten more sites from `from` as compact cards (icon and address; a series on a phone starts with five, so its episodes are close), then More while some are left: it adds the next ten in its place. */
    void addSites(Grid grid, List<Sites.Site> sites, int from) {
        int w = cardW, h = cardH;
        cardW = grid.cell;
        cardH = App.tv ? 48 : 46;   // under 52: no tags line
        shownSites = Math.min(sites.size(), Math.max(from + (from == 0 && t.series() && !App.tv ? 5 : SITES_SHOWN), shownSites));
        for (Sites.Site s : sites.subList(from, shownSites)) grid.add(s);
        if (shownSites < sites.size()) {
            TextView more = (TextView) allCard(null, 0);
            more.setText(App.t(R.string.home_more_arrow));
            more.setOnClickListener(v -> {
                int at = shownSites;
                grid.remove(more);
                addSites(grid, sites, at);
                View first = sitesBox.findViewWithTag("s" + sites.get(at).url);   // the remote goes on to the first new site
                if (first != null) first.requestFocus();
            });
            grid.add(more);
        }
        cardW = w;
        cardH = h;
    }

    /** Saves the picked chip's sites in this new order as your order; the sites outside the chip keep their places. */
    void saveChipOrder(List<Sites.Site> chip) {
        List<Sites.Site> all = new ArrayList<>(options());
        java.util.Set<Sites.Site> in = new java.util.HashSet<>(chip);
        java.util.Iterator<Sites.Site> next = chip.iterator();
        for (int k = 0; k < all.size(); k++) if (in.contains(all.get(k))) all.set(k, next.next());
        saveOrder(all);
    }

    /** The kinds of address that open this title, best first: an episode's own page, then the title's. */
    String[] kinds() {
        return t.anime ? new String[]{"anime", "episode", "tv"} : t.series() ? new String[]{"episode", "tv"} : new String[]{"movie"};
    }

    List<Sites.Site> rankedSites() {
        List<Sites.Site> row = Sites.load().get(t.anime ? Cats.ANIME : t.series() ? Cats.TV : Cats.MOVIES);
        if (t.anime && row != null) {
            // anime sites only (their list's own anime section), not the general ones that also carry anime
            List<Sites.Site> only = new ArrayList<>();
            for (Sites.Site s : row) if (s.group.toLowerCase(java.util.Locale.ROOT).contains("anime")) only.add(s);
            if (!only.isEmpty()) row = only;
        }
        if (t.anime && (row == null || row.isEmpty())) row = Sites.load().get(Cats.TV);
        if (row != null) {
            // the sites checked to play in the app first ("stable" in the title links), then by how far the app takes you there:
            // the episode's own page, then the title's, then a search for the name; 4K first within each, the list's order after that
            String[] kinds = kinds();
            row = new ArrayList<>(row);
            // a site with Cloudflare's "verify you are human" check goes last
            // each site's rank worked out once: the sort asks for it thousands of times, and on the screen's thread that took a second
            // and the sites you played the most titles on before all of that
            java.util.Map<Sites.Site, Integer> rank = new java.util.HashMap<>();
            // and first of all how well each site worked lately (SiteRank: success rate, speed, recent failures; it learns as you watch)
            SiteRank learned = WebActivity.siteRanks();
            long now = System.currentTimeMillis() / 1000;
            for (Sites.Site s : row) rank.put(s, Sites.cloudflare(s.url) ? Integer.MAX_VALUE : -((int) Math.round(learned.score(s.key(), now) * 200) + Math.min(Sites.plays(s), 20) + (Sites.stable(s.url) ? 32 : 0) + support(s.url, kinds) * 2 + (s.tagList.contains("4K") ? 1 : 0)));
            row.sort(java.util.Comparator.comparingInt(rank::get));
        }
        List<Sites.Site> out = new ArrayList<>();
        out.addAll(Sites.favorites());
        if (row != null) for (Sites.Site s : row) if (!Sites.has(out, s.url)) out.add(s);
        // the order you set (hold a site, Move) wins; a site it does not know yet goes after those it does
        List<String> mine = savedOrder();
        if (!mine.isEmpty()) {
            // each site's place worked out once (every site is listed now, and the sort asks thousands of times)
            List<String> names = new ArrayList<>();
            for (String u : mine) names.add(Sites.name(Sites.hostOf(u)));
            java.util.Map<Sites.Site, Integer> at = new java.util.HashMap<>();
            for (Sites.Site s : out) {
                int i = mine.indexOf(s.url);   // by address (two sites can share a name); a site that moved to a new ending, by its name
                if (i < 0) i = names.indexOf(s.key());
                at.put(s, i < 0 ? Integer.MAX_VALUE : i);
            }
            out.sort(java.util.Comparator.comparingInt(at::get));
        }
        return out;
    }

    /** The sites' order you set for this kind of title (movies, series, anime), by address. */
    List<String> savedOrder() {
        List<String> out = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(App.prefs.getString("siteOrder:" + siteKey() + (t.series() ? ":tv" : ""), "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (org.json.JSONException ignored) { }
        return out;
    }

    // ---- Move: hold a site, Move, then Left / Right (Up / Down a row of the grid), OK to place it; on a phone, tap the site it goes before ----

    Sites.Site moving;

    @Override void siteMenu(Sites.Site s, List<String> items, List<Runnable> actions) {
        items.add(App.t(R.string.title_move));
        actions.add(() -> { moving = s; rebuild(); focusMoving(); toast(App.t(App.tv ? R.string.title_move_tv : R.string.title_move_phone)); });
    }

    /** Puts the site being moved `by` places along (the list is saved as your order) and draws the page again with the remote on it. */
    void moveBy(int by) {
        List<Sites.Site> now = new ArrayList<>(siteChips.get(siteChip));
        int i = -1;
        for (int k = 0; k < now.size(); k++) if (now.get(k).url.equals(moving.url)) i = k;
        if (i < 0) { moving = null; return; }
        int j = Math.max(0, Math.min(now.size() - 1, i + by));
        if (j == i) return;
        if (j >= shownSites) shownSites += SITES_SHOWN;   // moved past the last one shown: the next ten show
        now.add(j, now.remove(i));
        saveChipOrder(now);
        rebuild();
        focusMoving();
    }

    void saveOrder(List<Sites.Site> list) {
        org.json.JSONArray a = new org.json.JSONArray();
        for (Sites.Site s : list) a.put(s.url);
        App.prefs.edit().putString("siteOrder:" + siteKey() + (t.series() ? ":tv" : ""), a.toString()).apply();
    }

    void focusMoving() {
        if (moving == null) return;
        View v = col.findViewWithTag("s" + moving.url);
        if (v != null) { v.requestFocus(); v.post(v::requestFocus); }
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) focusKeys++;
        if (moving == null) return super.dispatchKeyEvent(e);
        int k = e.getKeyCode();
        // the sites are a grid: Up / Down move a whole row
        int by = k == android.view.KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? 1
            : k == android.view.KeyEvent.KEYCODE_DPAD_UP ? -across(5, 2, 230) : k == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? across(5, 2, 230) : 0;
        boolean done = k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER || k == android.view.KeyEvent.KEYCODE_BACK;
        if (by == 0 && !done) return super.dispatchKeyEvent(e);
        if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
            if (done) { moving = null; rebuild(); }
        } else if (by != 0) moveBy(by);
        return true;
    }

    /** A site's rank: each link kind it has, the first of `kinds` weighing most (4, 2, 1). */
    static int support(String siteUrl, String[] kinds) {
        int score = 0;
        for (int i = 0; i < kinds.length; i++) if (Sites.hasLink(siteUrl, kinds[i])) score += 1 << (kinds.length - 1 - i);
        return score;
    }

    /** The site picked last time for this kind (anime keeps its own), else the first option. */
    Sites.Site chosen() {
        List<Sites.Site> options = options();
        String url = App.prefs.getString(siteKey(), "");
        for (Sites.Site s : options) if (Sites.same(s.url, url)) return s;
        return options.isEmpty() ? null : options.get(0);
    }

    String siteKey() {
        return t.anime ? "watchsite:anime" : "watchsite";
    }

    /** A small badge after the year: a tag (filled in `bg`, or outlined when bg is 0), then a value; or an icon, then the value. */
    TextView badge(String tag, String value, int bg, int fg, int icon) {
        TextView b = text("", sp(13, 12), TEXT, true);
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder();
        if (tag != null) {
            s.append(" ").append(tag).append(" ");
            if (bg != 0) {
                s.setSpan(new android.text.style.BackgroundColorSpan(bg), 0, s.length(), 0);
                s.setSpan(new android.text.style.ForegroundColorSpan(fg), 0, s.length(), 0);
            }
        }
        if (value != null) s.append(tag != null ? "  " : "").append(value);
        b.setText(s);
        if (tag != null && bg == 0) {   // the age rating: a box around it
            android.graphics.drawable.GradientDrawable box = rounded(0, dp(4));
            box.setStroke(dp(1), MUTED);
            b.setBackground(box);
            b.setPadding(dp(2), 0, dp(2), 0);
        }
        if (icon != 0) {
            android.graphics.drawable.Drawable d = getDrawable(icon);
            d.setBounds(0, 0, dp(16), dp(16));
            b.setCompoundDrawablesRelative(d, null, null, null);
            b.setCompoundDrawablePadding(dp(4));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    /** A tap plays the title there (a series: where it was left, else its first episode) and remembers the site for Watch and the episodes. */
    @Override void openSite(Sites.Site s) {
        if (moving != null) {   // a phone moving a site: it goes before the one tapped
            List<Sites.Site> now = new ArrayList<>(siteChips.get(siteChip));
            Sites.Site m = moving;
            moving = null;
            if (m.url.equals(s.url)) { rebuild(); return; }   // itself: stays where it is
            now.removeIf(x -> x.url.equals(m.url));
            int at = 0;
            while (at < now.size() && !now.get(at).url.equals(s.url)) at++;
            now.add(at, m);
            saveChipOrder(now);
            rebuild();
            return;
        }
        App.prefs.edit().putString(siteKey(), s.url).apply();
        watch(null);
    }

    String pickedUrl;   // the chosen site of this drawing of the page (chosen() sorts every site: once per page, not once per card)

    @Override boolean picked(Sites.Site s) {
        return s.url.equals(pickedUrl) || moving != null && s.url.equals(moving.url);   // the one being moved is outlined too
    }

    // The title's own page when the site is known (by TMDB id), else the site with a search for its name
    android.content.Intent titleIntent(Sites.Site s) {
        return titleIntent(s, s.url);
    }

    /** The same on `base`, the site's address or one of its mirrors: a mirror is the same site at another address, so the same paths. */
    android.content.Intent titleIntent(Sites.Site s, String base) { return titleIntent(this, t, s, base); }

    static android.content.Intent titleIntent(android.content.Context c, Catalog.Title t, Sites.Site s, String base) {
        String link = Sites.deeplink(s.url, t);
        android.net.Uri b = android.net.Uri.parse(base), l = link == null ? null : android.net.Uri.parse(link);
        if (l != null && !base.equals(s.url) && String.valueOf(l.getHost()).equals(android.net.Uri.parse(s.url).getHost()))   // not a player on another host
            link = l.buildUpon().scheme(b.getScheme()).encodedAuthority(b.getEncodedAuthority()).build().toString();
        android.content.Intent in = WebActivity.open(c, s.name, base, link != null ? link : base);
        return link != null ? in.putExtra("play", !t.series()) : in.putExtra("q", t.name).putExtra("year", t.year);
    }

    @Override void openMirror(Sites.Site s, String mirror) {
        startActivity(withTitle(titleIntent(s, mirror)));
    }

    /**
     * Resume (or `fromStart`: Restart) where the title was left: its own page on that site, where the player carries on from the
     * kept spot. A series resumes through the site's episode pages when the site is in the list (the next episode after a
     * finished one).
     */
    void resumeAt(History.Entry e, boolean fromStart) {
        if (t.series() && !fromStart) {
            for (Sites.Site s : options()) if (Sites.same(s.url, e.siteUrl) || s.key().equals(Sites.name(Sites.hostOf(e.siteUrl)))) {
                App.prefs.edit().putString(siteKey(), s.url).apply();
                watch(null);
                return;
            }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("S(\\d+) E(\\d+)").matcher(String.valueOf(e.episode));
        boolean ep = t.series() && m.find();
        lineUp(e.siteUrl, ep ? Integer.parseInt(m.group(1)) : 0, ep ? Integer.parseInt(m.group(2)) : 0);
        startActivity(withTitle(WebActivity.open(this, e.site, e.siteUrl, e.url)).putExtra("play", true).putExtra("fromStart", fromStart));
    }

    /** The next best sites beside `siteUrl`, for the race when it is slow or shows no video (WebActivity.joinRace) and for a film that breaks off. */
    void lineUp(String siteUrl, int season, int episode) {
        List<android.content.Intent> others = new ArrayList<>();
        for (Sites.Site o : options())
            if (!Sites.same(o.url, siteUrl) && !o.key().equals(Sites.name(Sites.hostOf(siteUrl))) && others.size() < WebActivity.MAX_SITES)
                others.add(withTitle(titleIntent(o)).putExtra("season", season).putExtra("episode", episode));
        WebActivity.lineUp(t.id, others);
        WebActivity.lineTitle = t;
        WebActivity.lineEpisode = new int[]{season, episode};
        List<Sites.Site> ranked = options();
        WebActivity.lineSites = new ArrayList<>(ranked.subList(0, Math.min(ranked.size(), 12)));
    }

    void watch(Catalog.Episode e) {
        Sites.Site s = chosen();
        if (s == null) {
            if (Sources.added(Sources.SITES).isEmpty()) openSources();
            toast(App.t(Sources.added(Sources.SITES).isEmpty() ? R.string.sources_none : R.string.title_no_site_toast));
            return;
        }
        // Watch on a series carries on where it was left, on any site (the next episode after a finished one), else starts the first,
        // with the loading screen while the app finds and plays it. A site that has episode pages but no page for the show (most anime sites) needs that.
        if (e == null && t.series()) {
            List<int[]> all = new ArrayList<>();
            for (Catalog.Episode x : t.episodes) all.add(new int[]{x.season, x.number});
            int[] at = History.resume(History.list(), t.name, all);
            for (Catalog.Episode x : t.episodes)
                if (at != null ? x.season == at[0] && x.number == at[1] : e == null || x.season < e.season || (x.season == e.season && x.number < e.number)) e = x;
        }
        lineUp(s.url, e == null ? 0 : e.season, e == null ? 0 : e.number);
        startActivity(withTitle(titleIntent(s))
            .putExtra("season", e == null ? 0 : e.season).putExtra("episode", e == null ? 0 : e.number));
    }

    // What the native player needs to look up subtitles for this title
    android.content.Intent withTitle(android.content.Intent in) { return withTitle(t, in); }

    static android.content.Intent withTitle(Catalog.Title t, android.content.Intent in) {
        return in.putExtra("imdb", t.id).putExtra("series", t.series()).putExtra("name", t.name).putExtra("poster", t.poster)
            .putExtra("tmdb", t.tmdb).putExtra("anime", t.anime);
    }
}
