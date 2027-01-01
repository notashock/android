package me.champdev.weblock;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** What the Android app recommends, against tests/taste-cases.tsv. Run: tests/run.sh */
public class TasteTest {
    public static void main(String[] a) throws Exception {
        int n = 0;
        List<Taste.Item> seen = new ArrayList<>(), items = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get(a[0]))) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] c = line.split("\t", -1);
            Taste.Item t = new Taste.Item();
            if (c[0].equals("seen")) {
                t.kind = c[1]; t.genres = c[2]; t.lang = c[3]; t.w = Double.parseDouble(c[4]);
                t.id = "s" + seen.size();
                if (c.length > 5) t.year = c[5];
                seen.add(t);
                continue;
            }
            if (c[0].equals("item")) {
                t.id = c[1]; t.genres = c[2]; t.lang = c[3]; t.rating = Double.parseDouble(c[4]); t.year = c[6];
                if (!c[5].isEmpty()) t.votes = Integer.parseInt(c[5]);
                items.add(t);
                continue;
            }
            if (c[0].equals("genres")) FindTest.same(c[2], String.join(",", Taste.genresOf(c[1])), line);
            else if (c[0].equals("weight")) FindTest.same(true, Math.abs(Taste.weight(Double.parseDouble(c[1]), c[2].equals("yes"), Double.parseDouble(c[3]), Integer.parseInt(c[4])) - Double.parseDouble(c[5])) < 1e-9, line);
            else if (c[0].equals("rank") || c[0].equals("learn")) {
                boolean learn = c[0].equals("learn");
                Taste.Model m = learn ? Taste.learn(seen, items, c[1], 2026) : null;
                List<String> ids = new ArrayList<>();
                for (Taste.Item x : Taste.rank(items, Taste.profile(seen, c[1]), new HashSet<>(Arrays.asList(c[2].split(","))), 2026, m)) ids.add(x.id);
                if (learn) ids = m == null ? Arrays.asList("none") : ids.subList(0, 2);
                FindTest.same(c[3], String.join(",", ids), line);
                seen.clear();
                items.clear();
            } else throw new AssertionError("unknown case " + line);
            n++;
        }
        System.out.println("PASS " + n + " shared recommendation cases");
    }
}
