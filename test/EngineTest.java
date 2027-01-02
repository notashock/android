// javac -d /tmp/engine -cp test/stubs -sourcepath test/stubs:src src/me/champdev/weblock/{Race,Recovery,Probe,Lang,Picture}.java test/EngineTest.java && java -cp /tmp/engine me.champdev.weblock.EngineTest
package me.champdev.weblock;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public class EngineTest {
    static int fails;

    static void check(String name, Object got, Object want) {
        if (!String.valueOf(got).equals(String.valueOf(want))) { fails++; System.out.println("FAIL " + name + ": got " + got + " want " + want); }
    }

    static final byte[] TS = new byte[400 << 10];
    static { for (int i = 0; i < TS.length; i += 188) TS[i] = 0x47; }

    static Probe.Result probe(Map<String, Object> web, String url, long ms) { return Probe.test(http(web, ms), url, false, false); }

    static Probe.Http http(Map<String, Object> web, long ms) {
        return (u, from, max) -> {
            Object o = web.get(u);
            if (o == null) throw new java.io.IOException("refused");
            if (o instanceof Integer) return new Probe.Answer((Integer) o, new byte[0], ms, u);
            byte[] b = o instanceof byte[] ? (byte[]) o : ((String) o).getBytes();
            return new Probe.Answer(200, Arrays.copyOf(b, Math.min(b.length, max)), ms, u);
        };
    }

    static byte[] fixture(String name) throws java.io.IOException { return java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("test/fixtures", name)); }

    static String whole(Map<String, Object> web, String url, String... others) {
        Probe.Http h = http(web, 1);
        java.util.List<Probe.Stream> more = new java.util.ArrayList<>();
        for (String o : others) more.add(new Probe.Stream(o, false, h, o));
        Probe.Whole w = Probe.whole(new Probe.Stream(url, false, h, url), false, () -> more, 20);
        return w.stream.url.replace("https://c.x/", "") + w.audio.toString().replace("https://c.x/", "") + (w.test.silent() ? " silent" : w.test.soundOnly() ? " no picture" : "");
    }

    /** Picture and sound that come apart (one site's films were silent). */
    static void sound() throws Exception {
        byte[] both = fixture("head-av.ts"), picture = fixture("head-video.ts");
        check("tracks", Lang.tracks(both) + " " + Lang.tracks(picture) + " " + Lang.tracks(fixture("init-av.mp4")) + " " + Lang.tracks(fixture("init-video.mp4")) + " " + Lang.tracks(new byte[]{'I', 'D', '3', 4}) + " " + Lang.tracks(new byte[500]), "3 1 3 1 2 0");
        String list = "#EXTM3U\n#EXTINF:4,\n%s\n#EXT-X-ENDLIST\n", master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9\n%s\n";
        Map<String, Object> web = new HashMap<>();
        web.put("https://c.x/v.ts", picture);
        web.put("https://c.x/av.ts", both);
        web.put("https://c.x/a.aac", new byte[]{'I', 'D', '3', 4, 0, 0, 0, 0});
        for (String s : new String[]{"v.ts", "av.ts", "a.aac"}) web.put("https://c.x/" + s.replaceAll("\\..*", ".m3u8"), String.format(list, s));
        web.put("https://c.x/a2.m3u8", String.format(list, "a.aac"));
        web.put("https://c.x/vm.m3u8", String.format(master, "v.m3u8"));
        web.put("https://c.x/i.mp4", fixture("init-video.mp4"));
        web.put("https://c.x/1.m4s", new byte[]{1, 2, 3});
        web.put("https://c.x/f.m3u8", "#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:4,\n1.m4s\n");
        web.put("https://c.x/both.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=9,AUDIO=\"a\"\nv.m3u8\n");
        check("whole film", whole(web, "https://c.x/av.m3u8", "https://c.x/a.m3u8"), "av.m3u8[]");
        check("named in one playlist", whole(web, "https://c.x/both.m3u8", "https://c.x/a.m3u8"), "both.m3u8[]");
        check("sound beside it, in two languages", whole(web, "https://c.x/v.m3u8", "https://c.x/v.m3u8", "https://c.x/a.m3u8", "https://c.x/a2.m3u8"), "v.m3u8[a.m3u8, a2.m3u8]");
        check("main playlist of a silent picture", whole(web, "https://c.x/vm.m3u8", "https://c.x/v.m3u8", "https://c.x/a.m3u8"), "vm.m3u8[a.m3u8]");
        check("MP4 pieces", whole(web, "https://c.x/f.m3u8", "https://c.x/a.m3u8"), "f.m3u8[a.m3u8]");
        check("the playlist with both wins", whole(web, "https://c.x/v.m3u8", "https://c.x/both.m3u8", "https://c.x/a.m3u8"), "both.m3u8[]");
        check("the sound was asked for first", whole(web, "https://c.x/a.m3u8", "https://c.x/v.m3u8"), "v.m3u8[a.m3u8]");
        check("no sound at all", whole(web, "https://c.x/v.m3u8", "https://c.x/gone.m3u8"), "v.m3u8[] silent");
        check("no picture", whole(web, "https://c.x/a.m3u8"), "a.m3u8[] no picture");
        String joined = Probe.joined("https://c.x/v.m3u8", Arrays.asList("https://c.x/a.m3u8", "https://c.x/a2.m3u8"));
        check("joined", joined.startsWith("data:") + " " + Probe.text(joined).split("\n").length + " " + Probe.text(joined).contains("NAME=\"Audio 2\",DEFAULT=NO,AUTOSELECT=YES,URI=\"https://c.x/a2.m3u8\""), "true 5 true");
        String inf = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS=\"%s\",RESOLUTION=1x1%s\nv.m3u8\n";
        check("a claim without sound goes", Probe.honest(String.format(inf, "avc1.64001f", "")), "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9,RESOLUTION=1x1\nv.m3u8\n");
        for (String[] k : new String[][]{{"avc1.64001f,mp4a.40.2", ""}, {"avc1.64001f", ",AUDIO=\"a\""}, {"mp4a.40.2", ""}}) check("an honest one stays", Probe.honest(String.format(inf, k[0], k[1])), String.format(inf, k[0], k[1]));
        check("first and only", Probe.honest("#EXT-X-STREAM-INF:CODECS=\"hvc1.1\",BANDWIDTH=9\nx"), "#EXT-X-STREAM-INF:BANDWIDTH=9\nx");
    }

    public static void main(String[] a) throws Exception {
        check("new site", Race.delay(0), 5000);
        check("quick site", Race.delay(1000), 2500);
        check("usual site", Race.delay(4000), 6000);
        check("slow site", Race.delay(60000), 8000);

        sound();

        Recovery r = new Recovery();
        check("offline waits", r.next(Recovery.Trouble.NETWORK, false, true, true, false), "WAIT_FOR_NETWORK");
        check("1", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "RETRY");
        check("2", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "RETRY");
        check("3", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "REFRESH");
        check("4", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "SPARE");
        check("5", r.next(Recovery.Trouble.NETWORK, true, true, false, false), "GIVE_UP");
        r.calm(1000);
        check("not calm yet", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "SPARE");
        r.calm(120000);
        check("calm", r.next(Recovery.Trouble.NETWORK, true, true, true, false), "RETRY");
        r = new Recovery();
        check("expired address is not asked again", r.next(Recovery.of(403, false), true, true, true, false), "REFRESH");
        check("expired twice", r.next(Recovery.of(410, false), true, true, true, false), "SPARE");
        r = new Recovery();
        check("stalled", r.next(Recovery.Trouble.STALLED, true, true, true, false), "RETRY");
        check("stalled again: no second wait", r.next(Recovery.Trouble.STALLED, true, true, true, false), "REFRESH");
        r = new Recovery();
        check("no page to ask", r.next(Recovery.of(503, false), true, false, true, false), "SPARE");
        check("bad data", r.next(Recovery.of(0, true), true, true, true, false), "SPARE");
        r = new Recovery();
        check("a spare is ready: one quick retry first", r.next(Recovery.Trouble.NETWORK, true, true, true, true), "RETRY");
        check("then the spare", r.next(Recovery.Trouble.NETWORK, true, true, true, true), "SPARE");
        check("stalled with a spare ready", new Recovery().next(Recovery.Trouble.STALLED, true, true, true, true), "SPARE");
        check("gone with a spare ready", new Recovery().next(Recovery.Trouble.GONE, true, true, true, true), "SPARE");
        check("offline keeps the spare", new Recovery().next(Recovery.Trouble.GONE, false, true, true, true), "WAIT_FOR_NETWORK");
        // a 16:9 film on a 20:9 phone (2000 x 900)
        check("fit", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, Picture.FIT, 1, 0, 0)), "[1600.0, 900.0, 1600.0, 900.0]");
        check("fill", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, Picture.FILL, 1, 0, 0)), "[2000.0, 900.0, 2000.0, 1125.0]");
        check("4:3 cuts the sides", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, 4 / 3f, 1, 0, 0)), "[1200.0, 900.0, 1600.0, 900.0]");
        check("18:9 cuts top and bottom", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, 2, 1, 0, 0)), "[1800.0, 900.0, 1800.0, 1012.5]");
        check("stretch", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, Picture.STRETCH, 1, 0, 0)), "[2000.0, 900.0, 2000.0, 900.0]");
        check("twice", java.util.Arrays.toString(Picture.place(2000, 900, 16 / 9f, Picture.FIT, 2, 0, 0)), "[2000.0, 900.0, 3200.0, 1800.0]");
        check("stages", java.util.Arrays.toString(Picture.stages(1.25f)), "[1.0, 1.25, 1.5, 2.0, 3.0]");
        check("stages, same shape", java.util.Arrays.toString(Picture.stages(1)), "[1.0, 1.5, 2.0, 3.0]");
        check("stages, close to one", java.util.Arrays.toString(Picture.stages(1.95f)), "[1.0, 1.5, 1.95, 3.0]");
        check("stages, upright phone", java.util.Arrays.toString(Picture.stages(3.95f)), "[1.0, 1.5, 2.0, 3.0]");
        check("holds near a stage", Picture.held(1.3f, Picture.stages(1.25f)), 1.25f);
        check("follows between", Picture.held(1.75f, Picture.stages(1.25f)), 1.75f);
        check("ends on a stage", Picture.nearest(1.75f, Picture.stages(1.25f)), 2f);
        check("limit", Race.limit(0, false), 20000);
        check("limit, slow site that searches", Race.limit(60000, true), 42000);
        check("still loading", Race.more(20000, -1), 5000);
        check("loaded just now", Race.more(20000, 2000), 8000);
        check("loaded long ago", Race.more(20000, 15000), 0);
        check("never loads", Race.more(40000, -1), 0);
        check("empty buffer", Race.dead(11500, 0, false, true), false);
        check("dead stream", Race.dead(12000, 0, false, true), true);
        check("dead stream, spare ready", Race.dead(6000, 0, true, true), true);
        check("first picture", Race.dead(19500, 0, false, false), false);
        check("no first picture", Race.dead(20000, 0, false, false), true);
        check("slow line", Race.dead(20000, 2 << 20, false, true), false);
        check("slow line for long", Race.dead(30000, 2 << 20, false, true), true);

        String master = "#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=5000000,RESOLUTION=1920x1080\nhi/x.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n/lo/x.m3u8?t=1\n";
        String media = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg0.ts\n#EXTINF:6,\nseg1.ts\n#EXT-X-ENDLIST\n";
        Map<String, Object> web = new HashMap<>();
        web.put("https://c.x/v/master.m3u8", master);
        web.put("https://c.x/lo/x.m3u8?t=1", media);
        web.put("https://c.x/lo/seg0.ts", TS);
        check("lowest quality tried", probe(web, "https://c.x/v/master.m3u8", 100).verdict, "GOOD");
        check("too slow", probe(web, "https://c.x/v/master.m3u8", 9000).verdict, "SLOW");
        web.put("https://c.x/lo/seg0.ts", 403);
        Probe.Result p = probe(web, "https://c.x/v/master.m3u8", 100);
        check("dead piece", p.verdict + " " + p.refused(), "DEAD true");
        web.put("https://c.x/lo/seg0.ts", "<!DOCTYPE html><html>");
        check("web page", probe(web, "https://c.x/v/master.m3u8", 100).verdict, "DEAD");
        web.put("https://c.x/lo/x.m3u8?t=1", media.replace("#EXTINF:6,\nseg0", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:6,\nseg0"));
        check("encrypted pieces are not judged by their bytes", probe(web, "https://c.x/v/master.m3u8", 100).verdict, "GOOD");
        web.put("https://c.x/lo/x.m3u8?t=1", "#EXTM3U\n#EXT-X-ENDLIST\n");
        check("empty", probe(web, "https://c.x/v/master.m3u8", 100).verdict, "DEAD");
        check("no answer", probe(web, "https://gone.x/a.m3u8", 100).verdict, "DEAD");
        check("html for a playlist", probe(new HashMap<>(java.util.Collections.singletonMap("https://c.x/a", (Object) "<html>")), "https://c.x/a", 100).verdict, "DEAD");
        check("byte range", Probe.first("#EXTM3U\n#EXTINF:4,\n#EXT-X-BYTERANGE:1000@2000\nall.ts\n", "https://c.x/a/b.m3u8").from, 2000);
        check("odd address", Probe.resolve("https://c.x/a b/c.m3u8", "d e.ts"), "https://c.x/a b/d e.ts");
        // ---- audio languages ----
        check("tag, three letters", Lang.code("hin"), "hi");
        check("tag with a country", Lang.code("pt-BR"), "pt");
        check("tag, the other three letters", Lang.code("fre"), "fr");
        check("no tag", Lang.code("und") + Lang.code(null) + Lang.code(""), "");
        check("Indonesian", Lang.code("in") + Lang.code("id") + Lang.code("ind"), "ididid");
        check("dub", Lang.named("Hindi Dub", false), "[hi]");
        check("own script", Lang.named("\u0939\u093f\u0928\u094d\u0926\u0940", false), "[hi]");
        check("server", Lang.named("Server 3 (Tamil)", false), "[ta]");
        check("letters", Lang.named("HIN 1080p", false), "[hi]");
        check("several", Lang.named("English, Hindi", false), "[en, hi]");
        check("a server's name", Lang.named("VidCloud HD DUB", false), "[]");
        check("subtitles are not audio", Lang.named("English Sub", false), "[]");
        check("anime sub", Lang.named("English Sub", true), "[ja]");
        check("anime dub", Lang.named("Dub", true), "[en]");
        check("anime Hindi dub", Lang.named("Hindi Dub", true), "[hi]");
        check("Hindi with English subtitles", Lang.named("Hindi (Eng Sub)", false) + "" + Lang.named("Subtitles: Hindi", false) + Lang.named("Hindi Subtitles", false), "[hi][][]");
        check("a whole name for a tag", Lang.code("Hindi") + Lang.code("Unknown"), "hi");
        check("what to look for", Lang.names("hi", false).containsAll(java.util.Arrays.asList("hindi", "\u0939\u093f\u0928\u094d\u0926\u0940")) + " " + Lang.names("en", true).contains("dub") + " " + Lang.short3("fr"), "true true [fra, fre]");
        check("a tag beats the name", Lang.track("eng", "Hindi", "hi"), false);
        check("only a name", Lang.track(null, "Hindi 5.1", "hi") + " " + Lang.track("und", "Audio 1", "hi"), "true false");
        check("HLS", Lang.of("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Hindi\",URI=\"h.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"eng\",NAME=\"x\"\n#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"fr\",NAME=\"x\""), "[hi, en]");
        check("DASH", Lang.of("<?xml?><MPD><AdaptationSet contentType=\"audio\" lang=\"ta\"><S/></AdaptationSet><AdaptationSet contentType=\"video\" lang=\"en\"><S/></AdaptationSet></MPD>"), "[ta]");
        Map<String, Object> tagged = new HashMap<>();
        tagged.put("https://c.x/m.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"hi\",NAME=\"x\"\n#EXT-X-STREAM-INF:BANDWIDTH=100\nx.m3u8\n");
        tagged.put("https://c.x/x.m3u8", "#EXTM3U\n#EXTINF:4,\n1.ts\n");
        tagged.put("https://c.x/1.ts", TS);
        String apart = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Hindi\",LANGUAGE=\"hi\",URI=\"hi.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Tamil\",URI=\"ta.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=100\nx.m3u8\n";
        Map<String, Object> sound = new HashMap<>(tagged);
        sound.put("https://c.x/v.m3u8", apart);
        sound.put("https://c.x/hi.m3u8", "#EXTM3U\n#EXTINF:4,\n1.ts\n");
        check("its sound has to come", Probe.voice(http(sound, 10), "https://c.x/v.m3u8", "hi") + " " + Probe.voice(http(sound, 10), "https://c.x/v.m3u8", "ta") + " " + Probe.voice(http(sound, 10), "https://c.x/v.m3u8", "en"), "true false true");
        byte[] piece = new byte[188 * 4];
        java.util.Arrays.fill(piece, (byte) 0xFF);
        int[][] tables = {{0x47, 0x40, 0, 0x10, 0, 0, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xF0, 0}, {0x47, 0x50, 0, 0x10, 0, 2, 0xB0, 29, 0, 1, 0xC1, 0, 0, 0xE1, 0, 0xF0, 0, 0x1B, 0xE1, 0, 0xF0, 0, 0x0F, 0xE1, 1, 0xF0, 6, 0x0A, 4, 'h', 'i', 'n', 0}, {0x47}, {0x47}};
        for (int i = 0; i < 4; i++) for (int k = 0; k < tables[i].length; k++) piece[i * 188 + k] = (byte) tables[i][k];
        check("the language in a TS piece", Lang.spoken(piece), "[hi]");
        StringBuilder mp4 = new StringBuilder("\0\0\0\u0018ftypiso6....moov");
        for (String[] k : new String[][]{{"vide", "eng"}, {"soun", "tam"}}) {
            int bits = 0;
            for (char c : k[1].toCharArray()) bits = bits << 5 | c - 0x60;
            mp4.append("mdhd").append(new String(new char[20])).append((char) (bits >> 8)).append((char) (bits & 255)).append("....hdlr").append(new String(new char[8])).append(k[0]).append("....");
        }
        check("the language in an MP4 header", Lang.spoken(mp4.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), "[ta]");
        Probe.Result eng = new Probe.Result(Probe.Verdict.GOOD, 0, 0, "");
        eng.spoken = java.util.Collections.singleton("en");
        check("a pressed button counts more than a tag in the piece", eng.speaks("hi", true, false) + " " + eng.speaks("hi", false, false), "true false");
        check("the test reads the languages too", probe(tagged, "https://c.x/m.m3u8", 10).langs, "[hi]");

        System.out.println(fails == 0 ? "ok" : fails + " failed");
        if (fails > 0) System.exit(1);
    }
}
