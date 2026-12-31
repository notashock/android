package me.champdev.weblock;

import android.app.Activity;
import android.content.Intent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** All of a row's titles as a grid, in the row's order: what a row's More card opens. */
public class ListActivity extends Home {
    // ponytail: the list is handed over in memory (rows come from brand lists, My list and search: no one address to load it again from);
    // after the system restarts the app in the background this screen closes back to the row
    static String name = "";
    static List<Catalog.Title> titles;
    static String type, pages;   // set: the grid is that list (loadPage's type and genre), page after page as it is scrolled

    static void open(Activity from, String name, List<Catalog.Title> titles) {
        open(from, name, titles, null, null);
    }

    static void open(Activity from, String name, List<Catalog.Title> titles, String type, String pages) {
        ListActivity.name = name;
        ListActivity.titles = titles;
        ListActivity.type = type;
        ListActivity.pages = pages;
        from.startActivity(new Intent(from, ListActivity.class));
    }

    // This screen's own copy: a list screen opened from this one (a title's cast) sets the statics again before Back comes here
    String myName = "", myType, myPages;
    List<Catalog.Title> myTitles;

    @Override protected void onCreate(android.os.Bundle state) {
        myName = name;
        myTitles = titles;
        myType = type;
        myPages = pages;
        super.onCreate(state);
    }

    @Override boolean tabs() { return false; }

    @Override String pageName() { return String.valueOf(myName); }

    @Override void build() {
        col.removeAllViews();
        firstCard = null;
        if (myTitles == null) { finish(); return; }
        TextView title = text(myPages != null ? myName : myName + "  ·  " + myTitles.size(), sp(26, 22), TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        col.addView(title);
        if (myPages != null) {
            LinearLayout holder = new LinearLayout(this);
            holder.setOrientation(LinearLayout.VERTICAL);
            col.addView(holder);
            focusFirst = App.tv && !skipFocus;   // the posters arrive after this: the first one takes the focus then (focusContent)
            loadPage(myType, myPages, 0, holder, new Grid(holder, posterCols()), built);
            return;
        }
        Grid grid = new Grid(col, posterCols());
        for (Catalog.Title t : myTitles) grid.add(posterCard(t, grid.cell));
        android.view.View first = firstCard;   // at once; not when coming back to this list (the focus returns to the card it left)
        if (App.tv && first != null && !skipFocus && !first.requestFocus()) col.post(first::requestFocus);
    }
}
