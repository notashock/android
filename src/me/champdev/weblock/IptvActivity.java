package me.champdev.weblock;

import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.AbsListView;
import android.widget.GridView;
import android.graphics.Color;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One IPTV group (a category, a country, favorites, adult, or everything) as a filterable grid of square tiles. OK plays, hold OK or Menu stars a channel. */
public class IptvActivity extends Home {
    final List<Iptv.Channel> all = new ArrayList<>(), shown = new ArrayList<>();
    String type, key;
    GridView list;
    int cell;   // tile edge in px
    String query = "";
    String category = "", language = "";   // category key and language name; "" = all
    android.widget.ImageView pin;
    LinearLayout filters;
    TextView count;
    BaseAdapter adapter;

    @Override boolean tabs() { return false; }

    @Override boolean lazyImages() { return false; }   // the grid makes tiles only for what is on screen

    @Override boolean ownBack() { return true; }

    @Override void room(View content, int top, int bottom) {
        if (list == null || content == page) { super.room(content, top, bottom); return; }
        content.setPadding(side, top, side, 0);
        list.setPadding(0, dp(10), 0, bottom);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);   // Home draws its own page first; replaced below
        type = getIntent().getStringExtra("type");
        key = getIntent().getStringExtra("key");
        all.addAll(Iptv.list(type, key));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(side, App.tv ? dp(28) : dp(10), side, 0);
        TextView title = text(getIntent().getStringExtra("title"), sp(26, 22), TEXT, true);
        if (App.tv) root.addView(title);
        else {
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            android.widget.ImageView back = backButton();
            ((LinearLayout.LayoutParams) back.getLayoutParams()).setMargins(-dp(11), 0, dp(3), 0);
            line.addView(back);
            line.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(line);
        }
        count = text("", sp(14, 12), MUTED, false);
        count.setPadding(0, dp(2), 0, dp(8));
        root.addView(count);

        EditText filter = new EditText(this);
        filter.setHint(App.t(R.string.iptv_filter));
        filter.setHintTextColor(MUTED);
        filter.setTextColor(TEXT);
        filter.setTextSize(sp(16, 15));
        filter.setSingleLine();
        filter.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        filter.setBackground(rounded(CARD, dp(12)));
        filter.setPadding(dp(14), dp(10), dp(14), dp(10));
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { filter(s.toString()); }

            @Override public void afterTextChanged(Editable s) { }
        });
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(filter, new LinearLayout.LayoutParams(0, -2, 1));
        android.widget.ImageView mic = iconButton(R.drawable.ic_mic, App.t(R.string.search_voice), v -> listen(filter::setText));
        ((LinearLayout.LayoutParams) mic.getLayoutParams()).setMargins(dp(10), 0, 0, 0);
        mic.setColorFilter(TEXT);
        bar.addView(mic);
        // Pin: this list with the chips that are on becomes a row of its own on the IPTV tab
        pin = iconButton(R.drawable.ic_pin, App.t(R.string.iptv_pin), v -> {
            boolean on = Iptv.togglePin(type, key, getIntent().getStringExtra("title"), category, language);
            toast(App.t(on ? R.string.iptv_pinned : R.string.iptv_unpinned, pinTitle()));
            pinState();
        });
        ((LinearLayout.LayoutParams) pin.getLayoutParams()).setMargins(dp(10), 0, 0, 0);
        bar.addView(pin);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        // Category and language chips (each row only when the list has more than one to choose from)
        filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.VERTICAL);
        root.addView(filters, new LinearLayout.LayoutParams(-1, -2));

        // Square tiles, 6 across on a TV and 3 on a phone; a video group gets fewer, wider tiles (covers fill them)
        boolean vod = "adultrow".equals(type);
        int cols = vod ? across(4, 2, 260) : across(6, 3, 150), gap = dp(gapDp);
        cell = (winW() - 2 * side - gap * (cols - 1)) / cols - 1;
        list = new GridView(this);
        list.setNumColumns(cols);
        list.setHorizontalSpacing(gap);
        list.setVerticalSpacing(gap);
        list.setClipToPadding(false);
        list.setPadding(0, dp(10), 0, dp(20));
        GradientDrawable ring = rounded(0x22FF3B5C, dp(14));
        ring.setStroke(dp(3), ACCENT);
        // Only while the grid has the remote (or a finger is on a tile): a plain shape stays drawn on the last tile when the
        // remote moves up to the chips, which looks like two things have focus
        android.graphics.drawable.StateListDrawable sel = new android.graphics.drawable.StateListDrawable();
        sel.addState(new int[]{android.R.attr.state_focused}, ring);
        sel.addState(new int[]{android.R.attr.state_pressed}, ring);
        sel.addState(new int[0], new android.graphics.drawable.ColorDrawable(0));
        list.setSelector(sel);
        list.setDrawSelectorOnTop(true);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }

            @Override public Object getItem(int i) { return shown.get(i); }

            @Override public long getItemId(int i) { return i; }

            @Override public View getView(int i, View v, ViewGroup parent) { View t = channelTile(shown.get(i), v, cell, vod); t.setLayoutParams(new AbsListView.LayoutParams(cell, vod ? cell * 9 / 16 : cell)); return t; }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((a, v, i, id) -> {
            if (SystemClock.uptimeMillis() - rightClickAt < 1000) return;   // the release of a right click, not a click
            Iptv.play(this, shown.get(i), new ArrayList<>(shown));   // the grid as filtered: the player goes through the same channels
        });
        list.setOnItemLongClickListener((a, v, i, id) -> { star(shown.get(i)); return true; });   // a right click too (Home)
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(withNav(root));

        if (getIntent().hasExtra("cat")) category = getIntent().getStringExtra("cat");   // opened from a pinned row
        if (getIntent().hasExtra("lang")) language = getIntent().getStringExtra("lang");
        chips();
        String q = getIntent().getStringExtra("q");   // from Search's Channels row: the same words, every match
        if (q != null) filter.setText(q); else filter("");
        if (getIntent().getBooleanExtra("voice", false)) {
            list.requestFocus();
            list.post(() -> listen(filter::setText));
        } else if (getIntent().getBooleanExtra("typing", false)) {
            filter.requestFocus();
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        } else list.requestFocus();
    }

    @Override void build() {
        if (adapter == null) return;
        all.clear();
        all.addAll(Iptv.list(type, key));   // a star or a channel that just failed may have changed it
        filter(query);
    }

    String pinTitle() {
        return getIntent().getStringExtra("title") + (category.isEmpty() ? "" : " \u00B7 " + groupName(category)) + (language.isEmpty() ? "" : " \u00B7 " + language);
    }

    void pinState() {
        boolean on = Iptv.isPinned(type, key, category, language);
        pin.setColorFilter(on ? ACCENT : TEXT);
        pin.setContentDescription(App.t(on ? R.string.iptv_unpin : R.string.iptv_pin));
        if (android.os.Build.VERSION.SDK_INT >= 26) pin.setTooltipText(pin.getContentDescription());
    }

    static final int QUICK = 14;   // category chips beside the buttons; the whole list is behind Category

    /** One line of filters: language and category on buttons that open their whole lists, then the most common categories as chips. */
    void chips() {
        pinState();
        filters.removeAllViews();
        java.util.Map<String, Integer> n = new java.util.HashMap<>();
        java.util.List<String> cats = counts(true, n), langs = counts(false, n);
        if (cats.size() < 2 && langs.size() < 2) return;
        LinearLayout line = filterLine(filters), row = (LinearLayout) line.getTag();
        if (langs.size() > 1) {
            langs.add(0, "");
            List<String> names = new ArrayList<>(langs);
            names.set(0, App.t(R.string.iptv_all_languages));
            List<Integer> many = new ArrayList<>();
            for (String l : langs) many.add(n.getOrDefault("l:" + l, 0));
            TextView[] f = new TextView[1];
            f[0] = facet(language.isEmpty() ? App.t(R.string.filter_language) : language, R.drawable.ic_down, !language.isEmpty(), v ->
                pickFrom(App.t(R.string.filter_language), names, many, langs.indexOf(language), i -> {
                    language = langs.get(i);   // restyled in place: drawn again, the button the remote is on would go away
                    f[0].setText(language.isEmpty() ? App.t(R.string.filter_language) : language);
                    faceted(f[0], !language.isEmpty());
                    pinState();
                    filter(query);
                }));
            line.addView(f[0], 0);
        }
        if (cats.size() < 2) return;
        cats.add(0, "");
        List<String> names = new ArrayList<>(), quick = new ArrayList<>(cats.subList(0, Math.min(QUICK, cats.size())));
        List<Integer> many = new ArrayList<>();
        for (String c : cats) {
            names.add(c.isEmpty() ? App.t(R.string.iptv_all_categories) : groupName(c));
            many.add(n.getOrDefault("c:" + c, 0));
        }
        List<TextView> inRow = new ArrayList<>();
        if (cats.size() > 8) line.addView(facet(App.t(R.string.filter_category), R.drawable.ic_grid, false, v ->
            pickFrom(App.t(R.string.filter_category), names, many, cats.indexOf(category), i -> {
                category = cats.get(i);
                filter(query);
                chips();   // one from further down the list gets a chip of its own
                android.view.View on = filters.findViewWithTag("on");
                if (App.tv && on != null) on.post(on::requestFocus);
            })), line.getChildCount() - 1);
        if (cats.contains(category) && !quick.contains(category)) quick.add(1, category);   // picked further down the list: right after All
        for (String v : quick) {
            TextView c = chip(x -> {
                category = v;
                pinState();
                filter(query);
                for (int i = 0; i < inRow.size(); i++) dress(inRow.get(i), quick.get(i).equals(v));
            });
            c.setText(v.isEmpty() ? App.t(R.string.home_all) : groupName(v));
            dress(c, v.equals(category));
            row.addView(c);
            inRow.add(c);
            if (v.equals(category)) { c.setTag("on"); if (!v.isEmpty()) inView(c); }
        }
    }

    /** The categories (as shown) or languages in this list (how many each has goes in `many`, "c:" or "l:" in front), ranked like the IPTV tab: Iptv.categoryRank / Iptv.rankLanguages. */
    java.util.List<String> counts(boolean cats, java.util.Map<String, Integer> many) {
        java.util.Map<String, Integer> n = new java.util.HashMap<>();
        java.util.Map<String, String> shownToKey = new java.util.HashMap<>();
        for (Iptv.Channel c : all) for (String v : cats ? c.cats : c.langs) {
            String label = cats ? groupName(v) : v;
            n.merge(label, 1, Integer::sum);
            shownToKey.put(label, v);
        }
        for (java.util.Map.Entry<String, Integer> e : n.entrySet()) many.put(cats ? "c:" + shownToKey.get(e.getKey()) : "l:" + e.getKey(), e.getValue());
        if (!cats) return new ArrayList<>(Iptv.rankLanguages(n));
        java.util.Comparator<String> rank = Iptv.categoryRank(k -> n.get(groupName(k)));
        java.util.List<String> keys = new ArrayList<>(shownToKey.values());
        keys.sort(rank);
        return keys;
    }

    boolean matches(Iptv.Channel c) {
        if (!category.isEmpty()) {
            boolean in = false;
            for (String v : c.cats) if (v.equals(category)) in = true;
            if (!in) return false;
        }
        if (!language.isEmpty()) {
            boolean in = false;
            for (String v : c.langs) if (v.equals(language)) in = true;
            if (!in) return false;
        }
        return true;
    }

    @Override public boolean onKeyUp(int k, KeyEvent e) {
        int i = list == null ? -1 : list.getSelectedItemPosition();
        if (k == KeyEvent.KEYCODE_MENU && list.hasFocus() && i >= 0 && i < shown.size()) { star(shown.get(i)); return true; }
        return super.onKeyUp(k, e);
    }

    void filter(String q) {
        query = q;
        String f = q.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Iptv.Channel c : all) if (matches(c) && (f.isEmpty() || c.name.toLowerCase(Locale.ROOT).contains(f) || c.source.toLowerCase(Locale.ROOT).contains(f) || c.group.toLowerCase(Locale.ROOT).contains(f))) shown.add(c);
        adapter.notifyDataSetChanged();
        count.setText((shown.size() == 1 ? App.t(R.string.iptv_one_channel) : App.t(R.string.iptv_channels, shown.size()))
            + "  ·  " + App.t(App.tv ? R.string.iptv_hint_tv : R.string.iptv_hint_touch));
    }

    void star(Iptv.Channel c) {
        Iptv.toggleFavorite(c);
        toast(App.t(Iptv.isFavorite(c) ? R.string.iptv_starred : R.string.iptv_unstarred, c.name));
        if (type.equals("fav")) { all.remove(c); filter(""); } else adapter.notifyDataSetChanged();
    }
}
