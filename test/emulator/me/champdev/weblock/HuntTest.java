package me.champdev.weblock;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.Arrays;

/** Only in the emulator's test build: plays a film in English with Hindi set, and two sites to find it on (scripts/emulator-test.sh). */
public class HuntTest extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String web = "http://10.0.2.2:8099";
        boolean apart = getIntent().hasExtra("apart");
        if (!apart) App.prefs.edit().putString("audioLang", "hi").apply();
        Catalog.Title t = new Catalog.Title();
        t.id = "tt0000001";
        t.type = "movie";
        t.name = "Test film";
        t.year = "2024";
        WebActivity.chainFor = t.id;
        WebActivity.lineTitle = t;
        WebActivity.lineEpisode = new int[]{0, 0};
        WebActivity.lineSites = new ArrayList<>(Arrays.asList(site("English only", "http://127.0.0.1:8099/language/english.html"), site("Hindi menu", "http://localhost:8099/language/menu.html")));
        if (apart) {   // a film of the catalog, on a site that sends picture and sound apart
            WebActivity.lineSites = new ArrayList<>();
            startActivity(TitleActivity.withTitle(t, WebActivity.open(this, "Apart", web + "/", web + "/language/apart.html")));
            finish();
            return;
        }
        startActivity(TitleActivity.withTitle(t, new Intent(this, PlayerActivity.class)).putExtra("url", web + "/language/en.m3u8").putExtra("headers", "{}")
            .putExtra("site", "First site").putExtra("siteUrl", web + "/").putExtra("pageUrl", web + "/page.html").putExtra("pageTitle", "Film").putExtra("rankKey", "first"));
        finish();
    }

    private static Sites.Site site(String name, String url) {
        Sites.Site s = new Sites.Site();
        s.name = name;
        s.url = url;
        return s;
    }
}
