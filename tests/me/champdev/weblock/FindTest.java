package me.champdev.weblock;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** The search rules of the Android app against tests/search-cases.tsv. Run: tests/run.sh */
public class FindTest {
    static void same(Object want, Object got, String what) {
        if (!want.equals(got)) throw new AssertionError(what + ": expected " + want + ", got " + got);
    }

    public static void main(String[] a) throws Exception {
        int n = 0;
        for (String line : Files.readAllLines(Paths.get(a[0]))) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] c = line.split("\t", -1);
            if (c[0].equals("score")) same(Integer.valueOf(c[3]), Find.score(c[1], c[2]), line);
            else if (c[0].equals("hint")) same(Arrays.asList(c[2], c[3]), Arrays.asList(Find.hint(c[1])), line);
            else if (c[0].equals("kind")) same(c[4], Find.kindOf(c[1].equals("series"), c[2], c[3].equals("anime")), line);
            else throw new AssertionError("unknown case " + line);
            n++;
        }
        List<String> all = Arrays.asList("anime:One Piece", "series:One Piece (live action)", "movie:Other 1", "movie:Other 2", "movie:Other 3", "movie:Other 4", "movie:Other 5");
        Map<String, Find.Group> g = Find.sortOut(all, t -> t.split(":")[1], t -> t.split(":")[0], Arrays.asList("one piece"));
        same(3, g.get("movie").items.size(), "loose finds are cut to 3 a type");
        same(Arrays.asList("anime", "series", "movie"), Find.order(g, ""), "best fit first");
        same(Arrays.asList("movie", "anime", "series"), Find.order(g, "movie"), "the type asked for first");
        same(5, Find.sortOut(all.subList(2, 7), t -> t, t -> "movie", Arrays.asList("xyz")).get("movie").items.size(), "nothing fits by name: all of them stay");
        System.out.println("PASS " + n + " shared cases, 4 sorting checks");
    }
}
