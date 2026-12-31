package me.champdev.weblock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Domain blocklist (HaGeZi Pro mini + pop-up ads). Bundled copy, refreshed weekly. */
final class AdBlock {
    /** Where the list is kept: its author's GitLab copy, then GitHub (which has taken the account down more than once). */
    static final String[] MIRRORS = {
        "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/"};
    static final String[] LISTS = {"pro.mini-onlydomains.txt", "popupads-onlydomains.txt"};
    static final int ENOUGH = 10000;   // fewer lines than this is an error page or half a list
    static final long WEEK = 7L * 24 * 3600 * 1000;

    // ponytail: ~120k domains in a HashSet is ~12MB; switch to a sorted array if low-RAM TVs struggle
    static volatile Set<String> hosts = Collections.emptySet();

    static boolean enabled() {
        return App.prefs.getBoolean("adblock", true);
    }

    /** True for the host or any parent domain on the list. */
    static boolean blocked(String host) {
        Set<String> set = hosts;
        for (String h = host; h != null; ) {
            if (set.contains(h)) return true;
            int dot = h.indexOf('.');
            h = dot < 0 ? null : h.substring(dot + 1);
        }
        return false;
    }

    static void load() {
        File f = new File(App.app.getFilesDir(), "blocklist.txt");
        try (InputStream in = f.exists() ? new java.io.FileInputStream(f) : App.app.getAssets().open("blocklist.txt")) {
            hosts = read(in, new HashSet<>());
        } catch (IOException ignored) { }
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) Warp.whenSettled(() -> App.io.execute(() -> refresh(f)));
    }

    static void refresh(File f) {
        Set<String> fresh = null;
        for (String mirror : MIRRORS) {
            Set<String> got = new HashSet<>();
            try {
                for (String list : LISTS) read(Warp.open(mirror + list).getInputStream(), got);
            } catch (IOException e) {
                continue;
            }
            if (got.size() >= ENOUGH) { fresh = got; break; }
        }
        if (fresh == null) return;   // the list there is stays; tried again on the next start
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(String.join("\n", fresh).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return;
        }
        if (tmp.renameTo(f)) hosts = fresh;
    }

    static Set<String> read(InputStream in, Set<String> into) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (!line.isEmpty() && line.charAt(0) != '#') into.add(line);
            }
        }
        return into;
    }
}
