// javac -d /tmp/siterank src/me/champdev/weblock/SiteRank.java test/SiteRankTest.java && java -cp /tmp/siterank me.champdev.weblock.SiteRankTest
package me.champdev.weblock;

import java.util.Arrays;

public class SiteRankTest {
    static int fails;
    static final long DAY = 86400, T0 = 1_800_000_000L;

    static void check(String name, Object got, Object want) {
        if (!got.equals(want)) { fails++; System.out.println("FAIL " + name + ": got " + got + " want " + want); }
    }

    public static void main(String[] a) {
        SiteRank r = new SiteRank();
        for (int i = 0; i < 5; i++) { r.record("good", SiteRank.Outcome.WORKED, 3000, T0 + i); r.record("bad", SiteRank.Outcome.FAILED, 0, T0 + i); }
        check("working sites rise", r.rank(Arrays.asList("bad", "good"), T0 + DAY), Arrays.asList("good", "bad"));
        check("rate good", r.rate("good", T0 + DAY), 100);
        check("rate bad", r.rate("bad", T0 + DAY), 0);

        r = new SiteRank();
        for (int i = 0; i < 4; i++) { r.record("fast", SiteRank.Outcome.WORKED, 2000, T0 + i); r.record("slow", SiteRank.Outcome.WORKED, 40000, T0 + i); }
        check("faster wins", r.rank(Arrays.asList("slow", "fast"), T0 + DAY), Arrays.asList("fast", "slow"));

        r = new SiteRank();
        for (int i = 0; i < 3; i++) { r.record("a", SiteRank.Outcome.WORKED, 5000, T0 + i); r.record("b", SiteRank.Outcome.WORKED, 5000, T0 + i); }
        r.record("a", SiteRank.Outcome.FAILED, 0, T0 + 100);
        check("fresh failure drops", r.rank(Arrays.asList("a", "b"), T0 + 200), Arrays.asList("b", "a"));

        r = new SiteRank();
        for (int i = 0; i < 6; i++) r.record("site", SiteRank.Outcome.FAILED, 0, T0 + i);
        double before = r.score("site", T0 + DAY);
        r.record("site", SiteRank.Outcome.WORKED, 4000, T0 + 60 * DAY);
        r.record("site", SiteRank.Outcome.WORKED, 4000, T0 + 60 * DAY + 10);
        check("fixed site recovers", r.score("site", T0 + 60 * DAY + 20) > before * 2, true);

        r = new SiteRank();
        for (int i = 0; i < 20; i++) { r.record("meh", SiteRank.Outcome.WORKED, 20000, T0 + i); r.record("meh", SiteRank.Outcome.FAILED, 0, T0 + i); }
        check("untried explored", r.rank(Arrays.asList("meh", "new"), T0 + 100), Arrays.asList("new", "meh"));

        r = new SiteRank();
        for (int i = 0; i < 5; i++) {
            r.record("original", SiteRank.Outcome.WORKED, 3000, T0 + i);
            r.record("dual", SiteRank.Outcome.WORKED, 9000, T0 + i);
            r.record("broken", SiteRank.Outcome.FAILED, 0, T0 + i);
        }
        r.speaks("original", 1); r.speaks("dual", 2); r.speaks("broken", 3);
        check("several languages go first", r.rank(Arrays.asList("broken", "original", "dual"), T0 + DAY), Arrays.asList("dual", "original", "broken"));
        r.speaks("dual", 1);
        check("one film does not undo it", SiteRank.fromText(r.toText()).multi("dual", false), true);
        check("the list counts while nothing is known", r.multi("new", true) && !r.multi("original", true) && r.score("new", true, T0) > r.score("new", T0), true);
        SiteRank l = new SiteRank();
        for (String s : new String[]{"hindi", "multi", "english"}) for (int i = 0; i < 4; i++) l.record(s, SiteRank.Outcome.WORKED, 4000, T0 + i);
        l.speaks("multi", 3); l.heard("hindi", java.util.Arrays.asList("hi")); l.lacks("english", "hi");
        l = SiteRank.fromText(l.toText());
        check("no language set: several first", l.rank(java.util.Arrays.asList("english", "multi", "hindi"), T0).get(0), "multi");
        l.language = "hi";
        check("the language you chose goes first", l.rank(java.util.Arrays.asList("english", "multi", "hindi"), T0).toString(), "[hindi, multi, english]");
        l.heard("hindi", java.util.Arrays.asList("en"));
        check("one film without it does not undo it", Math.round(l.has("hindi") * 10) + "", "7");
        check("stats from before are kept", SiteRank.fromText("s\t2.0\t0.0\t4000.0\t0\t5\t0\n").sites.get("s").multi, -1.0);

        r = new SiteRank();
        r.record("s", SiteRank.Outcome.ABANDONED, 0, T0);
        check("abandon half", r.sites.get("s").fail, 0.5);
        r.record("s", SiteRank.Outcome.OUTRUN, 9000, T0 + 5);
        check("outrun is no failure", r.sites.get("s").fail < 0.51 && r.sites.get("s").ok < 0.01, true);
        check("outrun keeps the time", r.usualMs("s"), 9000.0);
        SiteRank back = SiteRank.fromText(r.toText());
        check("round trip", Math.round(back.sites.get("s").fail * 100), 50L);
        check("round trip last", back.sites.get("s").last, r.sites.get("s").last);

        System.out.println(fails == 0 ? "SiteRankTest: all passed" : "SiteRankTest: " + fails + " failed");
        if (fails > 0) System.exit(1);
    }
}
