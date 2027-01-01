package me.champdev.weblock;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The system's dialog with a Back arrow in front of its title, so that closing it never takes a tap outside. */
class Popup extends AlertDialog.Builder {
    private CharSequence title;

    Popup(Context c) { super(c); }

    @Override public AlertDialog.Builder setTitle(CharSequence t) { title = t; return super.setTitle(t); }

    @Override public AlertDialog.Builder setTitle(int id) { return setTitle(getContext().getText(id)); }

    @Override public AlertDialog create() {   // show() comes through here too
        Context c = getContext();
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Home.dp(c, 12);
        head.setPadding(pad, pad, Home.dp(c, 20), Home.dp(c, 4));
        ImageView back = back(c);
        head.addView(back);
        TextView name = new TextView(c);
        name.setText(title);
        name.setTextSize(20);
        name.setTextColor(Home.TEXT);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        name.setPadding(Home.dp(c, 8), 0, 0, 0);
        head.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        setCustomTitle(head);
        AlertDialog d = super.create();
        back.setOnClickListener(v -> d.cancel());   // the same as the Back key
        return d;
    }

    /** A round Back arrow for the head of any panel. The remote has a Back key of its own: there it is only drawn, and the focus starts in the list. */
    static ImageView back(Context c) {
        ImageView b = new ImageView(c);
        b.setImageResource(R.drawable.ic_back);
        b.setColorFilter(Home.TEXT);
        b.setContentDescription(App.t(R.string.home_back));
        int p = Home.dp(c, 9);
        b.setPadding(p, p, p, p);
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed}, Home.rounded(0x33FFFFFF, Home.dp(c, 21)));
        bg.addState(new int[0], Home.rounded(0x14FFFFFF, Home.dp(c, 21)));
        b.setBackground(bg);
        b.setFocusable(!App.tv);
        b.setLayoutParams(new LinearLayout.LayoutParams(Home.dp(c, 42), Home.dp(c, 42)));
        return b;
    }

    /** A heading with the arrow in front, in a row. */
    static View head(Context c, TextView title, Runnable back) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView b = back(c);
        b.setOnClickListener(v -> back.run());
        row.addView(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = Home.dp(c, 10);
        title.setPadding(0, 0, 0, 0);
        row.addView(title, lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = Home.dp(c, 10);
        row.setLayoutParams(rp);
        return row;
    }
}
