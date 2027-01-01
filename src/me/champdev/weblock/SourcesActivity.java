package me.champdev.weblock;

import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings, Sources: AnantPlay's index is always offered, added only on request, plus any index added by link. An added index lists
 * its sources, each with its own Add; only added sources are downloaded. 18+ ones show once 18+ is unlocked.
 */
public class SourcesActivity extends Home {
    static final List<String> busy = new ArrayList<>();   // indexes and sources being downloaded right now
    final java.util.Set<String> tried = new java.util.HashSet<>();   // indexes this visit already asked for by itself

    @Override boolean tabs() { return false; }

    @Override void build() {
        col.removeAllViews();
        firstCard = null;
        TextView title = text(App.t(R.string.sources_title), sp(26, 22), TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        col.addView(title);
        TextView hint = text(App.t(R.string.sources_hint), 13, MUTED, false);
        hint.setPadding(0, 0, 0, dp(14));
        col.addView(hint);

        List<String> indexes = new ArrayList<>(Sources.indexes());
        if (!indexes.contains(Sources.INDEX)) indexes.add(0, Sources.INDEX);
        for (String index : indexes) indexCard(index);

        single(R.drawable.ic_add);
        secBox.addView(settingRow(R.drawable.ic_add, App.t(R.string.sources_add_index), App.t(R.string.sources_add_index_help), null, v -> addIndexDialog()));
        android.view.View first = firstCard;
        if (App.tv && first != null && !skipFocus && !first.requestFocus()) col.post(first::requestFocus);
    }

    String indexName(String url) {
        return url.equals(Sources.INDEX) ? App.t(R.string.sources_index_name) : Sites.hostOf(url);
    }

    void indexCard(String index) {
        boolean added = Sources.indexes().contains(index);
        section(indexName(index), R.drawable.ic_folder, true);
        String help = index.equals(Sources.INDEX) ? App.t(R.string.sources_index_help) : index;
        TextView does = new TextView(this);   // what a press does, in words: "Index added" alone did not say it can be removed
        does.setText(App.t(added ? R.string.home_remove : R.string.sources_add));
        does.setTextColor(added ? MUTED : ACCENT);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(added ? R.string.sources_index_added : R.string.sources_index_add), help, does, v -> {
            if (!Sources.indexes().contains(index)) { Sources.addIndex(index); fetchIndex(index); }
            else confirm(App.t(R.string.sources_remove_index_title), App.t(R.string.sources_remove_index_msg, indexName(index)), App.t(R.string.home_remove), () -> {
                Sources.removeIndex(index);
                build();
            });
        }));
        if (!added) return;

        List<Sources.Source> listed = Sources.listed(index);
        if (listed.isEmpty()) {
            // Never downloaded: asked for once per visit, then the row waits for a press. Asking on every redraw made a dead link
            // loop for good (ask, fail, message, redraw, ask...), and the redraw from inside this one drew the rows below twice
            if (!busy.contains(index) && !Sources.indexFile(index).exists() && tried.add(index)) { busy.add(index); load(index); }
            boolean loading = busy.contains(index);
            secBox.addView(settingRow(R.drawable.ic_refresh, App.t(loading ? R.string.sources_loading : R.string.sources_unreachable), index, null, v -> fetchIndex(index)));
            return;
        }
        boolean adult = Iptv.adultShown();
        for (Sources.Source s : listed) {
            if (s.adult && (s.known() || !adult)) continue;   // one Mature row below stands for all of them; none of it with Mature off
            boolean on = Sources.isAdded(s.url), loading = busy.contains(s.url);
            TextView value = new TextView(this);
            String name = s.name.isEmpty() ? App.t(R.string.sources_title_links) : s.name;
            String kind = App.t(s.type.equals(Sources.SITES) ? R.string.sources_type_sites : s.type.equals(Sources.PLAYLIST) ? R.string.sources_type_playlist : s.type.equals(Sources.EVENTS) ? R.string.sources_type_events : R.string.sources_type_deeplinks);
            String about = !s.known() ? App.t(R.string.sources_newer) : (kind.equals(name) ? "" : kind) + (s.adult ? " · 18+" : "") + (s.description.isEmpty() ? "" : " · " + s.description);
            about = about.replaceFirst("^ · ", "");
            int icon = s.type.equals(Sources.PLAYLIST) ? R.drawable.ic_live : s.type.equals(Sources.SITES) ? R.drawable.ic_language : s.type.equals(Sources.EVENTS) ? R.drawable.ic_trophy : R.drawable.ic_movie;
            secBox.addView(settingRow(icon, name, about, value, v -> {
                if (!s.known() || busy.contains(s.url)) return;
                if (Sources.isAdded(s.url)) { Sources.remove(s.url); build(); }
                else add(s);
            }));
            value.setText(App.t(!s.known() ? R.string.home_none : loading ? R.string.sources_loading : on ? R.string.sources_added : R.string.sources_add));
            value.setTextColor(on ? GREEN : s.known() ? ACCENT : MUTED);
        }
        List<Sources.Source> mature = Sources.mature(index);
        if (!adult || mature.isEmpty()) return;
        boolean all = true;
        for (Sources.Source s : mature) all &= Sources.isAdded(s.url);
        boolean on = all, loading = busy.contains("mature:" + index);
        TextView value = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_lock, App.t(R.string.home_group_mature), App.t(R.string.sources_type_playlist) + " · " + App.t(R.string.sources_lists, mature.size()), value, v -> {
            if (busy.contains("mature:" + index)) return;
            if (on) { for (Sources.Source s : mature) Sources.remove(s.url); build(); return; }
            busy.add("mature:" + index);
            build();
            Warp.whenSettled(() -> App.io.execute(() -> {
                for (Sources.Source s : mature) if (!Sources.isAdded(s.url)) { Sources.add(s); Sources.fetch(s); }
                Sources.changed();
                runOnUiThread(() -> {
                    busy.remove("mature:" + index);
                    toast(App.t(R.string.sources_added_toast, App.t(R.string.home_group_mature)));
                    if (!isFinishing()) build();
                });
            }));
        }));
        value.setText(App.t(loading ? R.string.sources_loading : on ? R.string.sources_added : R.string.sources_add));
        value.setTextColor(on ? GREEN : ACCENT);
    }

    void fetchIndex(String index) {
        if (busy.contains(index)) return;
        busy.add(index);
        build();
        load(index);
    }

    void load(String index) {
        Warp.whenSettled(() -> App.io.execute(() -> {
            boolean ok = Sources.fetchIndex(index);
            runOnUiThread(() -> {
                busy.remove(index);
                if (!ok) toast(App.t(R.string.sources_unreachable_toast));
                if (!isFinishing()) build();
            });
        }));
    }

    void add(Sources.Source s) {
        Sources.add(s);
        busy.add(s.url);
        build();
        Warp.whenSettled(() -> App.io.execute(() -> {
            Sources.fetch(s);
            Sources.changed();
            boolean ok = Sources.data(s).exists();
            runOnUiThread(() -> {
                busy.remove(s.url);
                toast(App.t(ok ? R.string.sources_added_toast : R.string.sources_unreachable_toast, s.name.isEmpty() ? App.t(R.string.sources_title_links) : s.name));
                if (!isFinishing()) build();
            });
        }));
    }

    /**
     * Asks for an index link and keeps it only once it loads as a list of sources: a link that is no address ("https://backend/src/...",
     * issue #38) or no index stays in the box with what is wrong, instead of becoming an index that can never load.
     */
    void addIndexDialog() {
        EditText in = WebActivity.field(this, "https://example.com/index.json", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog dialog = new Popup(this).setTitle(App.t(R.string.sources_add_index)).setMessage(App.t(R.string.sources_add_index_help)).setView(WebActivity.box(this, in))
            .setPositiveButton(App.t(R.string.home_save), null)
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        android.widget.Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v -> {
            String typed = in.getText().toString().trim(), url = typed.matches("(?i)https?://.+") ? typed : "https://" + typed;
            if (typed.isEmpty()) return;
            if (!webAddress(url)) { in.setError(App.t(R.string.sources_bad_link)); return; }
            if (Sources.indexes().contains(url)) { dialog.dismiss(); return; }
            save.setEnabled(false);
            in.setError(null);
            Warp.whenSettled(() -> App.io.execute(() -> {
                boolean ok = Sources.fetchIndex(url);
                if (!ok) Sources.indexFile(url).delete();
                runOnUiThread(() -> {
                    if (!dialog.isShowing()) { if (ok) Sources.indexFile(url).delete(); return; }   // cancelled while it was checked: nothing is kept
                    save.setEnabled(true);
                    if (!ok) { in.setError(App.t(R.string.sources_not_index)); return; }
                    Sources.addIndex(url);
                    dialog.dismiss();
                    if (!isFinishing()) build();
                });
            }));
        });
    }

    /** An http(s) address with a real host: a name with a dot ("example.com"), an IP address, or localhost. */
    static boolean webAddress(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            String host = u.getHost();
            return ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme())) && host != null
                && (host.contains(".") || host.contains(":") || host.equalsIgnoreCase("localhost")) && !host.endsWith(".");
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }
}
