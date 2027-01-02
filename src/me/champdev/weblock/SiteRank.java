package me.champdev.weblock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which site to try first: a small self-learning score per site, from what happened the last times a title was opened there
 * (the same algorithm as the Windows app, desktop/core/src/ranking.rs). Plain Java, no Android: test/SiteRankTest.java runs it.
 *
 * <pre>
 * score       = reliability × speed × penalty × languages + exploration
 * reliability = (ok + 1) / (ok + fail + 2)        Laplace-smoothed success rate: a new site starts at 0.5
 * speed       = 0.6 + 0.4 × e^(−avgMs / 15000)    a site that plays in 3 s beats one that takes 30 s
 * penalty     = 0.6 ^ failsInARow × (0.5 if it failed in the last 30 min)
 * languages   = 1 + 0.6 × how often its films had more than one audio language; with a language set and known for the site:
 *               0.6 + 1.2 × how often they had that one
 * exploration = 0.15 × √(ln(N + 1) / (n + 1))      UCB1: sites with few tries still get tried now and then
 * </pre>
 *
 * Before a new result is added, ok and fail are multiplied by ½^(days since the last result / 14): old results fade, so the
 * order follows how the sites behave now. Saved as text in the "siteStats" pref (one site per line).
 */
final class SiteRank {
    static final double HALF_LIFE_SECS = 14 * 86400.0;
    static final long COOLDOWN_SECS = 30 * 60;
    /** What several audio languages are worth: such a site goes before a faster one with the original only, not before one that works far more often. */
    static final double MULTI = 0.6;

    /** WORKED: a stream really played (Race.PROVEN_MS). ABANDONED: half a failure. OUTRUN: another site was faster; only its time counts. */
    enum Outcome { WORKED, FAILED, ABANDONED, OUTRUN }

    static final class Stats {
        double ok, fail, avgMs;
        double multi = -1;     // how often its films could be heard in several languages, 0..1; -1 before the first film
        Map<String, Double> langs = new HashMap<>();   // how often they had a language, by its two letters: those that were seen or asked for
        int failsInARow;
        long last, lastFail;   // unix seconds, 0 = never

        Stats copy() {
            Stats c = new Stats();
            c.ok = ok; c.fail = fail; c.avgMs = avgMs; c.multi = multi; c.langs = langs; c.failsInARow = failsInARow; c.last = last; c.lastFail = lastFail;
            return c;
        }

        void decay(long now) {
            if (last > 0 && now > last) {
                double k = Math.pow(0.5, (now - last) / HALF_LIFE_SECS);
                ok *= k;
                fail *= k;
            }
        }

        double tries() { return ok + fail; }
    }

    final Map<String, Stats> sites = new HashMap<>();
    String language = "";   // the one you listen in, "" for the original

    void record(String site, Outcome o, long ms, long now) {
        if (site == null || site.isEmpty()) return;
        Stats s = sites.get(site);
        if (s == null) sites.put(site, s = new Stats());
        s.decay(now);
        if (o == Outcome.WORKED) {
            s.avgMs = s.ok < 0.5 ? ms : 0.7 * s.avgMs + 0.3 * ms;
            s.ok += 1;
            s.failsInARow = 0;
        } else if (o == Outcome.OUTRUN) {
            s.avgMs = s.avgMs <= 0 ? ms : 0.7 * s.avgMs + 0.3 * ms;
        } else {
            s.fail += o == Outcome.FAILED ? 1 : 0.5;
            s.failsInARow++;
            s.lastFail = now;
        }
        s.last = now;
    }

    /** A film of the site has sound in this many languages. */
    void speaks(String site, int languages) {
        if (site == null || site.isEmpty()) return;
        Stats s = sites.get(site);
        if (s == null) sites.put(site, s = new Stats());
        double now = languages > 1 ? 1 : 0;
        s.multi = s.multi < 0 ? now : 0.7 * s.multi + 0.3 * now;   // one film in its original language only does not undo what the others showed
    }

    /** A film of the site was heard in these languages, and so not in the others known of it. */
    void heard(String site, java.util.Collection<String> languages) {
        if (site == null || site.isEmpty() || languages.isEmpty()) return;
        Map<String, Double> known = sites.computeIfAbsent(site, k -> new Stats()).langs;
        for (Map.Entry<String, Double> e : known.entrySet()) e.setValue(0.7 * e.getValue() + (languages.contains(e.getKey()) ? 0.3 : 0));
        for (String l : languages) known.putIfAbsent(l, 1.0);
    }

    /** The site was asked for this language, and had the film without it. */
    void lacks(String site, String language) {
        if (site == null || site.isEmpty()) return;
        sites.computeIfAbsent(site, k -> new Stats()).langs.merge(language, 0.0, (old, none) -> 0.7 * old);
    }

    /** How often its films have the language you set, 0..1; -1 when not known. */
    double has(String site) { Stats s = sites.get(site); return s == null ? -1 : s.langs.getOrDefault(language, -1.0); }

    /** Whether its films mostly come with several audio languages; `listed` (what its list says of it) while that is not known. */
    boolean multi(String site, boolean listed) { Stats s = sites.get(site); return s == null || s.multi < 0 ? listed : s.multi >= 0.5; }

    /** The score, with what the site's list says of its languages while none of its films was seen. */
    double score(String site, boolean listed, long now) {
        Stats s = sites.get(site);
        return score(site, now) * (listed && (s == null || s.multi < 0) && has(site) < 0 ? 1.4 : 1);
    }

    double score(String site, long now) {
        double total = 0;
        for (Stats x : sites.values()) { Stats d = x.copy(); d.decay(now); total += d.tries(); }
        Stats raw = sites.get(site);
        if (raw == null) return 0.5 * 0.8 + explore(total, 0);
        Stats s = raw.copy();
        s.decay(now);
        double reliability = (s.ok + 1) / (s.ok + s.fail + 2);
        double speed = s.ok > 0 ? 0.6 + 0.4 * Math.exp(-s.avgMs / 15000) : 0.8;
        double penalty = Math.pow(0.6, Math.min(s.failsInARow, 6));
        if (s.lastFail > 0 && now - s.lastFail < COOLDOWN_SECS) penalty *= 0.5;
        double has = has(site);
        return reliability * speed * penalty * (has < 0 ? 1 + MULTI * Math.max(0, s.multi) : 0.6 + 1.2 * has) + explore(total, s.tries());
    }

    /** How long this site usually takes to a stream, 0 when not known. */
    double usualMs(String site) { Stats s = sites.get(site); return s == null ? 0 : s.avgMs; }

    /** Success rate in percent for a site with results, else -1. */
    int rate(String site, long now) {
        Stats raw = sites.get(site);
        if (raw == null) return -1;
        Stats s = raw.copy();
        s.decay(now);
        return s.tries() < 0.5 ? -1 : (int) Math.round(s.ok / s.tries() * 100);
    }

    /** The given sites, best first (ties keep their order). */
    List<String> rank(List<String> keys, long now) {
        List<String> out = new ArrayList<>(keys);
        final Map<String, Double> sc = new HashMap<>();
        for (String k : out) sc.put(k, score(k, now));
        final List<String> given = new ArrayList<>(keys);
        out.sort((a, b) -> {
            int c = Double.compare(sc.get(b), sc.get(a));
            return c != 0 ? c : Integer.compare(given.indexOf(a), given.indexOf(b));
        });
        return out;
    }

    static double explore(double total, double n) {
        return 0.15 * Math.sqrt(Math.log(total + 1) / (n + 1));
    }

    String toText() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Stats> e : sites.entrySet()) {
            Stats s = e.getValue();
            b.append(e.getKey().replace('\t', ' ').replace('\n', ' ')).append('\t').append(s.ok).append('\t').append(s.fail).append('\t')
                .append(s.avgMs).append('\t').append(s.failsInARow).append('\t').append(s.last).append('\t').append(s.lastFail).append('\t').append(s.multi).append('\t');
            for (Map.Entry<String, Double> l : s.langs.entrySet()) b.append(l.getKey()).append(':').append(l.getValue()).append(' ');
            b.append('\n');
        }
        return b.toString();
    }

    static SiteRank fromText(String text) {
        SiteRank r = new SiteRank();
        if (text == null) return r;
        for (String line : text.split("\n")) {
            String[] p = line.split("\t");
            if (p.length < 7) continue;
            try {
                Stats s = new Stats();
                s.ok = Double.parseDouble(p[1]); s.fail = Double.parseDouble(p[2]); s.avgMs = Double.parseDouble(p[3]);
                s.failsInARow = Integer.parseInt(p[4]); s.last = Long.parseLong(p[5]); s.lastFail = Long.parseLong(p[6]);
                if (p.length > 7) s.multi = Double.parseDouble(p[7]);
                if (p.length > 8) for (String l : p[8].trim().split(" ")) if (l.indexOf(':') > 0) s.langs.put(l.substring(0, l.indexOf(':')), Double.parseDouble(l.substring(l.indexOf(':') + 1)));
                r.sites.put(p[0], s);
            } catch (NumberFormatException ignored) { }
        }
        return r;
    }
}
