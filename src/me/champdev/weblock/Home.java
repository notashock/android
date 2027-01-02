package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Start screen: Continue watching, then the sources' streaming sites by category, then the user's own sites. */
public class Home extends Activity {
    // One accent, kept for play and progress; everything else is ink, two card tones and two text tones
    static final int BG = 0xFF0B0B0E, CARD = 0xFF17171C, CARD_HI = 0xFF26262D, ACCENT = 0xFFFF3B5C, TEXT = 0xFFF5F5F7, MUTED = 0xFFA1A1AB;
    // Decoded pictures: a sixth of the app's memory (it was a fixed 24 MB, about 17 posters, so scrolling back decoded them all again)
    static final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>((int) Math.min(Runtime.getRuntime().maxMemory() / 6, 64L << 20)) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getAllocationByteCount(); }
    };
    // Pictures load on their own threads (the shared pool is busy with catalogs and WARP), one download per picture however many cards ask
    static final java.util.concurrent.ExecutorService imagePool = java.util.concurrent.Executors.newFixedThreadPool(6);
    static final Map<String, List<java.util.function.Consumer<Bitmap>>> loading = new HashMap<>();
    static final Map<String, Long> failed = new java.util.concurrent.ConcurrentHashMap<>();   // address -> when it failed: not asked again for a while
    static final long IMAGE_DISK_MAX = 200L << 20;

    ScrollView page;
    LinearLayout col;
    static final int GREEN = 0xFF4ADE94, AMBER = 0xFFF5B83D;
    int side, slack, cardW = 220, cardH = 92, gapDp = 14;

    /** TV value on a TV, tighter value on a phone (dp / sp). */
    int u(float tv, float phone) { return dp(App.tv ? tv : phone); }
    float sp(float tv, float phone) { return App.tv ? tv : phone; }
    TextView warpChip;
    View firstCard;
    final Runnable warpChanged = this::updateChips;

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    int dp(float v) {
        return dp(this, v);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (GifView.on()) GifView.prefetch();   // the loading cats (Settings, Loading screen), fetched once
        else App.io.execute(() -> {   // cats off: nothing kept, so the folder goes and this is one look from then on
            java.io.File dir = new java.io.File(getFilesDir(), "gif");
            java.io.File[] old = dir.listFiles();
            if (old != null) { for (java.io.File f : old) f.delete(); dir.delete(); }
        });
        android.view.ViewTreeObserver seen = getWindow().getDecorView().getViewTreeObserver();
        seen.addOnScrollChangedListener(this::checkLazy);
        seen.addOnGlobalLayoutListener(this::checkLazy);
        if (state == null && getClass() == Home.class) App.io.execute(Home::trimImages);
        // The page runs behind the system bars; what is under them is worked out from the insets (withNav)
        getWindow().setStatusBarColor(0);
        getWindow().setNavigationBarColor(0);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        if (!App.tv) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        ScrollView sv = page = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        col = new LinearLayout(this) {
            /** RIGHT at the end of a row stays there: the nearest thing further right sits in another row (the remote jumped up to a chip). */
            @Override public View focusSearch(View focused, int direction) {
                View next = super.focusSearch(focused, direction);
                if (direction != View.FOCUS_RIGHT || next == null || focused == null || !inside(next, this)) return next;
                int[] a = new int[2], b = new int[2];
                focused.getLocationOnScreen(a);
                next.getLocationOnScreen(b);
                return b[1] < a[1] + focused.getHeight() && a[1] < b[1] + next.getHeight() ? next : focused;
            }
        };
        col.setOrientation(LinearLayout.VERTICAL);
        // One margin on every side; rows get a little slack past it so the grown focus ring never clips
        side = u(20, 16);
        slack = u(10, 6);
        cardW = App.tv ? 220 : 156;
        cardH = App.tv ? 92 : 62;
        gapDp = App.tv ? 14 : 10;
        int bar = getResources().getIdentifier("status_bar_height", "dimen", "android");   // a first guess, so the page does not move when the insets come
        if (App.tv) col.setPaddingRelative(dp(RAIL) + side, side, side, side);   // the page starts beside the rail and its rows slide away under it
        else col.setPadding(side, (bar == 0 ? 0 : getResources().getDimensionPixelSize(bar)) + headRoom(), side, dp(NAV_ROOM));
        col.setClipToPadding(false);
        col.setClipChildren(false);   // grown cards and their rings draw past their rows
        sv.addView(col);
        sv.setOnScrollChangeListener((v, x, y, ox, oy) -> { nearEnd(); shade(y); });
        if (App.tv) sv.getViewTreeObserver().addOnGlobalFocusChangeListener((old, now) -> { if (now != null && now != col && inside(now, col)) lastCard = now; });
        if (!App.tv && tabs()) {
            // Pull down at the top of a tab to load it again
            float[] from = {-1};
            sv.setOnTouchListener((v, e) -> {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_MOVE && sv.getScrollY() == 0 && !refreshing) {
                    if (from[0] < 0) from[0] = e.getRawY();
                    col.setTranslationY(Math.max(0, Math.min((e.getRawY() - from[0]) / 3, dp(64))));
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    boolean go = a == android.view.MotionEvent.ACTION_UP && col.getTranslationY() >= dp(48);
                    col.animate().translationY(0).setDuration(150).start();
                    from[0] = -1;
                    if (go) refresh();
                } else from[0] = -1;
                return false;
            });
        }
        if (tabs() && state == null) tab = 0;
        if (getIntent().getBooleanExtra("mature", false)) tab = MATURE;   // the adult home buttons land here (a recreated Home would otherwise start on Home)
        if (state == null && getClass() == Home.class) openLink(getIntent().getData());
        setContentView(withNav(sv));
        Warp.listeners.add(warpChanged);

        // Once per install: an update from a version with built-in sources gets them added (Sources.migrate), then a notice
        if (!App.prefs.contains("sourcesVersion")) Warp.whenSettled(() -> App.io.execute(() -> { if (Sources.migrate()) runOnUiThread(this::build); }));
        // The sources (sites, channels, title links) refresh whenever the app starts and they are older than 12 hours
        // (at most once an hour: a list that cannot be fetched stays old, and every screen built on this one would fetch them all again)
        if ((Sources.stale() || Iptv.stale()) && sourcesDue()) Warp.whenSettled(() -> App.io.execute(() -> {
            boolean sources = Sources.stale() && Sources.refresh(null);
            boolean iptv = Iptv.stale() && Iptv.refresh();
            if (sources || iptv) runOnUiThread(this::build);
        }));
        Warp.whenSettled(() -> App.io.execute(Sources::refreshLinks));
        // Test the channels that were not checked lately (a few at a time, in the background)
        Warp.whenSettled(() -> App.io.execute(Iptv::sweep));
        // A newer release on GitHub shows as a line on Home
        if (Update.due()) App.io.execute(() -> { if (Update.check()) runOnUiThread(this::build); });   // GitHub's API is open: no waiting for WARP
    }

    static long sourcesTried = -3_600_000L;   // when the stale lists were last fetched (uptime), so the next screen does not fetch them again

    static boolean sourcesDue() {
        long t = android.os.SystemClock.uptimeMillis();
        if (t - sourcesTried < 3_600_000L) return false;
        sourcesTried = t;
        return true;
    }

    @Override protected void onResume() {
        super.onResume();
        boolean back = App.tv && (focusKey != null || focusPath != null) && savedTab == tab;   // coming back from a video or a page
        skipFocus = back;
        if (back) {   // the page holds the focus (unseen) while it is redrawn, so it never flashes on the rail's first button
            col.setFocusable(true);
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        build();
        skipFocus = false;
        if (back) restoreFocus(15);
        else if (savedTab == tab && savedScroll > 0) restoreScroll(savedScroll);   // a phone, or a TV whose remote sat on the rail
    }

    // ---- TV: the remote's place is kept. Coming back to a screen puts it on the card it left from, not on the first button ----

    String focusKey;   // the card's own key (a title, channel or site), when it has one
    int[] focusPath;   // where it sat in the page: child numbers from the page down to it
    int savedScroll, savedTab = -1;
    View lastCard;   // TV: the card in the page the remote was on last (it is on the rail when a tab is pressed)
    final java.util.Map<Integer, Object[]> places = new java.util.HashMap<>();   // tab > {focusKey, focusPath, scroll}: where each tab was left

    @Override protected void onPause() {
        super.onPause();
        col.removeCallbacks(heroTick);   // the picture stops changing while another screen is up (onResume draws Home again)
        cancelHold();
        aboutTaps = 0;   // leaving Settings restarts the About tap count
        View f = getCurrentFocus();
        focusKey = null;
        focusPath = null;
        savedScroll = page.getScrollY();
        savedTab = tab;
        if (!App.tv || f == null || !inside(f, col)) return;
        rememberPlace(f);
    }

    /**
     * The page is redrawn (back from another screen, or a tab picked again) and scrolls back to where it was. The redrawn page is
     * measured a moment later and lists arrive later still (a long list's next page loads when the scroll reaches its end), so the
     * place is put back until it has held for 3 looks in a row, for 2.5 seconds at most; a touch ends it.
     */
    void restoreScroll(int y, int at, int tries, int held) {
        if (at != built + touches || tries <= 0) return;
        boolean there = page.getScrollY() == y;
        if (!there) page.scrollTo(0, y);
        if (!there || held < 3) col.postDelayed(() -> restoreScroll(y, at, tries - 1, there ? held + 1 : 0), 100);
    }

    void restoreScroll(int y) {
        restoreScroll(y, built + touches, 25, 0);
    }

    int touches;   // counts presses on the screen: one ends a restoreScroll in progress

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) touches++;   // the user moves the page: nothing late may move it back
        return super.dispatchTouchEvent(e);
    }

    long rightClickAt;   // when a right click last opened something's options: its release is not a click

    // A mouse's right button opens what holding opens. Android hands a right click to the view under the pointer as a
    // context click (onHold sets one up on the cards); a runtime that does not route the button press down to that view
    // (AnantPlay for Windows: it reaches the activity and stops there) gets it here instead: the deepest view under the
    // pointer that has a long press, or the item under it in a list or grid.
    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (super.dispatchGenericMotionEvent(e)) return true;
        if (e.getActionMasked() != android.view.MotionEvent.ACTION_BUTTON_PRESS
            || e.getActionButton() != android.view.MotionEvent.BUTTON_SECONDARY) return false;
        View target = null;
        android.widget.AdapterView<?> list = null;
        View row = null;
        int depth = 0, targetDepth = -1, listDepth = -1;
        for (View v = getWindow().getDecorView(); v != null; depth++) {
            if (v.isEnabled() && (v.isLongClickable() || v.isContextClickable())) { target = v; targetDepth = depth; }
            if (v instanceof android.widget.AdapterView) { list = (android.widget.AdapterView<?>) v; listDepth = depth; row = null; }
            else if (list != null && v.getParent() == list) row = v;
            View next = null;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = g.getChildCount() - 1; i >= 0 && next == null; i--) if (under(g.getChildAt(i), e.getX(), e.getY())) next = g.getChildAt(i);
            }
            v = next;
        }
        if (list != null && row != null && targetDepth <= listDepth && list.getOnItemLongClickListener() != null) {
            int pos = list.getPositionForView(row);
            if (pos < 0) return false;
            rightClickAt = android.os.SystemClock.uptimeMillis();
            return list.getOnItemLongClickListener().onItemLongClick(list, row, pos, list.getItemIdAtPosition(pos));
        }
        if (target == null) return false;
        rightClickAt = android.os.SystemClock.uptimeMillis();
        return target.performLongClick();
    }

    static boolean under(View v, float x, float y) {
        if (v.getVisibility() != View.VISIBLE) return false;
        int[] at = new int[2];
        v.getLocationInWindow(at);
        return x >= at[0] && y >= at[1] && x < at[0] + v.getWidth() && y < at[1] + v.getHeight();
    }

    /** The card the remote is on (its key and its place in the page), with the scroll and the tab, for restoreFocus. */
    void rememberPlace(View f) {
        focusKey = f.getTag() instanceof String ? (String) f.getTag() : null;
        List<Integer> path = new ArrayList<>();
        for (View v = f; v != col; v = (View) v.getParent()) path.add(0, ((android.view.ViewGroup) v.getParent()).indexOfChild(v));
        focusPath = new int[path.size()];
        for (int i = 0; i < focusPath.length; i++) focusPath[i] = path.get(i);
        savedScroll = page.getScrollY();
        savedTab = tab;
    }

    /**
     * build() again with the scroll and the remote where they were: a setting changed, so the page is redrawn but the user stays on the
     * row (a plain build() starts at the top and the remote lands on the first card, so every change meant scrolling back down).
     */
    void rebuild() {
        View f = getCurrentFocus();
        int y = page.getScrollY();
        boolean keep = App.tv && f != null && inside(f, col);
        if (keep) {
            rememberPlace(f);
            col.setFocusable(true);   // the page holds the focus (unseen) while it is redrawn, as in onResume
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        skipFocus = keep;
        build();
        skipFocus = false;
        if (keep) restoreFocus(15);
        else page.post(() -> page.scrollTo(0, y));
    }

    // ---- Infinite scroll: the next page of a long list arrives when the page is scrolled to within a screen of its end ----

    Runnable nextPage;   // loads it; run once, the page that arrives sets the next one
    boolean focusFirst;  // TV: the remote opens on the first poster when its list arrives

    void nearEnd() {
        View content = page.getChildAt(0);
        Runnable r = nextPage;
        if (r == null || content == null || page.getScrollY() + 3 * page.getHeight() < content.getBottom()) return;
        nextPage = null;
        r.run();
    }

    /** TV: when a list arrives, the remote opens on its first card (or the Retry button) unless it already moved into the page. */
    void focusContent(View first) {
        if (firstCard == null) firstCard = first;
        if (!focusFirst) return;
        focusFirst = false;
        if (!inside(getCurrentFocus(), col)) { firstCard.requestFocus(); autoFocus = firstCard; col.setFocusable(false); }
    }

    View autoFocus;   // the card focusContent chose: a row that turns up above it takes the focus while the remote has not moved

    /** Whether `a` is higher on the page than `b` (rows arrive in any order; only one above may take the focus). */
    static boolean above(View a, View b) {
        int[] pa = new int[2], pb = new int[2];
        a.getLocationInWindow(pa);
        b.getLocationInWindow(pb);
        return pa[1] < pb[1];
    }

    static boolean inside(View v, View root) {
        for (android.view.ViewParent p = v == null ? null : v.getParent(); p != null; p = p.getParent()) if (p == root) return true;
        return false;
    }

    /** The card at the remembered place if it is the same card, else the first card with its key, else whatever sits at the place. Rows that fill in late are waited for. */
    void restoreFocus(int tries) {
        if (focusKey == null && focusPath == null) return;
        View at = col;
        for (int i = 0; focusPath != null && at != null && i < focusPath.length; i++)
            at = at instanceof android.view.ViewGroup && focusPath[i] < ((android.view.ViewGroup) at).getChildCount() ? ((android.view.ViewGroup) at).getChildAt(focusPath[i]) : null;
        if (at == col || (at != null && !at.isFocusable())) at = null;
        View pick = at != null && (focusKey == null || focusKey.equals(at.getTag())) ? at : focusKey != null ? keyed(col, focusKey) : null;
        if (pick == null && tries <= 0) pick = at;   // the card is gone (watched to the end, removed): the same spot
        if (pick == null && tries > 0) { col.postDelayed(() -> restoreFocus(tries - 1), 100); return; }
        focusKey = null;
        focusPath = null;
        if (pick == null) pick = firstCard;
        if (pick != null) {
            page.scrollTo(0, savedScroll);
            pick.requestFocus();
        }
        col.setFocusable(false);
    }

    static View keyed(View v, String key) {
        if (v.isFocusable() && key.equals(v.getTag())) return v;
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) {
            View hit = keyed(((android.view.ViewGroup) v).getChildAt(i), key);
            if (hit != null) return hit;
        }
        return null;
    }

    View railView;

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (holdBack(this, e)) return true;
        // TV: Up and Down stay where they are, in the page or in the rail. (Android picks the nearest button anywhere on screen,
        // so Down at the end of a page jumped into the rail.) Left and Right cross between the two.
        int k = e.getKeyCode();
        View f = getCurrentFocus();
        // 18+ for this app open: holding Menu 10 seconds on a tab screen shows the tab, holding again locks it
        // (OK cannot be it: holding OK toggles cursor/focus mode). A short Menu tap here does nothing now
        // (holding OK still opens a card's options); letting go early starts the count over, and the release
        // after a completed hold opens nothing (swallowMenuUp)
        if (k == android.view.KeyEvent.KEYCODE_MENU && swallowMenuUp) { swallowMenuUp = false; return true; }
        if (tabs() && k == android.view.KeyEvent.KEYCODE_MENU) {
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) { if (e.getRepeatCount() == 0) startHold(true); return true; }
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) { cancelHold(); return true; }
        }
        if (App.tv && f != null && (k == android.view.KeyEvent.KEYCODE_DPAD_UP || k == android.view.KeyEvent.KEYCODE_DPAD_DOWN) && !(f instanceof EditText)) {
            android.view.ViewGroup zone = inside(f, page) ? page : railView != null && inside(f, railView) ? (android.view.ViewGroup) railView : null;
            if (zone != null) {
                if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    View n = android.view.FocusFinder.getInstance().findNextFocus(zone, f, k == android.view.KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
                    if (n != null) n.requestFocus();
                    else if (zone == page) page.arrowScroll(k == android.view.KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);   // text past the last card
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public boolean onKeyUp(int k, android.view.KeyEvent e) {
        View f = getCurrentFocus();
        if (k != android.view.KeyEvent.KEYCODE_MENU || f == null) return super.onKeyUp(k, e);
        f.performLongClick();
        return true;
    }

    @Override protected void onDestroy() {
        Warp.listeners.remove(warpChanged);
        super.onDestroy();
    }

    boolean refreshing;

    /** Loads the open tab again: catalog lists from the network, and the site lists (Sports, Home) or the channels (IPTV). */
    void refresh() {
        if (refreshing) return;
        Catalog.expire();
        final int t = tab;
        if (t != 3 && t != 5 && t != 6) {   // poster rows show their placeholders while they load: that is the sign
            build();
            if (t == 0) App.io.execute(() -> Sources.refresh(Sources.SITES));
            return;
        }
        refreshing = true;
        View spin = new Spinner(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(0, dp(8), 0, dp(8));
        col.addView(spin, 0, lp);
        App.io.execute(() -> {
            if (t == 5) Iptv.refresh();
            else if (t == 6) { Iptv.refresh(); Sources.refresh(Sources.SITES); }
            else Sources.refresh(Sources.SITES);
            runOnUiThread(() -> { refreshing = false; if (tab == t) build(); });
        });
    }

    static final int NAV_H = 62, NAV_ROOM = NAV_H + 28;   // dp: the phone's floating tab bar, and the room a page leaves for it
    View headShade;      // phone: darkens the page behind the top bar once it is scrolled
    TextView headTitle;  // phone, a page on top of the tabs: its name, once the page's own heading is scrolled away

    /** The room a phone's page leaves at its top for the bar that floats there (below the status bar). */
    int headRoom() { return dp(tabs() ? 60 : ownBack() ? 8 : 52); }

    /** A page that has the Back button in a row of its own (Search, a channel list): none floats over it. */
    boolean ownBack() { return false; }

    void shade(int y) {
        if (headShade == null) return;
        headShade.setAlpha(Math.min(1f, y / (float) dp(80)));
        if (headTitle != null) headTitle.setAlpha(Math.max(0f, Math.min(1f, (y - dp(90)) / (float) dp(60))));
    }

    /**
     * A screen's content with the navigation floating over it as glass, on every screen: a TV has the rail down the start side (one Left
     * press from any row), a phone the tabs along the bottom, and at its top the app's bar or a Back button. The page itself is as big as
     * the window. A page on top of the tabs (title, search, a list) goes Home on a tab press.
     */
    View withNav(View content) {
        tabViews.clear();
        tabBar = tabBar();
        headShade = null;
        headTitle = null;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        Glass.Backdrop under = new Glass.Backdrop(this);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -1);
        if (App.tv && content != page) cl.setMarginStart(dp(RAIL));
        under.addView(content, cl);
        root.addView(under, new FrameLayout.LayoutParams(-1, -1));
        if (App.tv) {
            Glass.Pane pane = new Glass.Pane(this, under, dp(22));
            pane.addView(rail(), new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(dp(RAIL - 14), -1, Gravity.START);
            rl.setMargins(dp(10), dp(10), dp(10), dp(10));
            root.addView(pane, rl);
            styleTabs();
            return root;
        }
        headShade = new View(this);
        int clear = BG & 0xFFFFFF;
        headShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{clear | 0xFF000000, clear | 0xFC000000, clear | 0xFA000000, clear | 0xF0000000, clear}));
        headShade.setAlpha(0f);
        root.addView(headShade, new FrameLayout.LayoutParams(-1, dp(100)));
        LinearLayout head = tabs() ? topBar() : ownBack() ? null : backBar(under);
        if (head != null) root.addView(head, new FrameLayout.LayoutParams(-1, -2));
        View foot = new View(this);   // the page fades out behind the system's own buttons
        foot.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{clear, clear | 0xD9000000}));
        FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(-1, dp(40), Gravity.BOTTOM);
        root.addView(foot, fl);
        Glass.Pane pane = new Glass.Pane(this, under, dp(NAV_H / 2f));
        pane.addView(tabBar, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-1, dp(NAV_H), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        nl.width = Math.min(getResources().getDisplayMetrics().widthPixels - dp(24), dp(460));
        nl.bottomMargin = dp(12);
        root.addView(pane, nl);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int t = in.getSystemWindowInsetTop(), b = in.getSystemWindowInsetBottom();
            boolean typing = b > dp(150);   // the keyboard: the tabs make room, the page ends above it
            v.setPadding(in.getSystemWindowInsetLeft(), 0, in.getSystemWindowInsetRight(), 0);
            pane.setVisibility(typing ? View.GONE : View.VISIBLE);
            nl.width = Math.min(getResources().getDisplayMetrics().widthPixels - dp(24), dp(460));
            nl.bottomMargin = b == 0 ? dp(12) : typing ? 0 : b + dp(4);
            pane.setLayoutParams(nl);
            fl.height = b + dp(40);
            foot.setLayoutParams(fl);
            if (head != null) head.setPadding(head.getPaddingLeft(), t + dp(4), head.getPaddingRight(), 0);
            android.view.ViewGroup.LayoutParams sl = headShade.getLayoutParams();
            sl.height = t + dp(68);
            headShade.setLayoutParams(sl);
            room(content, t + headRoom(), typing ? b + dp(12) : b + dp(NAV_ROOM));
            return in.consumeSystemWindowInsets();
        });
        styleTabs();
        return root;
    }

    /** Phone: the page keeps clear of what floats over it, `top` and `bottom` pixels; it can still be scrolled under both. */
    void room(View content, int top, int bottom) {
        if (content != page || col.getPaddingTop() == top && col.getPaddingBottom() == bottom) return;
        boolean moved = col.getPaddingTop() != top;
        col.setPadding(side, top, side, bottom);
        if (moved && col.getChildCount() > 0) col.post(this::rebuild);   // the wide picture at the top is measured with it
    }

    /** Phone: Back in a small pane of glass over a title or a list, and the page's name beside it once the page is scrolled. */
    LinearLayout backBar(Glass.Backdrop under) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(4), dp(16), 0);
        bar.setClipToPadding(false);
        Glass.Pane pane = new Glass.Pane(this, under, dp(22));
        pane.addView(backButton(), new FrameLayout.LayoutParams(dp(44), dp(44)));
        bar.addView(pane, new LinearLayout.LayoutParams(dp(44), dp(44)));
        headTitle = text(pageName(), 17, TEXT, true);
        headTitle.setSingleLine();
        headTitle.setEllipsize(TextUtils.TruncateAt.END);
        headTitle.setPadding(dp(12), 0, 0, 0);
        headTitle.setAlpha(0f);
        bar.addView(headTitle, new LinearLayout.LayoutParams(0, -2, 1));
        return bar;
    }

    /** A page's name for the bar above it, "" when it has none to say. */
    String pageName() { return ""; }

    ImageView backButton() {
        ImageView b = iconButton(R.drawable.ic_back, App.t(R.string.home_back), v -> onBackPressed());
        b.setColorFilter(TEXT);
        return b;
    }

    /** Draws the selected tab. Subclasses (search, category, title) replace this whole method. */
    void build() {
        col.removeAllViews();
        firstCard = null;
        nextPage = null;
        stepCards = 0;
        focusFirst = false;
        col.removeCallbacks(heroTick);
        cancelHold();
        swallowMenuUp = false;
        heroBox = null;
        heroImg = heroPending = null;
        heroAt = heroMisses = 0;
        heroFilms.clear();
        heroShows.clear();
        heroItems.clear();
        built++;
        cardW = App.tv ? 220 : 156;   // a site grid on another tab resizes the shared card width
        cardH = App.tv ? 92 : 62;
        if (tab == MATURE && !Iptv.adultShown()) tab = 0;   // locked: an adult site's home button or a lock lands on Home, never on 18+
        styleTabs();
        switch (tab) {
            case 0: buildHome(); sourcesNotice(); break;
            case 1: catalogTab("movie", Cats.MOVIES, ""); break;
            case 2: catalogTab("series", Cats.TV, ""); break;
            case 3: sportsTab(); break;
            case 4: catalogTab("series", Cats.ANIME, Catalog.POPULAR_ANIME); break;
            case 5: iptvTab(); break;
            case 6: matureTab(); break;
            default: settingsTab();
        }
        View first = firstCard;
        // at once (a wait showed the focus on the rail for a moment), and again after layout in case it could not take it yet
        if (App.tv && first != null && !skipFocus) {
            if (!first.requestFocus()) col.post(first::requestFocus);
            col.setFocusable(false);   // it only held the focus while the page was empty (selectTab)
        }
    }

    void buildHome() {
        heroBox = new FrameLayout(this);   // filled by the first poster row that has titles
        heroBox.setVisibility(View.GONE);
        col.addView(heroBox);
        if (!Update.available().isEmpty()) col.addView(updateLine(Update.available()));

        // sports on right now come first, the biggest 15 (all of them are on the Sports tab)
        long now = System.currentTimeMillis() / 1000;
        List<Events.Event> live = eventsNow(now, null);
        eventRow(App.t(R.string.home_live_now), Events.top(live, 15), now);

        // Matches and channels are not Continue watching (entries kept from before they were left out): a live site, or one a match links to
        java.util.Set<String> matchHosts = new java.util.HashSet<>();
        for (Events.Event e : live) for (String[] l : e.links) matchHosts.add(Sites.hostOf(l[1]));
        List<History.Entry> history = History.list();
        // a host a match links to counts only when it is no general streaming site (its films stay)
        history.removeIf(e -> e.siteUrl != null && (Sites.live(e.siteUrl) || Sites.adultSite(e.siteUrl) || matchHosts.contains(Sites.hostOf(e.siteUrl)) && !Sites.general(e.siteUrl)));   // 18+ sites: never on Home
        if (!history.isEmpty()) {
            col.addView(heading(App.t(R.string.home_continue_watching)));
            LinearLayout row = row();
            for (History.Entry e : history) row.addView(historyCard(e));
            // older cards (no catalog title kept): looked up quietly, a few a run, so a press opens their page at once
            for (History.Entry e : history) if (e.id.isEmpty() && looked.size() < 4 && looked.add(e.title)) catalogTitle(e, false);
        }

        List<Sites.Site> favs = Sites.favorites();
        if (!favs.isEmpty()) {   // only once something is marked (Add a site is also in Settings, Sites)
            LinearLayout favHead = new LinearLayout(this);
            favHead.setGravity(Gravity.BOTTOM);
            favHead.addView(heading(App.t(R.string.home_favorites_heart)), new LinearLayout.LayoutParams(0, -2, 1));
            favHead.addView(iconButton(R.drawable.ic_delete, App.t(R.string.home_clear_all_favorites), v -> confirmClearFavorites(favs.size())));
            col.addView(favHead);
            LinearLayout favRow = row();
            favRow.addView(addCard());   // the + first: a new favourite lands at the front, next to it
            for (Sites.Site s : favs) favRow.addView(siteCard(s, false));
        }

        List<Catalog.Title> mine = Catalog.mine();
        if (!mine.isEmpty()) {
            col.addView(heading(App.t(R.string.home_my_list)));
            posterRow(row(), App.t(R.string.home_my_list), mine);
        }
        String movies = App.t(R.string.home_tab_movies), shows = App.t(R.string.home_tab_tv), anime = App.t(R.string.home_tab_anime);
        if (ForYou.any()) {   // what fits what you watched; a kind you never watch has no row
            String you = App.t(R.string.home_for_you);
            titleRow(movies, you, "movie", ForYou.row("me", ForYou.MOVIE), -1);
            titleRow(shows, you, "series", ForYou.row("me", ForYou.SERIES), -1);
            titleRow(anime, you, "series", ForYou.row("me", ForYou.ANIME), -1);
            History.Entry b = ForYou.because();
            if (b != null) titleRow(App.t(R.string.home_because), b.title, b.type.equals("series") ? "series" : "movie", ForYou.row("because", b.id, b.anime ? ForYou.ANIME : b.type), -1);
        }
        languageSection(movies, shows, anime);
        // The viewer's own country first (its languages' most popular titles), then the world's
        String region = App.region();
        loadHero();
        if (Catalog.languages(region).length > 0) {
            String country = new java.util.Locale("", region).getDisplayCountry();
            titleRow(movies, country, "movie", "local=" + region, 1);
            titleRow(shows, country, "series", "local=" + region, 2);
        }
        // The viewer's own AIOMetadata setup: the catalogs it shows on home, in its order
        for (String[] c : Aio.rows())
            titleRow(c[2], c[0].equals("movie") ? movies : c[0].equals("series") ? shows : c[0].startsWith("anime") ? anime : "", c[0].equals("movie") ? "movie" : "series", Aio.ROW + c[0] + "/" + c[1], -1);
        // The rows below the first screen are added a frame later, so Home shows up at once
        final int id = built;
        col.post(() -> { if (id == built && tab == 0) lowerHome(movies, shows, anime); });
    }

    /** Films, series and anime in the language picked on the line above them; only the rows are drawn again when another one is picked. */
    void languageSection(String movies, String shows, String anime) {
        List<String> all = ForYou.languages(true);
        String kept = App.prefs.getString("homeLang", "");
        final String[] now = {all.contains(kept) ? kept : all.get(0)};
        col.addView(heading(App.t(R.string.home_by_language)));
        LinearLayout holder = new LinearLayout(this), rows = new LinearLayout(this);
        for (LinearLayout box : new LinearLayout[]{holder, rows}) {
            box.setOrientation(LinearLayout.VERTICAL);
            box.setClipChildren(false);
            box.setClipToPadding(false);
            col.addView(box);
        }
        LinearLayout line = filterLine(holder), chips = (LinearLayout) line.getTag();
        List<String> quick = new ArrayList<>(all.subList(0, Math.min(12, all.size())));
        if (!quick.contains(now[0])) quick.add(1, now[0]);
        Runnable[] draw = new Runnable[1];
        java.util.function.Consumer<String> pick = l -> {
            now[0] = l;
            App.prefs.edit().putString("homeLang", l).apply();
            draw[0].run();
        };
        line.addView(facet(App.t(R.string.filter_language), R.drawable.ic_grid, false, v -> pickFrom(App.t(R.string.filter_language), all, null, all.indexOf(now[0]), i -> {
            String l = all.get(i);
            if (!quick.contains(l)) {   // from further down the list: a chip of its own, after the first
                quick.add(1, l);
                chips.addView(languageChip(l, pick), 1);
            }
            pick.accept(l);
        })), 0);
        for (String l : quick) chips.addView(languageChip(l, pick));
        draw[0] = () -> {
            for (int i = 0; i < chips.getChildCount(); i++) {
                TextView c = (TextView) chips.getChildAt(i);
                dress(c, quick.get(i).equals(now[0]));
                if (quick.get(i).equals(now[0]) && i > 0) inView(c);
            }
            rows.removeAllViews();
            String l = now[0];
            titleRow(rows, movies, l, "movie", ForYou.row("in", l, ForYou.MOVIE), -1);
            titleRow(rows, shows, l, "series", ForYou.row("in", l, ForYou.SERIES), -1);
            titleRow(rows, anime, l.equals("Japanese") ? l : App.t(R.string.home_dub, l), "series", ForYou.row("in", l, ForYou.ANIME), -1);
        };
        draw[0].run();
    }

    TextView languageChip(String language, java.util.function.Consumer<String> pick) {
        TextView c = chip(v -> pick.accept(language));
        c.setText(language);
        return c;
    }

    void lowerHome(String movies, String shows, String anime) {
        // Each kind: what just came out, then what everyone watches (anime: Kitsu's trending)
        String fresh = App.t(R.string.home_new), popular = App.t(R.string.home_popular);
        platformRow("movie");
        brandRow(App.t(R.string.home_studios), "studios", null);
        titleRow(movies, fresh, "movie", "genre=" + Catalog.NEW, 1);
        titleRow(movies, popular, "movie", "", 1);
        titleRow(shows, fresh, "series", "genre=" + Catalog.NEW, 2);
        titleRow(shows, popular, "series", "", 2);
        String kids = App.t(R.string.home_kids);   // the brands children know, then family titles (More opens the tab on its Family chip)
        brandRow(kids, null, KIDS);
        titleRow(kids, movies, "movie", "genre=Family", 1);
        titleRow(kids, shows, "series", "genre=Family", 2);
        titleRow(anime, fresh, "series", Catalog.NEW_ANIME, 4);
        titleRow(anime, popular, "series", Catalog.TRENDING_ANIME, 4);

        sourcesNote(Sources.SITES);
        List<Sites.Site> more = Sites.load().get(Cats.MORE);
        if (more != null) {
            col.addView(heading(App.t(R.string.home_more)));
            siteRow(Cats.MORE, more);
        }

        Map<String, List<Sites.Site>> langs = Sites.languages();
        if (!langs.isEmpty()) {
            col.addView(heading(App.t(R.string.home_other_languages)));
            LinearLayout row = row();
            for (Map.Entry<String, List<Sites.Site>> l : langs.entrySet()) row.addView(languageCard(l.getKey(), l.getValue().size()));
        }
    }

    FrameLayout heroBox;

    // ---- Home's opening picture: the top 5 films and series, one after the other every 20 seconds ----

    static final long HERO_MS = 20000;
    final List<Catalog.Title> heroFilms = new ArrayList<>(), heroShows = new ArrayList<>(), heroItems = new ArrayList<>();
    int heroAt, heroPicW, heroMisses;
    ImageView heroImg, heroPending;
    LinearLayout heroInfo, heroDots;
    TextView heroName, heroLine, heroAbout;
    TextView heroPlay;
    ImageView heroMine;
    final Runnable heroTick = new Runnable() {
        @Override public void run() {
            if (heroItems.size() > 1 && heroBox != null && heroBox.getVisibility() == View.VISIBLE) showHero((heroAt + 1) % heroItems.size());
            col.postDelayed(this, HERO_MS);
        }
    };

    /** The picture's titles are the world's most popular films and series (not the viewer's country's): from disk at once, else when the catalog answers. */
    void loadHero() {
        final int id = built;
        // Its room is there from the start, with the words as soon as a list is here and the picture when it has come: the page never jumps
        buildHero();
        heroInfo.setVisibility(View.INVISIBLE);
        heroBox.setVisibility(View.VISIBLE);
        for (String type : new String[]{"movie", "series"}) {
            boolean film = type.equals("movie");
            List<Catalog.Title> hit = Catalog.cached(type, "");
            if (hit != null && !hit.isEmpty()) { addHero(hit, film); continue; }
            App.io.execute(() -> {
                List<Catalog.Title> list = Catalog.list(type, "");
                runOnUiThread(() -> {
                    if (id != built) return;
                    if (list != null) addHero(list, film);
                    else if (++heroMisses == 2) heroBox.setVisibility(View.GONE);   // no catalog, no picture: the rows say so
                });
            });
        }
    }

    /**
     * The top films and the top series feed the picture, taken in turns, five in all. It opens on the first one
     * at once; the rest join the rotation as their rows arrive.
     */
    void addHero(List<Catalog.Title> list, boolean film) {
        if (heroBox == null) return;
        List<Catalog.Title> into = film ? heroFilms : heroShows;
        for (Catalog.Title t : list) {
            if (into.size() >= 5) break;
            if (!Catalog.backdrop(t).isEmpty() && !into.contains(t)) into.add(t);
        }
        heroItems.clear();
        for (int i = 0; heroItems.size() < 5 && (i < heroFilms.size() || i < heroShows.size()); i++) {
            if (i < heroFilms.size() && heroItems.size() < 5) heroItems.add(heroFilms.get(i));
            if (i < heroShows.size() && heroItems.size() < 5) heroItems.add(heroShows.get(i));
        }
        if (heroItems.isEmpty()) return;
        if (heroInfo.getVisibility() != View.VISIBLE) {
            words(heroItems.get(0));
            heroInfo.setVisibility(View.VISIBLE);
            showHero(0);
            col.removeCallbacks(heroTick);
            col.postDelayed(heroTick, HERO_MS);
        } else {
            drawDots();
        }
    }

    /** The frame of the picture: band, fades, the words, the play button and the dots. What is in them is showHero's. */
    void buildHero() {
        FrameLayout box = heroBox;
        // a tall phone gives it the top of the screen, bars included; one on its side, a tablet and a TV a band
        boolean tallScreen = !App.tv && getResources().getDisplayMetrics().heightPixels > getResources().getDisplayMetrics().widthPixels;
        int heroH = App.tv ? dp(250) : col.getPaddingTop() + dp(tallScreen ? 300 : 170);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, heroH);
        bleed(lp);   // edge to edge, under the bars
        box.setLayoutParams(lp);
        // A wide screen is much wider than the picture (16:9): filling the band cropped most of it away. There the picture keeps its own
        // shape on the right, the words sit on the page's colour on the left and the picture's left edge melts into it.
        boolean wide = getResources().getDisplayMetrics().widthPixels > heroH * 2.4f;
        heroPicW = wide ? heroH * 16 / 9 : -1;
        int clear = BG & 0xFFFFFF;
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{clear | 0x66000000, clear | 0x1A000000, clear | 0xB3000000, BG}));
        box.addView(fade, new FrameLayout.LayoutParams(-1, -1));   // the pictures go under this, as they come
        if (wide || App.tv) {   // the words sit on a darker left side (wide: over the picture's faded edge)
            View left = new View(this);
            left.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, wide ? new int[]{BG, clear | 0x59000000, clear} : new int[]{clear | 0xD9000000, clear | 0x59000000, clear}));
            box.addView(left, wide ? new FrameLayout.LayoutParams(heroPicW, -1, Gravity.END) : new FrameLayout.LayoutParams(-1, -1));
        }
        heroInfo = new LinearLayout(this);
        heroInfo.setOrientation(LinearLayout.VERTICAL);
        heroInfo.setPaddingRelative(col.getPaddingStart(), 0, side, u(10, 12));
        heroInfo.setClipToPadding(false);   // the play button grows and draws its ring when focused: not cut off at the padding or the edge
        heroInfo.setClipChildren(false);
        box.setClipChildren(false);
        heroName = text("", sp(32, 30), Color.WHITE, true);
        heroName.setLetterSpacing(-0.01f);
        heroName.setMaxLines(2);
        heroName.setEllipsize(TextUtils.TruncateAt.END);
        heroName.setShadowLayer(dp(6), 0, dp(1), 0x99000000);
        heroInfo.addView(heroName);
        heroLine = text("", sp(15, 14), 0xFFD6D6DC, false);
        heroLine.setSingleLine();
        heroLine.setEllipsize(TextUtils.TruncateAt.END);
        heroLine.setPadding(0, dp(4), 0, 0);
        heroInfo.addView(heroLine);
        if (App.tv) {
            heroAbout = text("", 15, 0xFFD6D6DC, false);
            heroAbout.setMaxLines(2);
            heroAbout.setEllipsize(TextUtils.TruncateAt.END);
            heroAbout.setMaxWidth(dp(520));
            heroAbout.setPadding(0, dp(6), 0, 0);
            heroInfo.addView(heroAbout, new LinearLayout.LayoutParams(-2, -2));
        }
        LinearLayout acts = new LinearLayout(this);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        acts.setPadding(0, u(12, 14), 0, 0);
        acts.setClipChildren(false);
        acts.setClipToPadding(false);
        heroPlay = chip(v -> openTitle(heroItems.get(heroAt)));
        heroPlay.setText(App.t(R.string.home_watch));
        heroPlay.setTextColor(BG);
        icon(heroPlay, R.drawable.ic_pb_play);
        heroPlay.setCompoundDrawablePadding(dp(4));
        heroPlay.setPadding(dp(16), 0, dp(22), 0);
        heroPlay.setBackground(rounded(TEXT, dp(23)));
        focusable(heroPlay, dp(23));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, u(42, 46));
        pl.setMarginEnd(dp(10));
        acts.addView(heroPlay, pl);
        heroMine = iconButton(R.drawable.ic_add, App.t(R.string.title_add_list), v -> {
            Catalog.Title t = heroItems.get(heroAt);
            toast(App.t(Catalog.toggleMine(t) ? R.string.home_added_mylist : R.string.home_removed_mylist));
            mineState(t);
        });
        heroMine.setBackground(rounded(0x2EFFFFFF, dp(23)));
        heroMine.setPadding(dp(11), dp(11), dp(11), dp(11));
        acts.addView(heroMine, new LinearLayout.LayoutParams(u(42, 46), u(42, 46)));
        heroInfo.addView(acts);
        box.addView(heroInfo, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        box.setOnClickListener(v -> openTitle(heroItems.get(heroAt)));
        box.setFocusable(false);   // the remote and a keyboard use the button
        if (!App.tv) swipes(box);
        heroDots = new LinearLayout(this);   // which of the five this is
        heroDots.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        dl.setMargins(side, 0, side, u(28, 32));
        box.addView(heroDots, dl);
    }

    /** Edge to edge at the top of the page, under the bars and a TV's rail. */
    void bleed(LinearLayout.LayoutParams lp) {
        lp.setMargins(0, -col.getPaddingTop(), 0, 0);
        lp.setMarginStart(-col.getPaddingStart());
        lp.setMarginEnd(-col.getPaddingEnd());
    }

    void mineState(Catalog.Title t) {
        boolean mine = Catalog.isMine(t.id);
        heroMine.setImageResource(mine ? R.drawable.ic_p_check : R.drawable.ic_add);
        heroMine.setColorFilter(Color.WHITE);
        heroMine.setContentDescription(bare(App.t(mine ? R.string.title_in_list : R.string.title_add_list)));
    }

    /** A swipe across the picture goes to the next title or the one before; a tap still opens it. */
    void swipes(View box) {
        float[] from = new float[2];
        box.setOnTouchListener((v, e) -> {
            float dx = e.getX() - from[0], dy = e.getY() - from[1];
            boolean across = Math.abs(dx) > dp(24) && Math.abs(dx) > 1.5f * Math.abs(dy);
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: from[0] = e.getX(); from[1] = e.getY(); break;
                case android.view.MotionEvent.ACTION_MOVE: if (across) v.getParent().requestDisallowInterceptTouchEvent(true); break;
                case android.view.MotionEvent.ACTION_UP:
                    if (!across || heroItems.size() < 2) break;
                    v.setPressed(false);
                    int n = heroItems.size(), step = dx < 0 == (v.getLayoutDirection() == View.LAYOUT_DIRECTION_LTR) ? 1 : n - 1;
                    showHero((heroAt + step) % n);
                    col.removeCallbacks(heroTick);
                    col.postDelayed(heroTick, HERO_MS);
                    return true;
                default:
            }
            return false;
        });
    }

    void drawDots() {
        if (heroDots == null) return;
        heroDots.removeAllViews();
        if (heroItems.size() < 2) return;
        for (int i = 0; i < heroItems.size(); i++) {
            View d = new View(this);
            d.setBackground(rounded(i == heroAt ? Color.WHITE : 0x59FFFFFF, dp(3)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(i == heroAt ? 16 : 6), dp(6));
            p.leftMargin = dp(5);
            heroDots.addView(d, p);
        }
    }

    /** The picture and words of heroItems[i]: the new picture fades in over the old one once it is here, and the words change with it. */
    void showHero(int i) {
        Catalog.Title t = heroItems.get(i);
        String art = Catalog.backdrop(t);
        if (art.isEmpty()) return;
        FrameLayout box = heroBox;
        ImageView old = heroImg, next = new ImageView(this);
        next.setScaleType(ImageView.ScaleType.CENTER_CROP);
        next.setCropToPadding(true);   // the box lets its children draw past it (the play button's ring): the cropped picture must not, or it covers the row below
        if (heroPending != null) box.removeView(heroPending);   // a picture that never came: it is not waited for any more
        if (old != null) next.setAlpha(0f);
        else box.setBackgroundColor(CARD);
        heroPending = next;
        box.addView(next, old == null ? 0 : box.indexOfChild(old) + 1, new FrameLayout.LayoutParams(heroPicW, box.getLayoutParams().height - dp(2), Gravity.END | Gravity.TOP));   // just short of the fade over it: no bright line under it
        // the words change with the picture, once it is here (from memory at once)
        View arrived = new View(this) {
            @Override public void setVisibility(int v) {
                if (heroPending != next) return;
                heroPending = null;
                heroImg = next;
                heroAt = i;
                if (old == null) { box.setBackgroundColor(BG); drawDots(); return; }
                next.animate().alpha(1f).setDuration(600).withEndAction(() -> box.removeView(old)).start();
                heroInfo.animate().alpha(0f).setDuration(220).withEndAction(() -> { words(t); heroInfo.animate().alpha(1f).setDuration(380).start(); }).start();
            }
        };
        // loaded at once, not when "near the screen"
        String key = art + "@1280";
        next.setTag(key);
        Bitmap hit = images.get(key);
        if (hit != null) show(next, hit, arrived); else startLoad(next, art, arrived, 1280, key);
    }

    /** The words of one title in the picture's frame. */
    void words(Catalog.Title t) {
        heroName.setText(t.name);
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty()) meta.add(t.year);
        if (!t.rating.isEmpty()) meta.add("\u2605 " + t.rating);
        if (!t.genres.isEmpty()) meta.add(t.genres);
        heroLine.setText(TextUtils.join("  \u00B7  ", meta));
        if (heroAbout != null) {
            heroAbout.setText(t.overview);
            heroAbout.setVisibility(t.overview.isEmpty() ? View.GONE : View.VISIBLE);
        }
        heroPlay.setContentDescription(App.t(R.string.home_watch) + ": " + t.name);
        mineState(t);
        drawDots();
    }

    void openTitle(Catalog.Title t) {
        startActivity(new Intent(this, TitleActivity.class).putExtra("id", t.id).putExtra("type", t.type).putExtra("name", t.name).putExtra("year", t.year)
            .putExtra("poster", t.poster).putExtra("anime", t.anime).putExtra("tmdb", t.tmdb));
    }

    /** One row of site cards. Picks come first; a long category shows its first batch and an "All" card for the rest. */
    void siteRow(String category, List<Sites.Site> sites) {
        LinearLayout row = row();
        boolean more = sites.size() > Sites.ROW_MAX + 2;
        for (Sites.Site s : more ? sites.subList(0, Sites.ROW_MAX) : sites) row.addView(siteCard(s, true));
        if (more) row.addView(allCard(category, sites.size()));
    }

    void confirmClearFavorites(int n) {
        confirm(App.t(R.string.home_clear_favorites_title), App.t(n == 1 ? R.string.home_clear_favorites_msg_one : R.string.home_clear_favorites_msg_many, n),
            App.t(R.string.home_clear_all), () -> { Sites.clearFavorites(); build(); toast(App.t(R.string.home_favorites_cleared)); });
    }

    // ---- voice input: the device's own speech recognizer (Google TV voice on a TV, the Google app on a phone) ----

    static final int REQ_VOICE = 77;
    java.util.function.Consumer<String> voiceDone;

    void listen(java.util.function.Consumer<String> then) {
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, App.t(R.string.home_voice_prompt))
            .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        voiceDone = then;
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (android.content.ActivityNotFoundException e) {
            toast(App.t(R.string.home_no_voice));
        }
    }

    static final int REQ_ANILIST = 78, REQ_MAL = 79;

    /** AniList / MyAnimeList: their own sign-in page in a small browser; what it ends on comes back to onActivityResult. */
    void signIn(String url, String redirect, int req) {
        startActivityForResult(new Intent(this, AuthActivity.class).putExtra("url", url).putExtra("redirect", redirect), req);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_ANILIST || req == REQ_MAL) {
            android.net.Uri back = res == RESULT_OK && data != null ? data.getData() : null;
            if (back == null) return;   // closed with Back
            App.io.execute(() -> {
                boolean ok = req == REQ_ANILIST ? AniList.accept(back) : Mal.accept(back);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    toast(App.t(ok ? (req == REQ_ANILIST ? R.string.anilist_connected : R.string.mal_connected) : R.string.tracker_signin_failed));
                    if (ok) rebuild();
                });
            });
            return;
        }
        if (req != REQ_VOICE || res != RESULT_OK || data == null || voiceDone == null) return;
        java.util.ArrayList<String> said = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) voiceDone.accept(said.get(0));
    }

    /** A mic-only chip next to Search. */
    TextView voiceChip(View.OnClickListener click) {
        TextView t = chip(click);
        iconize(t, R.drawable.ic_mic, TEXT);
        t.setCompoundDrawablePadding(0);
        t.setContentDescription(App.t(R.string.home_voice_search));
        return t;
    }

    void confirm(String title, String message, String yes, Runnable then) {
        Subs.ask(this, title, new int[]{R.drawable.ic_info}, new String[]{message}, R.drawable.ic_p_check, yes, then);
    }

    /** The words without the symbol some translations put in front of them ("▶  Watch on X", "+  My list"): the icon says it. */
    static String bare(String s) {
        return s.replaceFirst("^[\\u25B6\\u2713+]\\s*", "");
    }

    /** An icon before a chip's text, in the text's colour. */
    void icon(TextView t, int icon) {
        android.graphics.drawable.Drawable d = getDrawable(icon).mutate();
        d.setTint(t.getCurrentTextColor());
        d.setBounds(0, 0, dp(18), dp(18));
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(dp(8));
        t.setGravity(Gravity.CENTER_VERTICAL);
    }

    // ---- tabs ----

    static final int[] TABS = {R.string.home_tab_home, R.string.home_tab_movies, R.string.home_tab_tv, R.string.home_tab_sports, R.string.home_tab_anime,
        R.string.home_tab_iptv, R.string.home_tab_mature, R.string.home_tab_settings};
    static final int SETTINGS = 7;
    static final int MATURE = 6;   // the 18+ tab: not drawn while locked (About taps or a Menu hold shows it)
    final List<TextView> tabViews = new ArrayList<>();
    static final int[] TAB_ICONS = {R.drawable.ic_home, R.drawable.ic_movie, R.drawable.ic_tv, R.drawable.ic_trophy, R.drawable.ic_sparkle, R.drawable.ic_live, 0, R.drawable.ic_settings};   // MATURE has no icon: the emoji in its label shows instead
    static int tab;
    static final Map<Integer, String> genres = new HashMap<>();
    static String focusGenre;
    LinearLayout tabBar;
    ImageView gear;
    int built;
    boolean skipFocus;

    /** Search, category and title screens are pages on top of the tabs and have no tab bar. */
    boolean tabs() { return true; }

    /** Posters say Movie, TV Series or Anime (Search, where the kinds are mixed). */
    boolean kindBadges() { return false; }

    LinearLayout tabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        if (App.tv) bar.setOrientation(LinearLayout.VERTICAL);
        else bar.setPadding(dp(5), dp(5), dp(5), dp(5));
        for (int i = 0; i < SETTINGS; i++) {   // Settings is the gear (top bar on a phone, foot of the rail on a TV)
            if (i == MATURE && !Iptv.adultShown()) continue;   // hidden until About taps or a Menu hold shows it
            final int n = i;
            boolean mature = i == MATURE;
            TextView t = text(mature ? "\uD83D\uDD1E" : App.t(TABS[i]), mature ? 20 : 11, MUTED, true);   // 🔞 only for the 18+ tab, no icon drawable, no text label: about one icon tall
            t.setContentDescription(mature ? App.t(TABS[i]) : t.getText());
            tabViews.add(t);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(0, dp(App.tv ? 4 : 7), 0, dp(App.tv ? 3 : 5));
            // TV: weighted slots spread the tabs evenly over the rail's height (content centred in each);
            // phone: weighted across, as before
            LinearLayout.LayoutParams lp = App.tv ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(0, -1, 1);
            t.setLayoutParams(lp);
            // One line: a long name ("Configuración") gets a smaller font instead of wrapping
            if (i != MATURE) t.addOnLayoutChangeListener((v, l, top, r, b, ol, ot, or, ob) -> {
                float room = r - l - dp(6);   // clear of the neighbours
                if (room > 0 && t.getPaint().measureText(t.getText().toString()) > room && t.getTextSize() > dp(8))
                    t.post(() -> t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, t.getTextSize() * room / t.getPaint().measureText(t.getText().toString())));
            });
            t.setBackground(rounded(0, dp(App.tv ? 14 : 26)));
            focusable(t, dp(App.tv ? 14 : 26));
            if (App.tv) t.setForeground(null);   // the focus ring is in the background (styleTabs): the shared one does not draw on these
            t.setOnClickListener(v -> selectTab(n));
            bar.addView(t);
        }
        return bar;
    }

    static final int RAIL = 86;   // dp: the floating rail and the gap around it

    /** The app's name, written like the project banner: Let's in white, Play in the accent red. */
    TextView brand(float size) {
        TextView name = text("", size, TEXT, true);
        android.text.SpannableString s = new android.text.SpannableString("Let's Play");
        s.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 6, 10, 0);
        name.setText(s);
        name.setSingleLine();
        return name;
    }

    /** TV: logo, Search, the tabs, and at the foot WARP's state and Settings, down the left edge of every tab. */
    View rail() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.CENTER_HORIZONTAL);
        r.setPadding(dp(5), dp(10), dp(5), dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(34), dp(34));
        ll.bottomMargin = dp(8);
        r.addView(logo, ll);
        holdable(logo);
        logo.setContentDescription("Let's Play");
        ImageView search = iconButton(R.drawable.ic_search, App.t(R.string.home_search), v -> startActivity(new Intent(this, SearchActivity.class)));
        search.setColorFilter(TEXT);
        search.setBackground(rounded(0x1FFFFFFF, dp(22)));
        ((LinearLayout.LayoutParams) search.getLayoutParams()).setMargins(0, 0, 0, dp(2));
        r.addView(search);
        r.addView(tabBar, new LinearLayout.LayoutParams(-1, 0, 1));   // the tabs spread evenly over the rail's height, in weighted slots
        warpChip = chip(v -> toggleWarp());
        warpChip.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        r.addView(warpChip);
        updateChips();
        gear = iconButton(R.drawable.ic_settings, App.t(R.string.home_tab_settings), v -> selectTab(SETTINGS));
        ((LinearLayout.LayoutParams) gear.getLayoutParams()).setMargins(0, dp(6), 0, 0);
        r.addView(gear);
        // No ScrollView around the rail: weights inside one do not spread (the first tab takes all the spare
        // height, leaving a gap under Search and a crowd at the foot). The rail is screen height, tabs share it
        railView = r;
        return r;
    }

    /** On at once; off only after a yes (one stray press on the shield would show sites the real address). */
    void toggleWarp() {
        if (Warp.state != Warp.State.ON && Warp.state != Warp.State.CONNECTING) {
            App.prefs.edit().putBoolean("warp", true).apply();
            Warp.start();
        } else confirm(App.t(R.string.home_warp_off_title), App.t(R.string.home_warp_off_msg), App.t(R.string.home_turn_off), () -> {
            App.prefs.edit().putBoolean("warp", false).apply();
            Warp.stop();
        });
    }

    /** Every site's cookies (so logins), saved data and cached pages. */
    void clearWebData() {
        android.webkit.CookieManager.getInstance().removeAllCookies(null);
        android.webkit.WebStorage.getInstance().deleteAllData();
        android.webkit.WebView w = new android.webkit.WebView(getApplicationContext());   // the cache is cleared through any WebView
        w.clearCache(true);
        w.destroy();
        toast(App.t(R.string.home_web_cleared));
    }

    /** The open tab is bright; the others stay quiet. */
    void styleTabs() {
        if (tabBar == null) return;
        if (gear != null) {
            gear.setColorFilter(tab == SETTINGS ? TEXT : MUTED);
            gear.setBackground(rounded(tab == SETTINGS ? 0x2EFFFFFF : App.tv ? 0x14FFFFFF : 0, dp(22)));
        }
        for (int i = 0; i < tabViews.size(); i++) {
            TextView t = tabViews.get(i);
            boolean on = i == tab;   // the hidden 18+ tab is the last before Settings: index i is tab i either way
            t.setTextColor(on ? TEXT : MUTED);
            if (TAB_ICONS[i] == 0) t.setAlpha(on || App.tv ? 1f : 0.6f);   // 18+: the emoji keeps its colours, so a phone dims it when not open (a TV marks the open tab with a background)
            else {
                android.graphics.drawable.Drawable d = getDrawable(TAB_ICONS[i]).mutate();
                d.setBounds(0, 0, u(20, 22), u(20, 22));
                d.setTint(on ? TEXT : MUTED);
                t.setCompoundDrawablesRelative(null, d, null, null);
                t.setCompoundDrawablePadding(dp(2));
            }
            if (App.tv) {
                GradientDrawable idle = rounded(on ? 0x24FFFFFF : 0, dp(14)), focused = rounded(0x33FFFFFF, dp(14));
                focused.setStroke(dp(2), Color.WHITE);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_focused}, focused);
                bg.addState(new int[0], idle);
                t.setBackground(bg);
            } else t.setBackground(rounded(on ? 0x24FFFFFF : 0, dp(26)));
        }
    }

    void selectTab(int n) {
        if (!tabs()) {   // from a page on top of the tabs: Home, on that tab
            tab = n;
            goHome(this);
            return;
        }
        if (n == tab) {   // the tab that is showing, pressed again: back to its top
            page.smoothScrollTo(0, 0);
            if (App.tv && firstCard != null) firstCard.requestFocus();
            return;
        }
        // Where this tab is left: coming back to it later returns there, not to its top
        focusKey = null;
        focusPath = null;
        if (App.tv && lastCard != null && inside(lastCard, col)) rememberPlace(lastCard);
        places.put(tab, new Object[]{focusKey, focusPath, page.getScrollY()});
        focusKey = null;
        focusPath = null;
        lastCard = null;
        tab = n;
        // The pressed tab lights up and the old page goes at once; the new page is drawn on the next frame
        styleTabs();
        col.removeAllViews();
        page.scrollTo(0, 0);
        if (App.tv) {   // the focus leaves the rail at this press: the page holds it, unseen, until its first card is there
            col.setFocusable(true);
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        col.post(() -> {
            if (tab != n) return;
            col.setAlpha(0f);   // the new page fades in and rises a little
            col.setTranslationY(dp(14));
            Object[] place = places.remove(n);
            boolean card = place != null && App.tv && (place[0] != null || place[1] != null);
            if (card) { focusKey = (String) place[0]; focusPath = (int[]) place[1]; savedScroll = (Integer) place[2]; }
            skipFocus = card;
            build();   // on a TV the remote lands on the tab's first card (build does it), or on the card it left this tab from
            skipFocus = false;
            if (card) restoreFocus(15);
            else if (place != null && (Integer) place[2] > 0) restoreScroll((Integer) place[2]);
            col.animate().alpha(1f).translationY(0).setDuration(220).start();
        });
    }

    @Override public void onBackPressed() {
        if (tabs() && tab != 0) selectTab(0);
        else super.onBackPressed();
    }

    /** Poster width in dp for a row of posters. */
    int posterW() { return App.tv ? 150 : 128; }

    /** Posters across the screen in a grid of titles. */
    int posterCols() { return across(6, 3, 150); }

    /**
     * Cards across the screen in a grid: a TV keeps its count, and anything else gets as many as fit at about `dp` each,
     * never fewer than a phone's. A phone on its side, a tablet or a desktop window (1470 dp wide) had the phone's 3 posters
     * across, each a third of the screen: a picture was loaded at 954 x 1430 px and a grid of them ran out of memory.
     */
    int across(int tv, int phone, int dp) {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return App.tv ? tv : Math.max(phone, (int) (m.widthPixels / m.density) / dp);
    }

    View note(String s) {
        TextView t = text(s, sp(15, 13), MUTED, false);
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        return t;
    }

    /** A poster-sized tile with a spinner and "Loading...": it sits where the next titles will go. Not focusable, so the remote walks past it. */
    View loadingTile(Grid grid) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(rounded(CARD, dp(10)));
        tile.setLayoutParams(cardParams(grid.cell, grid.cell * 3 / 2));
        tile.addView(new Spinner(this), new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView label = text(App.t(R.string.home_loading), sp(14, 12), MUTED, false);
        label.setPadding(0, dp(10), 0, 0);
        label.setGravity(Gravity.CENTER);
        tile.addView(label);
        return tile;
    }

    /** A phone's top bar on every tab, floating over the page: the name, then Search, WARP's state and Settings, each a full 44 dp to touch. */
    LinearLayout topBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(side, dp(4), dp(8), 0);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(26), dp(26));
        ll.setMarginEnd(dp(8));
        bar.addView(logo, ll);
        holdable(logo);
        bar.addView(brand(19), new LinearLayout.LayoutParams(0, -2, 1));
        // One search for everything, from every tab: movies, series, IPTV channels and sites (the microphone is on that page)
        ImageView search = iconButton(R.drawable.ic_search, App.t(R.string.home_search), v -> startActivity(new Intent(this, SearchActivity.class)));
        search.setColorFilter(TEXT);
        bar.addView(search);
        warpChip = chip(v -> toggleWarp());
        warpChip.setPadding(dp(11), dp(11), dp(11), dp(11));
        warpChip.setBackground(rounded(0, dp(22)));
        bar.addView(warpChip, new LinearLayout.LayoutParams(dp(44), dp(44)));
        updateChips();
        gear = iconButton(R.drawable.ic_settings, App.t(R.string.home_tab_settings), v -> selectTab(SETTINGS));
        bar.addView(gear);
        for (View b : new View[]{search, gear}) ((LinearLayout.LayoutParams) b.getLayoutParams()).topMargin = 0;
        return bar;
    }

    /** A poster row that draws at once from disk if it can, else fills in when the catalog answers. */
    void titleRow(String head, String sub, String type, String extra, int moreTab) {
        titleRow(col, head, sub, type, extra, moreTab);
    }

    void titleRow(LinearLayout col, String head, String sub, String type, String extra, int moreTab) {
        View h = heading(head, sub);
        col.addView(h);
        LinearLayout row = row(col);
        final int id = built;
        boolean local = extra.startsWith("local=") || extra.startsWith("rank=") || extra.startsWith(Aio.ROW) || extra.startsWith(ForYou.ROW);   // a bonus row: gone when its source is down, no error line
        List<Catalog.Title> hit = Catalog.cached(type, extra);
        if (hit != null && !(local && hit.isEmpty())) { fillPosters(row, head, hit, extra, moreTab); return; }
        skeleton(row, posterW());
        whenNear((View) row.getParent(), () -> App.io.execute(() -> {
            List<Catalog.Title> list = Catalog.list(type, extra);
            runOnUiThread(() -> {
                if (id != built) return;
                row.removeAllViews();
                if (list != null && !list.isEmpty()) fillPosters(row, head, list, extra, moreTab);
                else if (local) {
                    col.removeView(h);
                    col.removeView((View) row.getParent());
                }
                else { row.addView(note(App.t(R.string.home_catalog_offline))); App.checkConnection(); }
            });
        }));
    }

    /** The streaming services of the viewer's country as tiles: each opens what is popular on it (movies or series first, by `kind`) and its brands. */
    void platformRow(String kind) {
        col.addView(heading(App.t(R.string.home_platforms)));
        LinearLayout row = row();
        for (String[] s : Catalog.services(App.region()))
            row.addView(platformTile(s[1], s[2], v -> startActivity(new Intent(this, PlatformActivity.class).putExtra("platform", s[0]).putExtra("kind", kind))));
    }

    /** The Kids tiles: {list, brand} in the brand file. */
    static final String[][] KIDS = {{"dnp", "disney"}, {"dnp", "pixar"}, {"studios", "dreamworks"}, {"studios", "illumination"}, {"kids", "nickelodeon"}, {"kids", "cartoonnetwork"}};

    /**
     * A heading and a row of brand tiles: every brand of one of the brand file's lists, or the picked ones. The file arrives a moment
     * later (kept for 6 hours), so the row keeps its room; without any brand the heading and the row go.
     */
    void brandRow(String name, String list, String[][] only) {
        View h = heading(name);
        col.addView(h);
        LinearLayout row = row();
        row.setMinimumHeight(dp(App.tv ? 64 : 54));
        final int id = built;
        whenNear((View) row.getParent(), () -> App.io.execute(() -> {
            List<String[]> tiles = new ArrayList<>();   // {list, brand, name, color}
            if (only == null) for (Catalog.Brand b : Catalog.brands(list)) tiles.add(new String[]{list, b.id, b.name, b.color});
            else for (String[] o : only) for (Catalog.Brand b : Catalog.brands(o[0])) if (b.id.equals(o[1])) tiles.add(new String[]{o[0], b.id, b.name, b.color});
            runOnUiThread(() -> {
                if (id != built) return;
                if (tiles.isEmpty()) { col.removeView(h); col.removeView((View) row.getParent()); return; }
                for (String[] t : tiles)
                    row.addView(platformTile(t[2], t[3], v -> startActivity(new Intent(this, PlatformActivity.class).putExtra("platform", t[0]).putExtra("brand", t[1]))));
            });
        }));
    }

    /** A service or brand: its name in its own color (no logos: they are trademarks). */
    View platformTile(String name, String color, View.OnClickListener click) {
        int c = TEXT;
        try { c = Color.parseColor(color); } catch (RuntimeException ignored) { }
        TextView t = text(name, sp(17, 15), c, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);   // not setSingleLine(): it scrolls the text inside the view, and the focus ring is drawn scrolled away with it
        LinearLayout.LayoutParams lp = cardParams(App.tv ? 160 : 124, App.tv ? 64 : 54);
        lp.width = -2;   // as wide as its name ("National Geographic"), never narrower than the others
        t.setMinWidth(dp(App.tv ? 160 : 124));
        t.setPadding(dp(18), 0, dp(18), 0);
        t.setLayoutParams(lp);
        t.setBackground(rounded(CARD, dp(14)));
        t.setTag("platform:" + name);
        focusable(t, dp(14));
        t.setOnClickListener(click);
        return t;
    }

    /** Quiet blocks where a row's posters will be, so the page does not jump when they arrive. */
    void skeleton(LinearLayout row, int w) {
        for (int i = 0; i < 8; i++) {
            View v = new View(this);
            LinearLayout.LayoutParams lp = cardParams(w, w * 3 / 2);
            lp.bottomMargin = u(46, 43);   // the caption's room
            v.setLayoutParams(lp);
            v.setBackground(rounded(CARD, dp(10)));
            row.addView(v);
        }
    }

    /** `extra` "genre=X": More opens the tab on that genre chip. moreTab -1: no More (the row is on that tab already). */
    void fillPosters(LinearLayout row, String head, List<Catalog.Title> list, String extra, int moreTab) {
        if (extra.startsWith(Aio.ROW)) { posterRow(row, head, list, "movie", extra); return; }   // 15 and a More that opens all of the setup's list as a grid
        if (extra.startsWith(ForYou.ROW)) { posterRow(row, head, list); return; }
        if (extra.startsWith("rank=")) {   // a language's New or Popular: 15 and a More that opens all of it as a grid
            String[] r = extra.substring(5).split(":", 2);
            posterRow(row, App.t(r[0].equals("new") ? R.string.home_new : R.string.home_popular) + (r[1].equals("All") ? "" : "  " + r[1]), list);
            View top = row.getChildAt(0);
            if (App.tv && top != null && autoFocus != null && getCurrentFocus() == autoFocus && above(top, autoFocus)) { top.requestFocus(); autoFocus = top; }
            return;
        }
        if (tab == 0 && extra.isEmpty() && !list.isEmpty()) {   // Home's Popular: not what the New row above shows (what is trending is mostly new)
            List<Catalog.Title> fresh = Catalog.cached(list.get(0).type, "genre=" + Catalog.NEW);
            java.util.Set<String> shown = new java.util.HashSet<>();
            if (fresh != null) for (Catalog.Title t : fresh.subList(0, Math.min(14, fresh.size()))) shown.add(t.id);
            List<Catalog.Title> rest = new ArrayList<>();
            for (Catalog.Title t : list) if (!shown.contains(t.id)) rest.add(t);
            list = rest;
        }
        for (Catalog.Title t : list.subList(0, Math.min(14, list.size()))) row.addView(posterCard(t, posterW()));
        if (moreTab < 0) return;
        row.addView(moreCard(v -> {
            if (extra.isEmpty() || extra.startsWith("genre=")) { langs.put(moreTab, ""); genres.put(moreTab, extra.replaceFirst("^genre=", "")); }
            else if (extra.startsWith("local=")) { langs.put(moreTab, Catalog.languages(extra.substring(6))[0]); genres.remove(moreTab); }
            if (moreTab == tab) build(); else selectTab(moreTab);   // the All page's New row: its own tab, drawn again with the New chip
        }));
    }

    /** The card a row of posters ends in when there is more than it shows. */
    View moreCard(View.OnClickListener click) {
        TextView more = text(App.t(R.string.home_more_arrow), sp(17, 15), TEXT, true);
        more.setGravity(Gravity.CENTER);
        more.setLayoutParams(cardParams(posterW(), posterW() * 3 / 2));
        more.setBackground(rounded(CARD, dp(10)));
        focusable(more, dp(10));
        more.setOnClickListener(click);
        return more;
    }

    /** A sideways row of titles shows 15; a longer list ends in a More card that opens all of it as a grid, in the same order. */
    void posterRow(LinearLayout row, String name, List<Catalog.Title> list) {
        posterRow(row, name, list, null, null);
    }

    /** `type` + `pages` (a Catalog list as loadPage takes it): the list goes on, so More opens a grid that keeps loading it as it is scrolled. */
    void posterRow(LinearLayout row, String name, List<Catalog.Title> list, String type, String pages) {
        for (Catalog.Title t : list.subList(0, Math.min(15, list.size()))) row.addView(posterCard(t, posterW()));
        if (list.size() > 15 || pages != null && !list.isEmpty()) row.addView(moreCard(v -> ListActivity.open(this, name, list, type, pages)));
    }

    /** Movies, TV and Anime: the sites that carry them, then the native catalog (genre chips, posters, load more). */
    void catalogTab(String type, String category, String fixedGenre) {
        List<Sites.Site> sites = Sites.load().get(category);
        sourcesNote(Sources.SITES);
        if (sites != null) {
            // One slim line of sites (icon, name and its tags: 4K, Dual Audio...), so the posters start high on the screen
            cardW = App.tv ? 210 : 150;
            cardH = App.tv ? 62 : 54;
            siteRow(category, sites);
            cardW = App.tv ? 220 : 156;
            cardH = App.tv ? 92 : 62;
        }
        firstCard = null;   // the remote opens on the first poster, not on a site or a language chip (focusContent)
        if (category.equals(Cats.ANIME)) titleRow(App.t(R.string.home_new_anime), "", "series", Catalog.NEW_ANIME, -1);
        // Two picks, used together: a language (or All) and a genre (All by default). A language with a genre is that language's
        // list with only that genre's titles kept (every source's titles say their genres)
        String lang = pickedLang(), picked = genres.getOrDefault(tab, "");
        boolean both = fixedGenre.isEmpty() && !lang.isEmpty() && !picked.isEmpty();
        String genre = !fixedGenre.isEmpty() ? fixedGenre : lang.isEmpty() ? picked : Catalog.LANG + lang;
        only = both ? picked : "";
        scanned = kept = 0;
        if (fixedGenre.isEmpty()) platformRow(type);
        if (fixedGenre.isEmpty() && type.equals("movie")) brandRow(App.t(R.string.home_studios), "studios", null);   // as on Home
        // The chips say which list this is; only the Anime tab has one fixed list, under its own heading
        col.addView(fixedGenre.isEmpty() ? genreChips(type) : heading(App.t(R.string.home_popular_animation)));
        if (genre.startsWith(Catalog.LANG) && !both) languageRows(type, genre.substring(Catalog.LANG.length()));
        else if (fixedGenre.isEmpty() && genre.isEmpty()) allRows(type);
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        col.addView(holder);
        loadPage(type, genre, 0, holder, new Grid(holder, posterCols()), built);
        focusFirst = App.tv && firstCard == null && !skipFocus;   // the list is not here yet: showPage hands the remote over
    }

    /** Under a language's chip: its New and Popular rows (left out while the scraper's file is not there), then All, the full list below. */
    void languageRows(String type, String language) {
        titleRow(App.t(R.string.home_new), language, type, "rank=new:" + language, -1);
        titleRow(App.t(R.string.home_popular), language, type, "rank=popular:" + language, -1);
        col.addView(heading(App.t(R.string.home_all), language));
    }

    /** Under All and All: New and Popular rows as a language's page has (Popular: the scraper's 100 most voted of every language), then All. */
    void allRows(String type) {
        titleRow(App.t(R.string.home_new), "", type, "genre=" + Catalog.NEW, tab);
        titleRow(App.t(R.string.home_popular), "", type, "rank=popular:All", -1);   // left out while the scraper's file is not there
        col.addView(heading(App.t(R.string.home_all)));
    }

    /** The language Movies and TV open on: the viewer's own first one when their country has lists, else none ("" = All). */
    static String firstLang() {
        String[] own = Catalog.languages(App.region());
        return own.length > 0 && !localDown ? own[0] : "";
    }

    String pickedLang() {
        return langs.getOrDefault(tab, firstLang());
    }

    static final Map<Integer, String> langs = new HashMap<>();   // tab > its language chip ("" = All); the genre chip is in `genres`
    String only = "";   // the genre kept out of a language's list, "" = all of it
    int scanned, kept;  // pages of that list looked through for it, and titles of it found
    static final int SCAN_PAGES = 30;   // ponytail: a genre is picked out of a language's 600 most popular titles here; the scraper could build language x genre lists if that runs short

    /** Is the title of this genre? The chip's name, or the name another source gives the same genre ("Action & Adventure", "Science Fiction"). */
    static boolean ofGenre(Catalog.Title t, String genre) {
        String g = t.genres.toLowerCase(java.util.Locale.ROOT), want = genre.toLowerCase(java.util.Locale.ROOT);
        return g.contains(want) || want.equals("sci-fi") && g.contains("science fiction");
    }

    static boolean localDown;   // the language lists could not be reached: open on New until the app restarts

    /** One line of filters, used together: the language on a button that opens the list, then the genres (All first; New when no language is picked). */
    View genreChips(String type) {
        String lang = pickedLang(), picked = genres.getOrDefault(tab, "");
        List<String> own = new ArrayList<>(java.util.Arrays.asList(Catalog.languages(App.region()))), all = new ArrayList<>();
        all.add("");
        if (lang.isEmpty()) all.add(Catalog.NEW);   // a language's page has its own New row
        all.addAll(java.util.Arrays.asList(Catalog.GENRES));   // Cinemeta's own keys, as they are
        List<String> names = new ArrayList<>();
        for (String g : all) names.add(g.isEmpty() ? App.t(R.string.home_all) : g.equals(Catalog.NEW) ? App.t(R.string.home_new) : g);
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setClipChildren(false);
        holder.setClipToPadding(false);
        holder.setPadding(0, u(10, 6), 0, 0);
        LinearLayout line = filterLine(holder), chips = (LinearLayout) line.getTag();
        int at = 0;
        if (!own.isEmpty()) {
            own.add(0, "");
            List<String> shown = new ArrayList<>(own);
            shown.set(0, App.t(R.string.home_all));
            TextView c = facet(lang.isEmpty() ? App.t(R.string.filter_language) : lang, R.drawable.ic_down, !lang.isEmpty(), v ->
                pickFrom(App.t(R.string.filter_language), shown, null, own.indexOf(lang), i -> {
                    langs.put(tab, own.get(i));
                    if (genres.getOrDefault(tab, "").equals(Catalog.NEW)) genres.remove(tab);
                    focusGenre = "l:";
                    build();
                }));
            keepRemote(c, "l:");
            line.addView(c, at++);
        }
        java.util.function.IntConsumer pick = i -> { genres.put(tab, all.get(i)); focusGenre = "g:" + all.get(i); build(); };
        line.addView(facet(App.t(R.string.filter_genre), R.drawable.ic_grid, false, v -> pickFrom(App.t(R.string.filter_genre), names, null, all.indexOf(picked), pick)), at);
        for (int i = 0; i < all.size(); i++) {
            final int n = i;
            TextView c = chip(v -> pick.accept(n));
            c.setText(names.get(i));
            dress(c, all.get(i).equals(picked));
            keepRemote(c, "g:" + all.get(i));   // the chip the remote returns to after the screen is drawn again
            chips.addView(c);
            if (all.get(i).equals(picked) && i > 0) inView(c);
        }
        return holder;
    }

    /** After the screen is drawn again the remote is back on the filter it pressed. */
    void keepRemote(View c, String key) {
        if (App.tv && key.equals(focusGenre)) { focusGenre = null; c.post(c::requestFocus); }
    }

    /** Scrolls a chip's row so that the chip, far along it, is on the screen. */
    void inView(View c) {
        c.post(() -> {
            if (!(c.getParent() instanceof View) || !(c.getParent().getParent() instanceof HorizontalScrollView)) return;
            HorizontalScrollView hs = (HorizontalScrollView) c.getParent().getParent();
            if (c.getRight() + 2 * slack > hs.getScrollX() + hs.getWidth() || c.getLeft() < hs.getScrollX()) hs.scrollTo(Math.max(0, c.getLeft() - hs.getWidth() / 3), 0);
        });
    }

    void loadPage(String type, String genre, int skip, LinearLayout holder, Grid grid, int id) {
        String extra = genre.startsWith(Aio.ROW) || genre.startsWith(Catalog.BRAND) ? genre + (skip == 0 ? "" : "&skip=" + skip)   // the setup's own list, a brand's whole list
            : (genre.isEmpty() ? "" : "genre=" + genre) + (genre.isEmpty() || skip == 0 ? "" : "&") + (skip == 0 ? "" : "skip=" + skip);
        List<Catalog.Title> hit = Catalog.cached(type, extra);
        if (hit != null) { showPage(type, genre, skip, holder, grid, id, hit); return; }
        View loading = loadingTile(grid);   // a tile at the end of the grid while the page is on its way
        grid.add(loading);
        App.io.execute(() -> {
            List<Catalog.Title> list = Catalog.list(type, extra);
            runOnUiThread(() -> {
                if (id != built) return;
                grid.remove(loading);
                if (list == null && genre.startsWith(Catalog.LANG) && !langs.containsKey(tab) && !localDown) {
                    localDown = true;   // the default list is down: every language's list instead of an error on the tab's first screen
                    build();
                    return;
                }
                if (list == null || list.isEmpty()) {
                    TextView retry = text(App.t(list == null ? R.string.home_catalog_retry : R.string.home_nothing_here), sp(15, 13), TEXT, true);
                    retry.setPadding(dp(14), dp(12), dp(14), dp(12));
                    retry.setBackground(rounded(CARD, dp(14)));
                    focusable(retry, dp(14));
                    retry.setOnClickListener(v -> { holder.removeView(retry); loadPage(type, genre, skip, holder, grid, id); });
                    holder.addView(retry);
                    focusContent(retry);
                } else showPage(type, genre, skip, holder, grid, id, list);
            });
        });
    }

    void showPage(String type, String genre, int skip, LinearLayout holder, Grid grid, int id, List<Catalog.Title> list) {
        // Kitsu lists each season on its own under one IMDb id: a page of 20 can come back shorter, and a show can come again
        boolean anime = genre.equals(Catalog.POPULAR_ANIME);
        @SuppressWarnings("unchecked") java.util.Set<String> seen = holder.getTag() instanceof java.util.Set ? (java.util.Set<String>) holder.getTag() : new java.util.HashSet<>();
        holder.setTag(seen);
        for (Catalog.Title t : list) if (seen.add(t.id) && (only.isEmpty() || ofGenre(t, only))) { grid.add(posterCard(t, grid.cell)); stepCards++; kept++; }
        if (firstCard != null) focusContent(firstCard);
        // The setup's lists page by what it served (its pages can lose a title without an IMDb id here) and end with an empty page
        int served = list instanceof Aio.Page ? ((Aio.Page) list).served : -1;
        boolean end = served == 0 || served < 0 && (list.isEmpty() || (!anime && list.size() < 20) || genre.startsWith(Catalog.PLATFORM)) || genre.equals(Catalog.NEW);   // New and a built-in platform are one list
        if (!only.isEmpty() && ++scanned >= SCAN_PAGES) end = true;   // far enough down the language's list
        if (end) {
            if (!only.isEmpty() && kept == 0) holder.addView(text(App.t(R.string.home_nothing_here), sp(15, 13), MUTED, false));   // none of that genre there
            return;
        }
        // No "Load more" button: pressing it removed the card the remote was on, so the focus went back to the tabs
        Runnable next = () -> loadPage(type, genre, skip + (served > 0 ? served : anime ? 20 : list.size()), holder, grid, id);
        if (stepCards < STEP_CARDS) { next.run(); return; }   // a source with pages of 20: several at once, the grid is compact
        nextPage = () -> { stepCards = 0; next.run(); };
        page.postDelayed(this::nearEnd, 300);   // a first page shorter than the screen asks for the next one at once
    }

    static final int STEP_CARDS = 48;   // posters added per scroll step (a TV row is 8 across)
    int stepCards;                      // added in this step so far

    void sportsTab() {
        sourcesNote(Sources.SITES);
        // What is on: events live now and the next ones today (the events sources), then the sports channels of your playlists
        long now = System.currentTimeMillis() / 1000;
        List<Events.Event> next = new ArrayList<>(), live = eventsNow(now, next);
        // Live: your country's sports and the biggest games first. Coming up: the 15 biggest of the next 12 hours, in the order they start
        next = Events.top(next, 15);
        next.sort((a, b) -> Long.compare(a.start, b.start));
        eventRow(App.t(R.string.home_live_now), Events.top(live, 30), now);
        eventRow(App.t(R.string.home_coming_up), next, now);
        String channels = App.t(R.string.home_sports_channels);
        // channels that played for you first, then your country's, then the rest in the list's own order (the sort is stable)
        List<Iptv.Channel> sports = new ArrayList<>(Iptv.list("cat", "Sports"));
        String region = App.region().isEmpty() ? java.util.Locale.getDefault().getCountry() : App.region();
        String home = Iptv.country(region.toLowerCase(java.util.Locale.ROOT));
        java.util.Set<String> played = new java.util.HashSet<>();
        for (Iptv.Channel c : Iptv.working()) played.add(c.url);
        java.util.function.ToIntFunction<Iptv.Channel> rank = c -> (played.contains(c.url) ? 0 : 2) + (c.country.equals(home) ? 0 : 1);
        sports.sort(java.util.Comparator.comparingInt(rank));
        channelRow(channels, sports, across(6, 3, 150), "cat", 14, v -> openIptv("cat", "Sports", channels, false));
        List<Runnable> adds = new ArrayList<>();   // the site cards 30 at a time as the end of the page comes near (all at once stalled the tab)
        for (String cat : new String[]{Cats.SPORTS, Cats.LIVE}) {
            List<Sites.Site> sites = Sites.load().get(cat);
            if (sites == null) continue;
            adds.add(() -> col.addView(heading(App.t(cat.equals(Cats.LIVE) ? R.string.home_live_tv_count : R.string.home_sports_sites_count, sites.size()))));
            Grid grid = new Grid(col);
            for (Sites.Site s : sites) adds.add(() -> grid.add(s));
        }
        inBatches(adds, 30, built);
    }

    /**
     * The events on right now; those starting in the next 12 hours go into `later` when given. The lists are downloaded again when
     * they are 15 minutes old (the open tab is redrawn if they changed); what is live is worked out from the clock at every draw.
     */
    List<Events.Event> eventsNow(long now, List<Events.Event> later) {
        int at = tab;
        if (Sources.eventsDue()) Warp.whenSettled(() -> App.io.execute(() -> {
            Sources.offerEvents();
            boolean changed = Sources.refresh(Sources.EVENTS);
            runOnUiThread(() -> { if (changed && tab == at && !isFinishing()) build(); });
        }));
        List<Events.Event> live = new ArrayList<>();
        for (Events.Event e : Sources.events()) {
            if (e.start <= now) live.add(e);
            else if (later != null && e.start < now + 12 * 3600) later.add(e);
        }
        return live;
    }

    void eventRow(String title, List<Events.Event> list, long now) {
        if (list.isEmpty()) return;
        col.addView(heading(title, String.valueOf(list.size())));
        LinearLayout r = row();
        // ponytail: a busy afternoon has 40 games on at once and the row shows the 30 biggest; a sport filter when that is not enough
        for (Events.Event e : list) r.addView(eventCard(e, now));
    }

    /** An event: LIVE or its start time, the two sides' badges, its name, and its league (with how many sites show it when more than one). */
    View eventCard(Events.Event e, long now) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        card.setBackground(rounded(CARD, dp(14)));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        boolean live = e.start <= now;
        String when = live ? App.t(R.string.home_live_badge) : android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(e.start * 1000));
        top.addView(text(when, 12, live ? ACCENT : MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        for (String logo : e.logos) {
            ImageView badge = new ImageView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(24), dp(24));
            lp.leftMargin = dp(6);
            top.addView(badge, lp);
            loadImage(badge, logo, null, 64);
        }
        card.addView(top, new LinearLayout.LayoutParams(-1, dp(24)));
        TextView name = text(e.title, sp(15, 14), TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(name, new LinearLayout.LayoutParams(-1, 0, 1));
        String about = e.league.isEmpty() ? e.sport : e.league;
        if (e.links.size() > 1) about += (about.isEmpty() ? "" : "  \u00B7  ") + App.t(R.string.home_event_sites, e.links.size());
        TextView under = text(about, 12, MUTED, false);
        under.setMaxLines(1);
        under.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(under);
        card.setLayoutParams(cardParams(App.tv ? 250 : 216, App.tv ? 108 : 100));
        card.setTag("event:" + e.title);
        focusable(card, dp(14));
        if (firstCard == null) firstCard = card;
        card.setOnClickListener(v -> {
            if (e.links.size() == 1) { openEvent(e.links.get(0)); return; }
            String[] names = new String[e.links.size()];
            for (int i = 0; i < names.length; i++) names[i] = e.links.get(i)[0];
            new Popup(this).setTitle(e.title).setItems(names, (d, i) -> openEvent(e.links.get(i))).show();
        });
        return card;
    }

    void openEvent(String[] link) {
        startActivity(WebActivity.open(this, link[0], WebActivity.originOf(link[1]) + "/", link[1]).putExtra("live", true));   // a match: not Continue watching
    }

    /** The channels hidden as offline: Restore all, or one of them. A restored channel is never hidden again. */
    void restoreChannels(List<Iptv.Channel> hidden) {
        String[] names = new String[hidden.size() + 1];
        names[0] = App.t(R.string.iptv_restore_all, hidden.size());
        for (int i = 0; i < hidden.size(); i++) names[i + 1] = hidden.get(i).name;
        new Popup(this).setTitle(App.t(R.string.iptv_restore_title)).setItems(names, (d, i) -> {
            List<String> urls = new ArrayList<>();
            if (i == 0) for (Iptv.Channel c : hidden) urls.add(c.url); else urls.add(hidden.get(i - 1).url);
            Iptv.restore(urls);
            toast(App.t(i == 0 ? R.string.iptv_restored_all : R.string.iptv_restored, i == 0 ? String.valueOf(urls.size()) : hidden.get(i - 1).name));
            rebuild();
        }).show();
    }

    /**
     * IPTV, in the order people reach for channels: what you watched, your stars, your own playlists and pins,
     * your country's channels, then every category and country as a compact list.
     */
    /** The channel lists are parsed; else they are parsed off the main thread (seconds on a slow TV) and the tab is drawn again. */
    boolean channelsReady() {
        if (Iptv.ready()) return true;
        col.addView(note(App.t(R.string.home_loading_channels)));
        final int t = tab;
        App.io.execute(() -> { Iptv.all(); runOnUiThread(() -> { if (tab == t && !isFinishing()) build(); }); });
        return false;
    }

    static boolean iptvRefreshTried;   // the IPTV tab fetched the lists itself once this app open (pull down and Settings still can)

    void iptvTab() {
        if (!channelsReady()) return;
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        List<Iptv.Channel> all = Iptv.all();
        String status = all.isEmpty() ? App.t(Iptv.loading ? R.string.home_loading_channels : R.string.home_no_channels) : Iptv.statusLine();
        if (status.isEmpty() && App.tv && !Iptv.history().isEmpty()) status = App.t(R.string.home_hint_hold_channel);
        TextView note = text(status, sp(13, 12), MUTED, false);
        h.addView(note, new LinearLayout.LayoutParams(0, -2, 1));
        List<Iptv.Channel> hidden = all.isEmpty() || Iptv.sweeping ? new ArrayList<>() : Iptv.hidden();
        if (!hidden.isEmpty()) {   // the offline ones can be brought back, one by one or all
            TextView show = chip(v -> restoreChannels(hidden));
            show.setText(App.t(R.string.iptv_restore_chip));
            show.setBackground(rounded(CARD, dp(22)));
            h.addView(show);
        }
        TextView add = chip(v -> addPlaylistDialog());   // channels are in Search, with movies and sites
        add.setText(App.t(R.string.home_add_playlist_chip));
        add.setBackground(rounded(CARD, dp(22)));
        h.addView(add);
        col.addView(h);
        if (all.isEmpty() && Iptv.mine().isEmpty()) sourcesNote(Sources.PLAYLIST);
        if (all.isEmpty()) {
            // No channels: fetch the lists once per app open, then draw the tab again. Not on every drawing: refresh() also says yes when
            // no list is added (or every channel is hidden), and the tab then refreshed and redrew itself forever (issue #46)
            if (!Iptv.loading && !iptvRefreshTried) {
                iptvRefreshTried = true;
                Warp.whenSettled(() -> App.io.execute(() -> {
                    boolean ok = Iptv.refresh();
                    runOnUiThread(() -> { if (ok && tab == 5) build(); });
                }));
            }
            return;
        }
        int cols = across(6, 3, 150);
        // Mature channels are not on this tab at all, even in Continue watching and Favorites: the 18+ tab has its own
        List<Iptv.Channel> cleanHist = new ArrayList<>();
        for (Iptv.Channel c : Iptv.history()) if (!c.adult) cleanHist.add(c);
        channelRow(App.t(R.string.home_continue_watching), cleanHist, cols, "history", 99, null);
        channelRow(App.t(R.string.home_favorites), Iptv.list("fav", ""), cols, "fav", 14, v -> openIptv("fav", "", App.t(R.string.home_favorites), false));
        // What you added yourself: a row per playlist under the name you gave it, single stream links together
        List<String> keys = new ArrayList<>(Iptv.mine());
        keys.add(Iptv.STREAMS);
        for (String key : keys) {
            String title = key.equals(Iptv.STREAMS) ? groupName(key) : Iptv.playlistName(key);
            List<Iptv.Channel> own = Iptv.list("mine", key);
            if (!key.equals(Iptv.STREAMS)) own.removeIf(c -> c.group.equals(Iptv.STREAMS));
            channelRow(title, own, cols, "mine", 14, v -> openIptv("mine", key, title, false));
        }
        // Pinned lists (a country or category with its chips), each with an All tile that opens it filtered
        for (Iptv.Pin p : Iptv.pins()) {
            List<Iptv.Channel> pinned = Iptv.filter(Iptv.list(p.type, p.key), p.cat, p.lang);
            boolean clean = false;
            for (Iptv.Channel c : pinned) if (!c.adult) { clean = true; break; }
            if (!clean) continue;   // a mature pin belongs on the 18+ tab, not here
            String title = p.title + (p.cat.isEmpty() ? "" : ", " + groupName(p.cat)) + (p.lang.isEmpty() ? "" : ", " + p.lang);
            channelRow("\uD83D\uDCCC  " + title, pinned, cols, "pin", 0,
                v -> startActivity(new Intent(this, IptvActivity.class).putExtra("type", p.type).putExtra("key", p.key)
                    .putExtra("title", p.title).putExtra("cat", p.cat).putExtra("lang", p.lang)));
        }
        // The viewer's own country, as on Home
        String region = App.region(), country = region.isEmpty() ? "" : Iptv.country(region.toLowerCase(java.util.Locale.ROOT));
        if (!country.isEmpty()) channelRow(Iptv.flag(country) + "  " + country, Iptv.list("country", country), cols, "country", 0, v -> openIptv("country", country, country, false));
        // Categories and countries (a few hundred cards) come a frame later, so the tab shows up at once
        final int id = built;
        col.post(() -> { if (id == built && tab == 5) iptvGroups(country); });
    }

    // ---- 18+ tab: hidden, shown by either of two switches. Tapping the version line in Settings, About 10
    // times (Android's developer-options tap count) turns it on for good, 10 more taps turn that off. Holding
    // Menu for 10 seconds on a tab screen shows it for this app open only (App.onCreate clears that at every
    // cold start); holding again locks it again. The permanent switch wins while it is on.

    int aboutTaps;
    Runnable tapOnce;   // a fixed section heading that counts taps (About); set just before its section() call
    Toast tapToast;

    /** Settings, About: its heading and version line count taps; 10 turn the permanent 18+ switch on or off (leaving the screen restarts the count). */
    void tapAbout() {
        boolean perm = App.prefs.getBoolean("adultPerm", false);
        String words;
        if (++aboutTaps >= 10) {
            aboutTaps = 0;
            setMaturePermanent(!perm);
            words = App.t(perm ? R.string.home_mature_perm_off : R.string.home_mature_perm_on);
        } else words = App.t(R.string.home_mature_taps_left, 10 - aboutTaps);
        if (tapToast != null) tapToast.cancel();
        tapToast = Toast.makeText(this, words, Toast.LENGTH_SHORT);
        tapToast.show();
    }

    /** The permanent switch: on carries the tab on its own (the app-open one is cleared), off locks both. */
    void setMaturePermanent(boolean on) {
        App.prefs.edit().putBoolean("adultPerm", on).putBoolean("adult", false).apply();
        refreshNav();
        build();
    }

    // ---- the app-open switch: hold Menu (or the logo, on a phone) for 10 seconds, a countdown bar shows the seconds ----

    static final long HOLD_MS = 10000;
    View holdTrack, holdFill;
    TextView holdLabel;
    boolean holding, swallowMenuUp, holdByKey;
    long holdFrom;

    final Runnable holdTick = new Runnable() {
        @Override public void run() {
            if (!holding) return;
            long left = HOLD_MS - (android.os.SystemClock.uptimeMillis() - holdFrom);
            if (left <= 0) { toggleMatureSession(); return; }
            if (holdFill != null && holdTrack != null) {
                android.view.ViewGroup.LayoutParams lp = holdFill.getLayoutParams();
                lp.width = (int) (holdTrack.getWidth() * (1f - (float) left / HOLD_MS));
                holdFill.setLayoutParams(lp);
            }
            if (holdLabel != null) holdLabel.setText(App.t(R.string.home_mature_holding, (left + 999) / 1000));
            col.postDelayed(this, 100);
        }
    };

    void startHold(boolean byKey) {
        if (holding) return;
        holding = true;
        holdByKey = byKey;
        holdFrom = android.os.SystemClock.uptimeMillis();
        showHoldBar();
        col.removeCallbacks(holdTick);
        col.post(holdTick);
    }

    void cancelHold() {
        holding = false;
        if (col != null) col.removeCallbacks(holdTick);
        hideHoldBar();
    }

    /** A completed hold: while the permanent switch is on there is nothing to show, and the hold says so instead. */
    void toggleMatureSession() {
        holding = false;
        hideHoldBar();
        if (App.prefs.getBoolean("adultPerm", false)) toast(App.t(R.string.home_mature_perm_on));
        else setMatureShown(!App.prefs.getBoolean("adult", false));
        if (holdByKey) swallowMenuUp = true;   // the Menu still being held: its release must not open a card's options
    }

    /** A finger can hold the logo the same way: phones have no Menu button. */
    void holdable(android.view.View v) {
        v.setOnTouchListener((view, e) -> {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) startHold(false);
            else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) cancelHold();
            return true;
        });
    }

    /** The countdown at the top while Menu (or the logo) is held: words and a filling track. */
    void showHoldBar() {
        hideHoldBar();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(10), dp(10), dp(10), dp(8));
        holdLabel = text(App.t(R.string.home_mature_holding, HOLD_MS / 1000), sp(14, 13), TEXT, true);
        holdLabel.setBackground(rounded(CARD_HI, dp(16)));
        holdLabel.setPadding(dp(16), dp(7), dp(16), dp(7));
        box.addView(holdLabel);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(rounded(CARD, dp(5)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(260), dp(10));
        tp.topMargin = dp(8);
        track.setLayoutParams(tp);
        holdFill = new View(this);
        holdFill.setBackground(rounded(ACCENT, dp(5)));
        holdFill.setLayoutParams(new FrameLayout.LayoutParams(0, -1));
        track.addView(holdFill);
        box.addView(track);
        holdTrack = box;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(24);
        ((android.view.ViewGroup) getWindow().getDecorView()).addView(box, lp);
    }

    void hideHoldBar() {
        if (holdTrack != null && holdTrack.getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup) holdTrack.getParent()).removeView(holdTrack);
        holdTrack = holdFill = null;
        holdLabel = null;
    }

    /** Shows or hides the 18+ tab and its content for this app open, drawing the tab bar again to match. */
    void setMatureShown(boolean show) {
        App.prefs.edit().putBoolean("adult", show).apply();
        refreshNav();
        build();
    }

    /** The page again inside a fresh tab bar (the 18+ tab in or out of it); the page and its scroll are kept. */
    void refreshNav() {
        if (!tabs() || page == null) return;
        android.view.ViewGroup parent = (android.view.ViewGroup) page.getParent();
        if (parent != null) parent.removeView(page);
        setContentView(withNav(page));
    }

    static String matureView = "";   // the 18+ tab's view: "" live channels and videos, "movie" or "series"

    /**
     * 18+: only mature things, reached only while the tab is shown (About taps or the Menu hold). Three views on chips:
     * live channels and videos (its own Continue watching and Favorites, Adult Sites, live channels, then videos in rows
     * by kind and studio), Movies and Series (the sites in one row, the mature studios, the Erotic list). Sources are
     * managed from the Sources button (top right) only; the Lock button hides the tab again.
     */
    void matureTab() {
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(heading(App.t(R.string.home_tab_mature)), new LinearLayout.LayoutParams(0, -2, 1));
        TextView sourcesBtn = chip(v -> openSources());
        sourcesBtn.setText(App.t(R.string.sources_title));
        sourcesBtn.setBackground(rounded(CARD, dp(22)));
        top.addView(sourcesBtn);
        if (!App.prefs.getBoolean("adultPerm", false)) {   // permanently on: only the About taps turn it off, so no Lock button
            TextView lock = chip(v -> setMatureShown(false));
            lock.setText(App.t(R.string.home_mature_lock));
            lock.setBackground(rounded(CARD, dp(22)));
            top.addView(lock);
        }
        col.addView(top);
        LinearLayout views = new LinearLayout(this);
        views.setPadding(0, u(4, 2), 0, u(8, 6));
        String[] keys = {"", "movie", "series"};
        int[] names = {R.string.home_adult_live_videos, R.string.home_tab_movies, R.string.home_tab_series};
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i], key = "m:" + k;   // the chip the remote returns to after the tab is drawn again
            boolean on = k.equals(matureView);
            TextView c = chip(v -> { matureView = k; focusGenre = key; build(); });
            c.setText(App.t(names[i]));
            dress(c, on);
            keepRemote(c, key);
            views.addView(c);
        }
        col.addView(views);
        if (!matureView.isEmpty()) { matureTitles(matureView); return; }
        if (!channelsReady()) return;

        int cols = across(6, 3, 150);
        List<Iptv.Channel> hist = new ArrayList<>();
        for (Iptv.Channel c : Iptv.history()) if (c.adult) hist.add(c);
        channelRow(App.t(R.string.home_continue_watching), hist, cols, "history", 99, null);
        List<Iptv.Channel> favs = new ArrayList<>();
        for (Iptv.Channel c : Iptv.favorites()) if (c.adult) favs.add(c);
        channelRow(App.t(R.string.home_favorites), favs, cols, "fav", 14, v -> openIptv("adultfav", "", App.t(R.string.home_group_mature), false));
        // Adult Sites right after your own rows: yours first (newest first), then the sources'
        List<Sites.Site> sites = new ArrayList<>(Sites.adultCustom());
        for (Sites.Site s : Sites.adultSites()) {
            boolean dup = false;
            for (Sites.Site mine : sites) if (mine.url.equals(s.url) || Sites.hostOf(mine.url).equals(Sites.hostOf(s.url))) dup = true;
            if (!dup) sites.add(s);
        }
        col.addView(heading(App.t(R.string.home_adult_sites), sites.isEmpty() ? "" : String.valueOf(sites.size())));
        if (sites.isEmpty()) col.addView(note(App.t(R.string.home_mature_sites_none)));
        int w = cardW, h = cardH;   // compact site cards (icon and name only), the + first in the same row
        cardW = App.tv ? 158 : 122;
        cardH = App.tv ? 48 : 46;
        LinearLayout siteRowBox = row();
        siteRowBox.addView(addAdultSiteCard());
        boolean moreSites = sites.size() > Sites.ROW_MAX + 2;
        for (Sites.Site s : moreSites ? sites.subList(0, Sites.ROW_MAX) : sites) {
            View card = siteCard(s, true);
            card.setMinimumWidth(dp(App.tv ? 158 : 122));   // the full site name shows: wider when the name needs it
            card.getLayoutParams().width = -2;
            siteRowBox.addView(card);
        }
        if (moreSites) siteRowBox.addView(allCard(Cats.ADULT, sites.size()));
        cardW = w;
        cardH = h;
        List<Iptv.Channel> live = Iptv.list("adultlive", "");
        Map<String, List<Iptv.Channel>> rows = Iptv.adultRows();
        if (live.isEmpty() && rows.isEmpty()) col.addView(note(App.t(Iptv.loading ? R.string.home_loading_channels : R.string.home_mature_none)));
        String liveName = App.t(R.string.home_adult_iptv);
        channelRow(liveName, live, cols, "adult", 14, v -> openIptv("adultlive", "", liveName, false));
        if (!rows.isEmpty()) col.addView(heading(App.t(R.string.home_adult_videos)));
        int vodCols = across(4, 2, 260);   // video rows: fewer, wider tiles
        for (Map.Entry<String, List<Iptv.Channel>> e : rows.entrySet()) {
            String name = e.getKey().isEmpty() ? App.t(R.string.home_adult_others) : e.getKey();
            channelRow(name, e.getValue(), vodCols, "vod", 14, v -> openIptv("adultrow", e.getKey(), name, false));
        }
    }

    /** The 18+ tab's Movies or Series: the sites for them in one row, the mature studios, then the Erotic list as a grid. */
    void matureTitles(String type) {
        List<Sites.Site> sites = Sites.load().get(type.equals("movie") ? Cats.MOVIES : Cats.TV);
        if (sites != null) {
            cardW = App.tv ? 210 : 150;   // the slim site cards of the Movies and TV tabs
            cardH = App.tv ? 62 : 54;
            siteRow(type.equals("movie") ? Cats.MOVIES : Cats.TV, sites);
            cardW = App.tv ? 220 : 156;
            cardH = App.tv ? 92 : 62;
        }
        firstCard = null;   // the remote opens on the first poster, not on a site
        brandRow(App.t(R.string.home_studios), "mature", null);
        col.addView(heading("Erotic"));
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        col.addView(holder);
        loadPage(type, Catalog.EROTIC + type, 0, holder, new Grid(holder, posterCols()), built);
        focusFirst = App.tv && firstCard == null && !skipFocus;
    }

    /** A row of channel tiles under its name and count. The All tile shows from `allFrom` channels up (0: always), when there is somewhere to go. */
    void channelRow(String title, List<Iptv.Channel> list, int cols, String kind, int allFrom, View.OnClickListener all) {
        if (list.isEmpty()) return;
        col.addView(heading(title, String.valueOf(list.size())));
        LinearLayout r = row();
        for (Iptv.Channel c : list.subList(0, Math.min(kind.equals("history") ? list.size() : 14, list.size()))) r.addView(channelCard(c, cols, kind, kind.equals("history") ? null : list));
        if (all == null || list.size() <= allFrom) return;
        TextView more = text(App.t(R.string.home_all_count, list.size()), sp(14, 13), TEXT, true);
        more.setGravity(Gravity.CENTER);
        more.setLayoutParams(cardParams(squareDp(cols), kind.equals("vod") ? squareDp(cols) * 9 / 16 : squareDp(cols)));
        more.setBackground(rounded(CARD, dp(14)));
        focusable(more, dp(14));
        more.setOnClickListener(all);
        r.addView(more);
    }

    /**
     * The viewer's country by category (under its channel row), then every country, then every category, as slim cards: icon, name, how
     * many. A few hundred cards: added a batch at a time as the end of the page comes near, not all on every redraw.
     */
    void iptvGroups(String own) {
        int cols = across(5, 2, 230);
        Map<String, List<Iptv.Channel>> byCat = Iptv.groups("cat"), by = Iptv.groups("country");
        List<Iptv.Channel> mine = by.get(own);
        List<Runnable> adds = new ArrayList<>();
        if (mine != null) {
            Grid local = new Grid(col, cols);
            for (String cat : byCat.keySet()) {   // the categories' own order
                int n = 0;
                for (Iptv.Channel c : mine) if (java.util.Arrays.asList(c.cats).contains(cat)) n++;
                if (n == 0) continue;
                int count = n;
                adds.add(() -> {
                    View card = groupCard(local.cell, Iptv.emoji(cat), groupName(cat), count, "country", own);
                    card.setOnClickListener(v -> startActivity(new Intent(this, IptvActivity.class).putExtra("type", "country").putExtra("key", own)
                        .putExtra("title", own).putExtra("cat", cat)));
                    local.add(card);
                });
            }
        }
        Grid countries = new Grid(col, cols);
        adds.add(() -> col.addView(heading(App.t(R.string.home_countries))));
        if (mine != null) adds.add(() -> countries.add(groupCard(countries.cell, Iptv.flag(own), own, mine.size(), "country", own)));
        for (Map.Entry<String, List<Iptv.Channel>> e : by.entrySet())
            if (!e.getKey().equals(own)) adds.add(() -> countries.add(groupCard(countries.cell, Iptv.flag(e.getKey()), e.getKey(), e.getValue().size(), "country", e.getKey())));
        Grid cats = new Grid(col, cols);
        adds.add(() -> col.addView(heading(App.t(R.string.home_categories))));
        int working = Iptv.working().size();
        if (working > 0) adds.add(() -> cats.add(groupCard(cats.cell, "\u2705", App.t(R.string.home_working_channels), working, "working", "")));
        for (Map.Entry<String, List<Iptv.Channel>> e : byCat.entrySet()) {
            if (e.getKey().equals(Iptv.ADULT_NAME)) continue;   // Mature is not an IPTV category: it lives on the 18+ tab
            adds.add(() -> cats.add(groupCard(cats.cell, Iptv.emoji(e.getKey()), groupName(e.getKey()), e.getValue().size(), "cat", e.getKey())));
        }
        inBatches(adds, 30, built);
    }

    /** Runs `adds` (each puts views at the end of the page) 30 at a time: the next batch once the end of the page comes near. */
    void inBatches(List<Runnable> adds, int batch, int id) {
        for (Runnable r : adds.subList(0, Math.min(batch, adds.size()))) r.run();
        if (adds.size() <= batch) return;
        View end = new View(this);
        col.addView(end, new LinearLayout.LayoutParams(-1, 1));
        whenNear(end, () -> { col.removeView(end); if (id == built) inBatches(adds.subList(batch, adds.size()), batch, id); });
    }

    View groupCard(int w, String icon, String label, int n, String type, String key) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(w, App.tv ? 48 : 46));
        card.setPadding(u(14, 12), 0, u(14, 12), 0);
        card.addView(text(icon, sp(19, 18), TEXT, false));
        TextView name = text(label, sp(14, 13), TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(u(12, 10), 0, dp(8), 0);
        card.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(text(String.valueOf(n), sp(12, 11), MUTED, false));
        card.setBackground(rounded(CARD, dp(12)));
        focusable(card, dp(12));
        card.setTag("g" + type + key);
        if (firstCard == null) firstCard = card;
        card.setOnClickListener(v -> openIptv(type, key, label, false));
        return card;
    }

    /** Tile edge in dp for a row of `cols` square tiles. */
    int squareDp(int cols) {
        int gap = dp(gapDp);
        return Math.round((winW() - 2 * side - gap * (cols - 1)) / (float) cols / getResources().getDisplayMetrics().density) - 1;
    }

    int builtW;   // the window width the tiles were last sized for

    /** The width the page has: the window's, less the rail on a TV. */
    int winW() {
        builtW = getResources().getDisplayMetrics().widthPixels;
        return builtW - (App.tv ? dp(RAIL) : 0);
    }

    /**
     * The phone turned (a fullscreen video, a page in landscape): tiles sized for the old width are drawn again. Coming back from a
     * landscape player, onResume can draw while the window is still landscape, and the turn back to portrait arrives after it.
     */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (builtW != 0 && col != null && getResources().getDisplayMetrics().widthPixels != builtW) build();
    }

    /** Back to Home from any screen in one step: everything above it closes (the position is saved as each one stops). */
    static Runnable holdRun;
    static boolean held;   // a Back hold already sent us Home: the release must not go back one more screen

    /**
     * Holding Back for 3 seconds goes Home from any screen (a remote has no Home button on screen). Call it first in dispatchKeyEvent;
     * true means the key is used up (the release that ends a hold). A normal press is left to the screen.
     */
    static boolean holdBack(Activity a, android.view.KeyEvent e) {
        if (e.getKeyCode() != android.view.KeyEvent.KEYCODE_BACK) return false;
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0 && a.getClass() != Home.class) {
                App.main.removeCallbacks(holdRun);
                held = false;
                holdRun = () -> { held = true; Toast.makeText(App.app, App.t(R.string.home_going), Toast.LENGTH_SHORT).show(); goHome(a); };
                App.main.postDelayed(holdRun, 3000);
            }
            return held;
        }
        App.main.removeCallbacks(holdRun);
        boolean was = held;
        held = false;
        return was;
    }

    static void goHome(Activity a) {
        a.startActivity(new Intent(a, Home.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    /** The floating home button in an adult site or player: back to the app's home on the 18+ tab. */
    static void goMature(Activity a) {
        tab = MATURE;
        a.startActivity(new Intent(a, Home.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("mature", true));
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (i.getBooleanExtra("mature", false)) tab = MATURE;
        if (getClass() == Home.class && openLink(i.getData())) { refreshNav(); build(); }   // the rail too: a link may have shown the 18+ tab
    }

    static final String[] LINK_TABS = {"home", "movies", "tv", "sports", "anime", "iptv", "mature", "settings"};   // by tab

    /**
     * letsplay:// links (and anantplay://, the earlier name), from adb, launchers and other apps (not web pages: the filter is not BROWSABLE). A tab, with its chips:
     * letsplay://movies?lang=Hindi&genre=Action (lang=All for All). A page, opened over Home: letsplay://title/movie/tt1375666
     * (?name=, ?anime=1), letsplay://search?q=batman, letsplay://sites/Movies or letsplay://sites?language=Hindi,
     * letsplay://platform/<id>?kind=series, letsplay://sources, letsplay://downloads. letsplay://mature shows the 18+ tab (as About taps
     * do) and opens it. True when it picked a tab (the caller draws it).
     */
    boolean openLink(Uri u) {
        if (u == null || !("letsplay".equalsIgnoreCase(u.getScheme()) || "anantplay".equalsIgnoreCase(u.getScheme())) || u.getHost() == null) return false;
        String host = u.getHost().toLowerCase(java.util.Locale.ROOT), lang = u.getQueryParameter("lang"), genre = u.getQueryParameter("genre");
        List<String> path = u.getPathSegments();
        int t = java.util.Arrays.asList(LINK_TABS).indexOf(host);
        if (t >= 0) {
            if (lang != null) langs.put(t, lang.equalsIgnoreCase("all") ? "" : lang);
            if (genre != null) genres.put(t, genre.equalsIgnoreCase("all") ? "" : genre);
            if (t == MATURE) App.prefs.edit().putBoolean("adult", true).apply();
            tab = t;
            return true;
        }
        Intent i = null;
        switch (host) {
            case "title":
                if (path.size() >= 2) i = new Intent(this, TitleActivity.class).putExtra("type", path.get(0)).putExtra("id", path.get(1))
                    .putExtra("name", u.getQueryParameter("name")).putExtra("anime", "1".equals(u.getQueryParameter("anime")));
                break;
            case "search": i = new Intent(this, SearchActivity.class).putExtra("q", u.getQueryParameter("q")); break;
            case "sites":
                String language = u.getQueryParameter("language");
                for (String c : Cats.ORDER) if (!path.isEmpty() && c.equalsIgnoreCase(path.get(0))) i = new Intent(this, CategoryActivity.class).putExtra("category", c);
                if (language != null) i = new Intent(this, CategoryActivity.class).putExtra("language", language);
                break;
            case "platform": if (!path.isEmpty()) i = new Intent(this, PlatformActivity.class).putExtra("platform", path.get(0)).putExtra("kind", u.getQueryParameter("kind")); break;
            case "sources": i = new Intent(this, SourcesActivity.class); break;
            case "downloads": i = new Intent(this, DownloadsActivity.class); break;
        }
        if (i != null) startActivity(i);
        return false;
    }

    View channelCard(Iptv.Channel c, int cols, String row) {
        return channelCard(c, cols, row, null);
    }

    /** `from`: the row's whole list, what the player's Channels strip and +/- go through (null: the channel's category). */
    View channelCard(Iptv.Channel c, int cols, String row, List<Iptv.Channel> from) {
        boolean vod = row.equals("vod");   // a video list's group row: wide tile, cover fills it (no margins)
        int px = dp(squareDp(cols));
        View t = channelTile(c, null, px, vod);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px, vod ? px * 9 / 16 : px);
        lp.setMargins(0, 0, dp(gapDp), 0);
        t.setLayoutParams(lp);
        focusable(t, dp(14));
        t.setTag("c" + c.url);
        if (firstCard == null) firstCard = t;
        t.setOnClickListener(v -> Iptv.play(this, c, from));
        // Hold OK (or press Menu): take it off this row, or star it
        onHold(t, v -> {
            List<String> items = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            if (row.equals("history")) { items.add(App.t(R.string.home_remove_continue)); actions.add(() -> Iptv.removeFromHistory(c.url)); }
            if (row.equals("working")) { items.add(App.t(R.string.home_remove_working)); actions.add(() -> Iptv.forgetWorking(c.url)); }
            items.add(App.t(Iptv.isFavorite(c) ? R.string.home_remove_favorite : R.string.home_add_favorite));
            actions.add(() -> Iptv.toggleFavorite(c));
            new Popup(this).setTitle(c.name).setItems(items.toArray(new String[0]), (d, i) -> { actions.get(i).run(); build(); }).show();
            return true;
        });
        return t;
    }

    /** A square channel tile: logo (or its first letter) over the name and group. Reused by the channel grid. */
    View channelTile(Iptv.Channel c, View reuse, int size) {
        return channelTile(c, reuse, size, false);
    }

    /**
     * `vod`: a video tile (wide, made by the caller): the cover fills the whole tile edge to edge, no padding
     * or letterbox margins, and the name sits on a dark fade at the bottom. Channels keep the square tile above.
     */
    View channelTile(Iptv.Channel c, View reuse, int size, boolean vod) {
        FrameLayout t, box;
        LinearLayout info;
        TextView letter, name, sub;
        ImageView logo;
        if (reuse == null) {
            t = new FrameLayout(this);
            t.setBackground(rounded(CARD, dp(14)));
            box = new FrameLayout(this);
            letter = text("", sp(26, 24), MUTED, true);
            letter.setGravity(Gravity.CENTER);
            box.addView(letter, new FrameLayout.LayoutParams(-1, -1));
            logo = new ImageView(this);
            logo.setScaleType(vod ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            if (!vod) logo.setPadding(dp(14), dp(12), dp(14), dp(4));
            box.addView(logo, new FrameLayout.LayoutParams(-1, -1));
            if (vod) {
                t.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(14)); }
                });
                t.setClipToOutline(true);   // the cover is cropped square inside the tile's rounded corners
            }
            t.addView(box, new FrameLayout.LayoutParams(-1, vod ? -1 : size * 11 / 20, Gravity.TOP));
            info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setGravity(Gravity.CENTER_HORIZONTAL);
            info.setPadding(dp(8), 0, dp(8), dp(8));
            name = text("", sp(14, 12), TEXT, true);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            sub = text("", sp(11, 10), MUTED, false);
            sub.setSingleLine();
            sub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            info.addView(sub);
            if (vod) {
                info.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xB3000000}));
                info.setPadding(dp(10), dp(20), dp(10), dp(8));
            info.setGravity(Gravity.START);   // a video: name and kind both on the left
            name.setGravity(Gravity.START);
                t.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
            } else t.addView(info, new FrameLayout.LayoutParams(-1, size * 9 / 20, Gravity.BOTTOM));
        } else {
            t = (FrameLayout) reuse;
            box = (FrameLayout) t.getChildAt(0);
            letter = (TextView) box.getChildAt(0);
            logo = (ImageView) box.getChildAt(1);
            info = (LinearLayout) t.getChildAt(1);
            name = (TextView) info.getChildAt(0);
            sub = (TextView) info.getChildAt(1);
            logo.setScaleType(vod ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            logo.setPadding(vod ? 0 : dp(14), vod ? 0 : dp(12), vod ? 0 : dp(14), vod ? 0 : dp(4));
        }
        box.setBackground(rounded(vod ? 0 : CARD_HI, dp(14)));   // logos sit on one quiet tone, not a colour per channel (a cover fills a video tile)
        letter.setText(c.name.substring(0, 1).toUpperCase(java.util.Locale.ROOT));
        letter.setVisibility(View.VISIBLE);
        logo.setImageDrawable(null);
        logo.setTag(null);
        if (c.logo.startsWith("http")) loadImage(logo, c.logo, letter, 200);
        String top = c.name;
        if (vod && top.startsWith("[")) { int end = top.indexOf(']'); if (end > 0) top = top.substring(end + 1).trim(); }   // the studio is the row's name here
        name.setText((Iptv.isFavorite(c) ? "\u2665 " : "") + top);
        name.setTextColor(vod ? Color.WHITE : TEXT);   // on the fade over a cover, or on the card tone
        List<String> cats = new ArrayList<>();
        for (String k : c.cats) cats.add(groupName(k));
        StringBuilder s = new StringBuilder(TextUtils.join(", ", cats));
        if (c.adult) s = new StringBuilder(Iptv.adultLive(c) || Iptv.adultRow(c).isEmpty() ? c.source : Iptv.adultRow(c));   // adult: a video's kind or studio, a channel's list
        else if (c.cats[0].equals(Iptv.MINE) && !c.group.isEmpty()) s = new StringBuilder(groupName(c.group));   // your own playlists: their own group names
        else if (!c.country.isEmpty()) s.append("  \u00B7  ").append(c.country);
        sub.setText(s);
        return t;
    }

    /** IPTV group keys the app makes up itself, in the viewer's language (the key stays English); playlist group names pass through. */
    static String groupName(String key) {
        switch (key) {
            case Iptv.ADULT_NAME: return App.t(R.string.home_group_mature);
            case Iptv.MINE: return App.t(R.string.home_group_my_playlists);
            case Iptv.STREAMS: return App.t(R.string.home_my_streams);
            case "Other": return App.t(R.string.home_group_other);
            case "Live": return App.t(R.string.home_group_live);
            default: return key;
        }
    }

    /** Ask for an M3U link and a name, download it, and give its channels their own row on the IPTV tab. */
    void addPlaylistDialog() {
        EditText in = WebActivity.field(this, "https://example.com/playlist.m3u", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText name = WebActivity.field(this, App.t(R.string.home_playlist_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        TextView stalker = chip(null);   // the dialog's three buttons are taken: Stalker sits under the fields
        stalker.setText(App.t(R.string.stalker_button));
        AlertDialog dlg = new Popup(this).setTitle(App.t(R.string.home_add_playlist_title)).setMessage(App.t(R.string.home_add_playlist_msg)).setView(WebActivity.box(this, in, name, stalker))
            .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                String url = in.getText().toString().trim(), label = name.getText().toString();
                if (url.isEmpty()) return;
                toast(App.t(R.string.home_downloading_playlist));
                Warp.whenSettled(() -> App.io.execute(() -> {
                    String err = Iptv.addPlaylist(url, label);
                    runOnUiThread(() -> {
                        toast(err == null ? App.t(R.string.home_added_iptv) : err);
                        build();
                    });
                    if (err == null) Iptv.sweep();
                }));
            })
            .setNeutralButton(App.t(R.string.home_xtream_login), (d, w) -> xtreamDialog())
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        stalker.setOnClickListener(v -> { dlg.dismiss(); stalkerDialog(); });
    }

    /** A Stalker (Ministra) portal: its address and the MAC address the provider registered. Its live channels get their own row. */
    void stalkerDialog() {
        EditText name = WebActivity.field(this, App.t(R.string.home_xtream_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText portal = WebActivity.field(this, App.t(R.string.stalker_portal_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText mac = WebActivity.field(this, App.t(R.string.stalker_mac_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        mac.setText("00:1A:79:");   // MAG boxes' prefix, which most providers register
        AlertDialog dlg = new Popup(this).setTitle(App.t(R.string.stalker_title)).setMessage(App.t(R.string.stalker_msg))
            .setView(WebActivity.box(this, name, portal, mac))
            .setPositiveButton(App.t(R.string.home_add), null)
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        // Set here so a wrong MAC keeps the dialog (and what was typed) open
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (portal.getText().toString().trim().isEmpty()) { portal.requestFocus(); return; }
            String url = Stalker.account(portal.getText().toString(), mac.getText().toString());
            if (url == null) { mac.setError(App.t(R.string.stalker_bad_mac)); mac.requestFocus(); return; }
            dlg.dismiss();
            toast(App.t(R.string.home_signing_in));
            Warp.whenSettled(() -> App.io.execute(() -> {
                String err = Iptv.addPlaylist(url, name.getText().toString());
                runOnUiThread(() -> {
                    toast(err == null ? App.t(R.string.home_channels_added) : err);
                    build();
                });
            }));
        });
    }

    /** The DNS servers WARP asks first for Cloudflare's sign-up address (a network that blocks DNS: type your ISP's, from the router). */
    void warpDnsDialog() {
        EditText field = WebActivity.field(this, App.t(R.string.warp_dns_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setText(App.prefs.getString("warpDns", ""));
        new Popup(this).setTitle(App.t(R.string.warp_dns_title)).setMessage(App.t(R.string.warp_dns_msg))
            .setView(WebActivity.box(this, field))
            .setPositiveButton(App.t(R.string.warp_dns_save), (d, w) -> saveWarpDns(field.getText().toString()))
            .setNeutralButton(App.t(R.string.warp_dns_auto), (d, w) -> saveWarpDns(""))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    /** Keeps only valid-looking IPv4/IPv6 addresses, then starts WARP again with them (when it is switched on). */
    void saveWarpDns(String typed) {
        StringBuilder ok = new StringBuilder();
        for (String ip : typed.split("[,;\\s]+")) if (ip.matches("[0-9a-fA-F:.]{3,45}") && (ip.contains(".") || ip.contains(":"))) ok.append(ok.length() > 0 ? "," : "").append(ip);
        App.prefs.edit().putString("warpDns", ok.toString()).apply();
        if (App.prefs.getBoolean("warp", true)) { Warp.stop(); Warp.start(); }
        build();
    }

    /** An IPTV provider's Xtream Codes login (server, username, password): its live channels get their own row. */
    void xtreamDialog() {
        EditText name = WebActivity.field(this, App.t(R.string.home_xtream_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText server = WebActivity.field(this, App.t(R.string.home_xtream_server_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = WebActivity.field(this, App.t(R.string.home_username), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pass = WebActivity.field(this, App.t(R.string.home_password), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new Popup(this).setTitle(App.t(R.string.home_xtream_login)).setMessage(App.t(R.string.home_xtream_msg))
            .setView(WebActivity.box(this, name, server, user, pass))
            .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                if (server.getText().toString().trim().isEmpty() || user.getText().toString().trim().isEmpty()) return;
                String url = Iptv.xtreamUrl(server.getText().toString(), user.getText().toString(), pass.getText().toString());
                toast(App.t(R.string.home_signing_in));
                Warp.whenSettled(() -> App.io.execute(() -> {
                    String err = Iptv.addPlaylist(url, name.getText().toString());
                    runOnUiThread(() -> {
                        toast(err == null ? App.t(R.string.home_channels_added) : err);
                        build();
                    });
                }));
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    void openIptv(String type, String key, String title, boolean typing) {
        openIptv(type, key, title, typing, false);
    }

    void openIptv(String type, String key, String title, boolean typing, boolean voice) {
        startActivity(new Intent(this, IptvActivity.class).putExtra("type", type).putExtra("key", key).putExtra("title", title).putExtra("typing", typing).putExtra("voice", voice));
    }

    /** One line: a newer version exists, with Install and Later. */
    View updateLine(String version) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(u(18, 14), u(6, 4), u(8, 6), u(6, 4));
        line.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        line.setLayoutParams(lp);
        line.addView(text(App.t(R.string.home_update_available, version), sp(15, 13), TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView install = chip(null);
        TextView news = chip(v -> whatsNew(version, () -> { if (install.isEnabled()) install.performClick(); }));
        news.setText(App.t(R.string.home_whats_new));
        install.setText(App.t(R.string.home_install));
        install.setBackground(rounded(ACCENT, dp(22)));
        java.util.function.Consumer<String> progress = status -> {
            boolean failed = status.startsWith(App.t(R.string.update_failed, ""));
            install.setText(failed ? App.t(R.string.home_install) : status);
            install.setEnabled(failed);
            if (failed) toast(status);
        };
        if (Update.installing) { install.setEnabled(false); Update.watch(progress); }   // rebuilt mid-download: this button carries on showing it
        install.setOnClickListener(v -> {
            install.setEnabled(false);
            Update.install(progress);
        });
        TextView later = chip(v -> { Update.skip(version); build(); });
        later.setText(App.t(R.string.home_later));
        later.setTextColor(MUTED);
        if (!Update.notes().isEmpty()) line.addView(news);
        line.addView(install);
        line.addView(later);
        if (firstCard == null) firstCard = install;
        return line;
    }

    void settingsTab() {
        single(R.drawable.ic_folder);   // first: where the sites and channels come from
        TextView sourcesValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_folder, App.t(R.string.sources_title), App.t(R.string.sources_settings_help), sourcesValue, v -> openSources()));
        int nSources = 0;
        for (Sources.Source src : Sources.added()) if (!src.adult || Iptv.adultShown()) nSources++;   // 18+ ones only count once they show
        sourcesValue.setText(nSources == 0 ? App.t(R.string.home_none) : App.t(R.string.sources_count, nSources));
        sourcesValue.setTextColor(nSources == 0 ? ACCENT : GREEN);
        single(R.drawable.ic_home);
        TextView regionValue = new TextView(this);
        regionValue.setTag(PICK);
        secBox.addView(settingRow(R.drawable.ic_home, App.t(R.string.home_region), App.t(R.string.home_region_help), regionValue, v -> regionDialog()));
        String region = App.region();
        boolean local = Catalog.languages(region).length > 0;
        regionValue.setText(local ? new java.util.Locale("", region).getDisplayCountry() : App.t(App.prefs.getString("region", "").equals("-") ? R.string.home_off : R.string.warp_dns_auto));
        regionValue.setTextColor(local ? GREEN : MUTED);
        single(R.drawable.ic_movie);
        TextView aioValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_movie, "AIOMetadata", App.t(R.string.aio_help), aioValue, v -> Aio.edit(this, this::rebuild)));
        aioValue.setText(Aio.host());
        aioValue.setTextColor(Aio.own().isEmpty() ? MUTED : GREEN);
        single(R.drawable.ic_sparkle);
        TextView glassValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_sparkle, App.t(R.string.home_glass), App.t(Glass.can() ? R.string.home_glass_help : R.string.home_glass_old), glassValue, v -> {
            if (!Glass.can()) return;
            App.prefs.edit().putString(Glass.PREF, Glass.on(this) ? "off" : "on").apply();
            refreshNav();
            v.requestFocus();   // taken out of the window for a moment with the page: the remote stays on this row
            rebuild();
        }));
        glassValue.setText(App.t(Glass.on(this) ? R.string.home_on : R.string.home_off));
        section(App.t(R.string.home_connection), R.drawable.ic_shield);
        warpValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_shield_check, "WARP", App.t(R.string.home_warp_help), warpValue, v -> toggleWarp()));
        TextView dnsValue = new TextView(this);
        String savedDns = App.prefs.getString("warpDns", "");
        secBox.addView(settingRow(R.drawable.ic_p_servers, App.t(R.string.warp_dns_title), App.t(R.string.warp_dns_help), dnsValue, v -> warpDnsDialog()));
        dnsValue.setText(savedDns.isEmpty() ? App.t(R.string.warp_dns_auto) : savedDns);
        dnsValue.setTextColor(savedDns.isEmpty() ? MUTED : GREEN);
        adValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_block, App.t(R.string.home_ad_block), App.t(R.string.home_ad_block_help), adValue, v -> {
            App.prefs.edit().putBoolean("adblock", !AdBlock.enabled()).apply();
            updateChips();
        }));
        if (App.tv) {
            // Casts from phones open the player by themselves only with "Display over other apps" (Android blocks a closed app otherwise)
            TextView castValue = new TextView(this);
            boolean ready = Cast.canOpen(this);
            secBox.addView(settingRow(R.drawable.ic_p_cast, App.t(R.string.home_cast_title), App.t(ready ? R.string.home_cast_help_ready : R.string.home_cast_help_allow, Cast.tvName(this)), castValue, v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                }
            }));
            castValue.setText(App.t(ready ? R.string.home_ready : R.string.home_allow));
            castValue.setTextColor(ready ? GREEN : ACCENT);
        }
        TextView urlValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_address_bar), App.t(App.tv ? R.string.home_address_bar_help_tv : R.string.home_address_bar_help_phone), urlValue, v -> {
            App.prefs.edit().putBoolean("urlbar", !App.prefs.getBoolean("urlbar", false)).apply();
            rebuild();
        }));
        urlValue.setText(App.t(App.prefs.getBoolean("urlbar", false) ? R.string.home_on : R.string.home_off));
        urlValue.setTextColor(App.prefs.getBoolean("urlbar", false) ? GREEN : MUTED);
        if (App.tv) {
            TextView cursor = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_cursor, App.t(R.string.home_cursor_on_sites), App.t(R.string.home_cursor_help), cursor, v -> {
                App.prefs.edit().putBoolean("pointer", !App.prefs.getBoolean("pointer", false)).apply();
                rebuild();
            }));
            boolean on = App.prefs.getBoolean("pointer", false);
            cursor.setText(App.t(on ? R.string.home_on : R.string.home_off));
            cursor.setTextColor(on ? GREEN : MUTED);
            TextView lookValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_sparkle, App.t(R.string.home_cursor_look), App.t(R.string.home_cursor_look_help), lookValue, v -> {
                String[] items = new String[Pointer.LOOKS.length];
                for (int i = 0; i < items.length; i++)
                    items[i] = Pointer.lookIcon(i) + "   " + Pointer.lookLabel(i) + (Pointer.LOOKS[i].equals(Pointer.look()) ? "  \u2713" : "");
                new Popup(this).setTitle(App.t(R.string.home_cursor_look)).setItems(items, (d, i) -> {
                    App.prefs.edit().putString("cursorLook", Pointer.LOOKS[i]).apply();
                    rebuild();
                }).show();
            }));
            lookValue.setText(Pointer.lookName());
            lookValue.setTextColor(TEXT);
            TextView sizeValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_p_zoom, App.t(R.string.home_cursor_size), App.t(R.string.home_cursor_size_help), sizeValue, v -> {
                int next = Pointer.SIZES[0];
                for (int i = 0; i < Pointer.SIZES.length - 1; i++) if (Pointer.SIZES[i] == Pointer.size()) next = Pointer.SIZES[i + 1];
                App.prefs.edit().putInt("cursorSize", next).apply();
                sizeValue.setText(next + "%");
            }));
            sizeValue.setText(Pointer.size() + "%");
            sizeValue.setTextColor(TEXT);
        }
        secBox.addView(settingRow(R.drawable.ic_info, App.t(R.string.home_warp_log), App.t(R.string.home_warp_log_help), null, v -> warpLog()));

        section(App.t(R.string.home_your_data), R.drawable.ic_delete);
        List<Sites.Site> favs = Sites.favorites();
        secBox.addView(settingRow(R.drawable.ic_heart, App.t(R.string.home_clear_favorites), App.t(favs.size() == 1 ? R.string.home_sites_one : R.string.home_sites_many, favs.size()), null, v -> confirmClearFavorites(favs.size())));
        int seen = History.list().size();
        secBox.addView(settingRow(R.drawable.ic_p_replay, App.t(R.string.home_clear_history), App.t(seen == 1 ? R.string.home_history_count_one : R.string.home_history_count_many, seen), null, v ->
            confirm(App.t(R.string.home_clear_history_title), App.t(R.string.home_clear_history_msg), App.t(R.string.home_clear), () -> { History.save(new ArrayList<>()); rebuild(); toast(App.t(R.string.home_history_cleared)); })));
        int searched = SearchActivity.recent().size();
        secBox.addView(settingRow(R.drawable.ic_search, App.t(R.string.home_clear_searches), App.t(R.string.home_searches_count, searched), null, v ->
            confirm(App.t(R.string.home_clear_searches) + "?", App.t(R.string.home_clear_searches_msg), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("searches").apply(); rebuild(); toast(App.t(R.string.home_searches_cleared)); })));
        int watched = Iptv.history().size();
        secBox.addView(settingRow(R.drawable.ic_live, App.t(R.string.home_clear_iptv_history), App.t(watched == 1 ? R.string.home_iptv_history_count_one : R.string.home_iptv_history_count_many, watched), null, v ->
            confirm(App.t(R.string.home_clear_iptv_history_title), App.t(R.string.home_clear_iptv_history_msg), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("iptvhist").apply(); rebuild(); toast(App.t(R.string.home_iptv_history_cleared)); })));
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_clear_web), App.t(R.string.home_clear_web_help), null, v ->
            confirm(App.t(R.string.home_clear_web) + "?", App.t(R.string.home_clear_web_help), App.t(R.string.home_clear), this::clearWebData)));
        int listed = Catalog.mine().size();
        secBox.addView(settingRow(R.drawable.ic_movie, App.t(R.string.home_clear_mylist), App.t(listed == 1 ? R.string.home_titles_one : R.string.home_titles_many, listed), null, v ->
            confirm(App.t(R.string.home_clear_mylist_title), App.t(R.string.home_clear_mylist_msg, listed), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("mylist").apply(); rebuild(); toast(App.t(R.string.home_mylist_cleared)); })));

        section("IPTV", R.drawable.ic_live);
        // Nothing about 18+ here: the tab is hidden, and only the guide says how to show it
        secBox.addView(settingRow(R.drawable.ic_add, App.t(R.string.home_add_playlist_title), App.t(R.string.home_add_playlist_help), null, v -> addPlaylistDialog()));
        for (String url : Iptv.mine()) {
            int n = Iptv.parse(Iptv.read(Iptv.mineFile(url)), false).size();
            String name = Iptv.playlistName(url);
            secBox.addView(settingRow(R.drawable.ic_live, name, App.t(n == 1 ? R.string.home_playlist_channels_one : R.string.home_playlist_channels_many, n), null, v ->
                confirm(App.t(R.string.home_remove_playlist_title), name, App.t(R.string.home_remove), () -> { Iptv.removePlaylist(url); rebuild(); toast(App.t(R.string.home_playlist_removed)); })));
        }
        TextView deadValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_close, App.t(R.string.home_hide_offline), App.t(R.string.home_hide_offline_help), deadValue, v -> {
            App.prefs.edit().putBoolean("hideDead", !Iptv.hideDead()).apply();
            rebuild();
        }));
        deadValue.setText(App.t(Iptv.hideDead() ? R.string.home_on : R.string.home_off));
        deadValue.setTextColor(Iptv.hideDead() ? GREEN : MUTED);
        View check = settingRow(R.drawable.ic_refresh, App.t(R.string.home_check_channels), Iptv.sweeping ? App.t(R.string.home_checking_progress, Iptv.sweepDone, Iptv.sweepTotal) : "\u2026", null, v -> {
            if (Iptv.sweeping) { toast(App.t(R.string.home_already_checking)); return; }
            Iptv.health.clear();
            toast(App.t(R.string.home_checking_background));
            Iptv.sweep();
        });
        secBox.addView(check);
        if (!Iptv.sweeping) {   // the count parses every channel list the first time: off the main thread (5 s on a slow TV)
            TextView help = check.findViewWithTag("help");
            final int id = built;
            App.io.execute(() -> { int dead = Iptv.deadCount(); runOnUiThread(() -> { if (id == built) help.setText(App.t(R.string.home_offline_now, dead)); }); });
        }
        secBox.addView(settingRow(R.drawable.ic_download, App.t(R.string.home_refresh_iptv), App.t(R.string.home_refresh_iptv_help), null, v -> {
            toast(App.t(R.string.home_downloading_channels));
            App.io.execute(() -> {
                boolean ok = Iptv.refresh();
                runOnUiThread(() -> toast(App.t(ok ? R.string.home_channels_updated : R.string.home_github_offline_warp)));
            });
        }));

        section(App.t(R.string.home_player), R.drawable.ic_pb_play);
        TextView nativeValue = new TextView(this);
        boolean nat = App.prefs.getBoolean("native", true);
        secBox.addView(settingRow(R.drawable.ic_pb_play, App.t(R.string.home_native_player), App.t(R.string.home_native_player_help), nativeValue, v -> {
            App.prefs.edit().putBoolean("native", !App.prefs.getBoolean("native", true)).apply();
            rebuild();
        }));
        nativeValue.setText(App.t(nat ? R.string.home_on : R.string.home_off));
        nativeValue.setTextColor(nat ? GREEN : MUTED);
        TextView subValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_subs, App.t(R.string.home_subtitles), App.t(R.string.home_subtitles_help), subValue, v ->
            Subs.panel(this, false, () -> subValue.setText(Subs.sizeLabel() + " \u00B7 " + Subs.offsetLabel()), this::rebuild)));
        subValue.setText(Subs.sizeLabel() + " \u00B7 " + Subs.offsetLabel());
        subValue.setTextColor(Subs.size() == 100 && Subs.offset() == 0 && Subs.background() == 50 && Subs.colorIndex() == 0 ? MUTED : GREEN);
        TextView qualityValue = new TextView(this);
        int cap = App.prefs.getInt("maxQuality", 0);
        secBox.addView(settingRow(R.drawable.ic_p_quality, App.t(R.string.home_max_quality), App.t(R.string.home_max_quality_help), qualityValue, v -> qualityDialog()));
        qualityValue.setText(cap == 0 ? App.t(R.string.home_auto_value, PlayerActivity.heightLabel(PlayerActivity.autoMaxHeight(this))) : PlayerActivity.heightLabel(cap));
        qualityValue.setTextColor(cap == 0 ? MUTED : GREEN);
        TextView modeValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_quality, App.t(R.string.player_qmode), App.t(R.string.home_qmode_help), modeValue, v -> {
            String[] names = new String[PlayerActivity.QUALITY_MODES.length];
            for (int i = 0; i < names.length; i++) names[i] = App.t(PlayerActivity.QUALITY_MODES[i]) + (i == PlayerActivity.qualityModeNow() ? "  \u2713" : "");
            new Popup(this).setTitle(App.t(R.string.player_qmode)).setItems(names, (d, i) -> {
                App.prefs.edit().putInt("qualityMode", i).apply();
                rebuild();
            }).show();
        }));
        modeValue.setText(App.t(PlayerActivity.QUALITY_MODES[PlayerActivity.qualityModeNow()]));
        modeValue.setTextColor(PlayerActivity.qualityModeNow() == 0 ? MUTED : GREEN);
        TextView audioValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_audio, App.t(R.string.home_audio_language), App.t(R.string.home_audio_language_help), audioValue, v -> audioLanguageDialog()));
        audioValue.setText(audioLanguageName(App.prefs.getString("audioLang", "")));
        audioValue.setTextColor(App.prefs.getString("audioLang", "").isEmpty() ? MUTED : GREEN);
        if (!App.tv) {   // a TV has no touch
            TextView swipeValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_p_sun, App.t(R.string.home_swipe_controls), App.t(R.string.home_swipe_controls_help), swipeValue, v -> {
                App.prefs.edit().putBoolean("swipeControls", !PlayerActivity.swipeOn()).apply();
                rebuild();
            }));
            swipeValue.setText(App.t(PlayerActivity.swipeOn() ? R.string.home_on : R.string.home_off));
            swipeValue.setTextColor(PlayerActivity.swipeOn() ? GREEN : MUTED);
        }
        TextView boostValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_volume, App.t(R.string.home_volume_boost), App.t(R.string.home_volume_boost_help), boostValue, v -> audioPanel()));
        boostValue.setText(PlayerActivity.boostLabel(PlayerActivity.boostDb()));
        boostValue.setTextColor(PlayerActivity.boostDb() == 0 ? MUTED : GREEN);
        TextView voiceValue = new TextView(this);
        voiceValue.setTag(PICK);
        secBox.addView(settingRow(R.drawable.ic_p_voice, App.t(R.string.home_dialog_boost), App.t(R.string.home_dialog_boost_help), voiceValue, v -> audioPanel()));
        voiceValue.setText(PlayerActivity.dialogLevel() == 0 ? App.t(R.string.home_off) : String.valueOf(PlayerActivity.dialogLevel()));
        voiceValue.setTextColor(PlayerActivity.dialogLevel() == 0 ? MUTED : GREEN);
        TextView autoSub = new TextView(this);
        autoSub.setTag(PICK);
        secBox.addView(settingRow(R.drawable.ic_p_language, App.t(R.string.home_auto_subs), App.t(R.string.home_auto_subs_help, Subs.language(Subs.preferred())), autoSub, v -> subLanguageDialog()));
        autoSub.setText(Subs.auto() ? Subs.language(Subs.preferred()) : App.t(R.string.home_off));
        autoSub.setTextColor(Subs.auto() ? GREEN : MUTED);
        TextView addonValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_subs, App.t(R.string.subs_addon), App.t(R.string.subs_addon_help), addonValue, v ->
            Subs.editAddonUrl(this, u -> { App.prefs.edit().putString("subAddonUrl", u).apply(); rebuild(); })));
        addonValue.setText(Subs.addonLabel());
        addonValue.setTextColor(Subs.addonUrl().isEmpty() ? MUTED : GREEN);
        String[][] keys = {{"subdlKey", App.t(R.string.subs_subdl), App.t(R.string.subs_subdl_help)}, {"subsourceKey", App.t(R.string.subs_subsource), App.t(R.string.subs_subsource_help)}};
        for (String[] k : keys) {
            TextView keyValue = new TextView(this);
            keyValue.setTag(PICK);
            secBox.addView(settingRow(R.drawable.ic_p_subs, k[1], k[2], keyValue, v -> Subs.editKey(this, k[1], k[0], this::rebuild)));
            keyValue.setText(App.t(Subs.key(k[0]).isEmpty() ? R.string.home_off : R.string.subs_key_added));
            keyValue.setTextColor(Subs.key(k[0]).isEmpty() ? MUTED : GREEN);
        }
        TextView autoSkip = new TextView(this);
        boolean skipOn = App.prefs.getBoolean("autoSkip", false);
        secBox.addView(settingRow(R.drawable.ic_p_next, App.t(R.string.home_auto_skip), App.t(R.string.home_auto_skip_help), autoSkip, v -> {
            App.prefs.edit().putBoolean("autoSkip", !skipOn).apply();
            rebuild();
        }));
        autoSkip.setText(App.t(skipOn ? R.string.home_on : R.string.home_off));
        autoSkip.setTextColor(skipOn ? GREEN : MUTED);
        TextView simklValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_movie, "Simkl", App.t(R.string.home_simkl_help), simklValue, v -> {
            if (Simkl.signedIn()) confirm(App.t(R.string.home_simkl_disconnect_title), App.t(R.string.home_simkl_disconnect_msg), App.t(R.string.home_disconnect), () -> { Simkl.signOut(); rebuild(); });
            else simklDialog();
        }));
        simklValue.setText(App.t(Simkl.signedIn() ? R.string.home_connected : R.string.home_connect));
        simklValue.setTextColor(Simkl.signedIn() ? GREEN : ACCENT);
        TextView ppValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_tv, "PunchPlay", App.t(R.string.punchplay_help), ppValue, v -> {
            if (PunchPlay.signedIn()) confirm(App.t(R.string.punchplay_disconnect_title), App.t(R.string.punchplay_disconnect_msg), App.t(R.string.home_disconnect), () -> { PunchPlay.signOut(); rebuild(); });
            else punchPlayDialog();
        }));
        ppValue.setText(App.t(PunchPlay.signedIn() ? R.string.home_connected : R.string.home_connect));
        ppValue.setTextColor(PunchPlay.signedIn() ? GREEN : ACCENT);
        // a tracker with no client id yet (not registered) has no row
        TextView traktValue = new TextView(this);
        if (!Trakt.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "Trakt", App.t(R.string.trakt_help), traktValue, v -> {
            if (Trakt.signedIn()) confirm(App.t(R.string.trakt_disconnect_title), App.t(R.string.trakt_disconnect_msg), App.t(R.string.home_disconnect), () -> { Trakt.signOut(); rebuild(); });
            else traktDialog();
        }));
        traktValue.setText(App.t(Trakt.signedIn() ? R.string.home_connected : R.string.home_connect));
        traktValue.setTextColor(Trakt.signedIn() ? GREEN : ACCENT);
        TextView aniValue = new TextView(this);
        if (!AniList.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "AniList", App.t(R.string.anilist_help), aniValue, v -> {
            if (AniList.signedIn()) confirm(App.t(R.string.anilist_disconnect_title), App.t(R.string.anilist_disconnect_msg), App.t(R.string.home_disconnect), () -> { AniList.signOut(); rebuild(); });
            else signIn(AniList.LOGIN, AniList.REDIRECT, REQ_ANILIST);
        }));
        aniValue.setText(App.t(AniList.signedIn() ? R.string.home_connected : R.string.home_connect));
        aniValue.setTextColor(AniList.signedIn() ? GREEN : ACCENT);
        TextView malValue = new TextView(this);
        if (!Mal.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "MyAnimeList", App.t(R.string.mal_help), malValue, v -> {
            if (Mal.signedIn()) confirm(App.t(R.string.mal_disconnect_title), App.t(R.string.mal_disconnect_msg), App.t(R.string.home_disconnect), () -> { Mal.signOut(); rebuild(); });
            else signIn(Mal.loginUrl(), Mal.REDIRECT, REQ_MAL);
        }));
        malValue.setText(App.t(Mal.signedIn() ? R.string.home_connected : R.string.home_connect));
        malValue.setTextColor(Mal.signedIn() ? GREEN : ACCENT);

        section(App.t(R.string.dl_title), R.drawable.ic_download);
        TextView dlValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_download, App.t(R.string.dl_open_settings), App.t(R.string.dl_open_help), dlValue, v -> startActivity(new Intent(this, DownloadsActivity.class))));
        int dlRunning = Downloads.active();
        dlValue.setText(dlRunning > 0 ? App.t(R.string.dl_active_count, dlRunning) : String.valueOf(Downloads.list().size()));
        dlValue.setTextColor(dlRunning > 0 ? GREEN : MUTED);
        TextView connValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_speed, App.t(R.string.dl_connections), App.t(R.string.dl_connections_help), connValue, v -> connectionsPanel()));
        connValue.setText(String.valueOf(Downloads.connections()));
        connValue.setTextColor(TEXT);
        TextView folderValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_folder, App.t(R.string.dl_folder), App.t(R.string.dl_folder_help), folderValue, v -> folderDialog()));
        folderValue.setText(Downloads.folderPath());
        folderValue.setTextColor(TEXT);

        section(App.t(R.string.home_updates), R.drawable.ic_refresh);
        String newer = Update.latest();
        TextView updValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_refresh, App.t(R.string.home_check_updates), App.t(R.string.home_check_updates_help, Update.installed()), updValue, v -> checkUpdate(updValue)));
        updValue.setText(newer.isEmpty() ? App.t(R.string.home_up_to_date) : App.t(R.string.home_version_available, newer));
        updValue.setTextColor(newer.isEmpty() ? MUTED : GREEN);
        if (Update.installing) Update.watch(updValue::setText);
        TextView autoValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_restart, App.t(R.string.home_check_at_start), App.t(R.string.home_check_at_start_help), autoValue, v -> {
            App.prefs.edit().putBoolean("updateCheck", !Update.auto()).apply();
            rebuild();
        }));
        autoValue.setText(App.t(Update.auto() ? R.string.home_on : R.string.home_off));
        autoValue.setTextColor(Update.auto() ? GREEN : MUTED);

        section(App.t(R.string.home_sites), R.drawable.ic_language);
        secBox.addView(settingRow(R.drawable.ic_add, App.t(R.string.home_add_site), App.t(R.string.home_add_site_help), null, v -> addSiteDialog()));
        TextView catsValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_movie, App.t(R.string.home_loading_screen), App.t(R.string.home_loading_screen_help), catsValue, v -> {
            App.prefs.edit().putBoolean("cats", !App.prefs.getBoolean("cats", false)).apply();
            GifView.prefetch();
            rebuild();
        }));
        boolean cats = App.prefs.getBoolean("cats", false);
        catsValue.setText(App.t(cats ? R.string.home_loading_cats : R.string.home_loading_spinner));
        catsValue.setTextColor(cats ? GREEN : MUTED);
        TextView lightValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_light_pages), App.t(R.string.home_light_pages_help), lightValue, v -> {
            App.prefs.edit().putBoolean("lightPages", !WebActivity.light()).apply();
            rebuild();
        }));
        lightValue.setText(App.t(WebActivity.light() ? R.string.home_on : R.string.home_off));
        lightValue.setTextColor(WebActivity.light() ? GREEN : MUTED);
        secBox.addView(settingRow(R.drawable.ic_refresh, App.t(R.string.sources_refresh), App.t(R.string.sources_refresh_help), null, v -> {
            toast(App.t(R.string.sources_checking));
            App.io.execute(() -> {
                boolean changed = Sources.refresh(null);
                runOnUiThread(() -> { toast(App.t(changed ? R.string.sources_updated : R.string.sources_current)); if (changed) build(); });
            });
        }));

        // Which build is this? (the TV and phone APKs share a package, so say it on screen)
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        section(App.t(R.string.home_donate), R.drawable.ic_heart, true);
        View why = note(App.t(R.string.home_donate_help));
        why.setPadding(u(52, 50), 0, dp(14), dp(8));
        why.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        secBox.addView(why);
        secBox.addView(settingRow(R.drawable.ic_heart, "Ko-fi", "ko-fi.com/champdev", null, v -> openLink("https://ko-fi.com/champdev")));

        tapOnce = this::tapAbout;
        section(App.t(R.string.home_about), R.drawable.ic_info, true);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_about_site), "anantplay.github.io/android", null, v -> openLink("https://anantplay.github.io/android/")));
        secBox.addView(settingRow(R.drawable.ic_code, App.t(R.string.home_about_source), "github.com/notashock/letsplay", null, v -> openLink("https://github.com/notashock/letsplay")));
        secBox.addView(settingRow(R.drawable.ic_info, App.t(R.string.home_about_bug), "github.com/notashock/letsplay/issues", null, v -> openLink("https://github.com/notashock/letsplay/issues")));
        TextView about = text(App.t(App.tv ? R.string.home_about_tv : R.string.home_about_phone, ver), sp(12, 11), MUTED, false);
        about.setPadding(u(52, 50), dp(6), dp(14), dp(12));
        about.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        focusable(about, dp(8));   // 10 taps here turn the permanent 18+ switch on or off, like Android's developer options
        about.setOnClickListener(v -> tapAbout());
        secBox.addView(about);
        secOpen = true;
        updateChips();
    }

    /** Settings, Downloads: how many connections a download uses (1-8). */
    void connectionsPanel() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        List<Runnable> refresh = new ArrayList<>();
        Runnable after = () -> { for (Runnable r : refresh) r.run(); };
        Subs.row(this, body, refresh, App.t(R.string.dl_connections), () -> String.valueOf(Downloads.connections()),
            by -> App.prefs.edit().putInt("dlConns", Math.max(1, Math.min(Downloads.MAX_CONNS, Downloads.connections() + by))).apply(), after);
        Subs.show(this, App.t(R.string.dl_connections_title), body, App.t(R.string.dl_connections_help), () -> { App.prefs.edit().remove("dlConns").apply(); after.run(); }, this::rebuild);
    }

    /** Settings, Downloads: the folder (under Download, Movies or Documents): a preset, or one of your own. */
    void folderDialog() {
        Subs.pickFolder(this, this::rebuild);
    }

    /** Settings: Volume boost and Dialog boost, 0-20 each; every video starts with them. */
    void audioPanel() {
        PlayerActivity.audioPanel(this, PlayerActivity::boostDb, v -> App.prefs.edit().putInt("boost", v).apply(),
            PlayerActivity::dialogLevel, v -> App.prefs.edit().putInt("dialogLevel", v).apply(), this::rebuild);
    }

    /** Whose movies and series lead Home: found by itself, picked from the countries we have lists for, or off. */
    void regionDialog() {
        List<String> codes = new ArrayList<>(), names = new ArrayList<>();
        for (String row : Catalog.LOCAL) codes.add(row.substring(0, 2));
        codes.sort(java.util.Comparator.comparing(c -> new java.util.Locale("", c).getDisplayCountry()));
        codes.add(0, "");
        codes.add(1, "-");
        for (String c : codes) names.add(c.isEmpty() ? App.t(R.string.warp_dns_auto) : c.equals("-") ? App.t(R.string.home_off) : new java.util.Locale("", c).getDisplayCountry());
        new Popup(this).setTitle(App.t(R.string.home_region)).setItems(names.toArray(new String[0]), (d, i) -> {
            App.prefs.edit().putString("region", codes.get(i)).apply();
            rebuild();
        }).show();
    }

    void qualityDialog() {
        int[] caps = PlayerActivity.QUALITY_CAPS;
        String[] names = new String[caps.length];
        for (int i = 0; i < caps.length; i++) names[i] = caps[i] == 0 ? App.t(R.string.home_auto_value, PlayerActivity.heightLabel(PlayerActivity.autoMaxHeight(this))) : PlayerActivity.heightLabel(caps[i]);
        new Popup(this).setTitle(App.t(R.string.home_max_quality)).setItems(names, (d, i) -> {
            App.prefs.edit().putInt("maxQuality", caps[i]).apply();
            rebuild();
        }).show();
    }

    // The languages dubs most often come in; the rest still work through the player's Audio button, which remembers its pick too
    static final String[] AUDIO_LANGS = {"en", "hi", "ta", "te", "ml", "kn", "bn", "mr", "gu", "pa", "ur", "es", "pt", "fr", "de", "it", "ru", "tr", "ar", "id", "ja", "ko", "zh"};

    static String audioLanguageName(String code) {
        return code.isEmpty() ? App.t(R.string.home_auto_value, new java.util.Locale(java.util.Locale.getDefault().getLanguage()).getDisplayLanguage())
            : code.equals(PlayerActivity.ORIGINAL) ? App.t(R.string.home_audio_original) : new java.util.Locale(code).getDisplayLanguage();
    }

    /** Auto subtitles: off, or the language every video starts with (the same one a pick in the player's Subtitles list remembers). */
    void subLanguageDialog() {
        List<String> codes = Subs.languages();
        String now = Subs.auto() ? Subs.osCode(Subs.preferred()) : null;
        String[] names = new String[codes.size() + 1];
        names[0] = App.t(R.string.home_off) + (now == null ? "  \u2713" : "");
        for (int i = 0; i < codes.size(); i++) names[i + 1] = Subs.language(codes.get(i)) + (codes.get(i).equals(now) ? "  \u2713" : "");
        new Popup(this).setTitle(App.t(R.string.home_auto_subs)).setItems(names, (d, i) -> {
            android.content.SharedPreferences.Editor e = App.prefs.edit().putBoolean("subAuto", i > 0);
            if (i > 0) e.putString("subLang", codes.get(i - 1));
            e.apply();
            rebuild();
        }).show();
    }

    /** The audio language every video starts in when it has it (the same choice the player's Audio button remembers). */
    void audioLanguageDialog() {
        List<String> codes = new ArrayList<>(java.util.Arrays.asList("", PlayerActivity.ORIGINAL));
        codes.addAll(java.util.Arrays.asList(AUDIO_LANGS));
        String now = App.prefs.getString("audioLang", "");
        if (!codes.contains(now)) codes.add(2, now);   // a language picked in the player that is not in the list
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = audioLanguageName(codes.get(i)) + (codes.get(i).equals(now) ? "  \u2713" : "");
        new Popup(this).setTitle(App.t(R.string.home_audio_language)).setItems(names, (d, i) -> {
            App.prefs.edit().putString("audioLang", codes.get(i)).apply();
            rebuild();
        }).show();
    }

    /** Shows a code to enter at simkl.com/pin (where you can also make the free account) and waits for it. */
    void simklDialog() {
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new Popup(this).setTitle(App.t(R.string.home_connect_simkl)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> open[0] = false);
        d.show();
        App.io.execute(() -> {
            Simkl.Code c = Simkl.newCode();
            runOnUiThread(() -> {
                if (!open[0]) return;
                if (c == null) { steps.setText(App.t(R.string.home_simkl_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                waitForSimkl(c, c.interval, d, open, steps);
            });
        });
    }

    void waitForSimkl(Simkl.Code c, int every, AlertDialog d, boolean[] open, TextView steps) {
        App.main.postDelayed(() -> {
            if (!open[0]) return;
            App.io.execute(() -> {
                String r = Simkl.check(c);
                runOnUiThread(() -> {
                    if (!open[0]) return;
                    switch (r) {
                        case "ok": d.dismiss(); toast(App.t(R.string.home_simkl_connected)); rebuild(); break;
                        case "expired": steps.setText(App.t(R.string.home_simkl_expired)); break;
                        case "error": steps.setText(App.t(R.string.home_simkl_refused)); break;
                        default: waitForSimkl(c, r.equals("slow") ? every + 5 : every, d, open, steps);
                    }
                });
            });
        }, every * 1000L);
    }

    /** Shows a code to enter at trakt.tv/activate (where you can also make the free account) and waits for it, as for Simkl. */
    void traktDialog() {
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new Popup(this).setTitle(App.t(R.string.trakt_connect)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> open[0] = false);
        d.show();
        App.io.execute(() -> {
            Trakt.Code c = Trakt.newCode();
            runOnUiThread(() -> {
                if (!open[0]) return;
                if (c == null) { steps.setText(App.t(R.string.trakt_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                Runnable[] poll = new Runnable[1];
                int[] every = {c.interval};
                poll[0] = () -> App.io.execute(() -> {
                    String r = Trakt.check(c);
                    runOnUiThread(() -> {
                        if (!open[0]) return;
                        switch (r) {
                            case "ok": d.dismiss(); toast(App.t(R.string.trakt_connected)); rebuild(); break;
                            case "expired": steps.setText(App.t(R.string.trakt_expired)); break;
                            case "error": steps.setText(App.t(R.string.trakt_refused)); break;
                            default: if (r.equals("slow")) every[0] += 5; App.main.postDelayed(poll[0], every[0] * 1000L);
                        }
                    });
                });
                App.main.postDelayed(poll[0], every[0] * 1000L);
            });
        });
    }

    /** Shows a code to enter at punchplay.tv/link (where you can also make the free account) and waits for it, as for Simkl. */
    void punchPlayDialog() {
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new Popup(this).setTitle(App.t(R.string.punchplay_connect)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> open[0] = false);
        d.show();
        App.io.execute(() -> {
            PunchPlay.Code c = PunchPlay.newCode();
            runOnUiThread(() -> {
                if (!open[0]) return;
                if (c == null) { steps.setText(App.t(R.string.punchplay_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                Runnable[] poll = new Runnable[1];
                poll[0] = () -> App.io.execute(() -> {
                    String r = PunchPlay.check(c);
                    runOnUiThread(() -> {
                        if (!open[0]) return;
                        switch (r) {
                            case "ok": d.dismiss(); toast(App.t(R.string.punchplay_connected)); rebuild(); break;
                            case "expired": steps.setText(App.t(R.string.punchplay_expired)); break;
                            case "error": steps.setText(App.t(R.string.punchplay_refused)); break;
                            default: App.main.postDelayed(poll[0], c.interval * 1000L);
                        }
                    });
                });
                App.main.postDelayed(poll[0], c.interval * 1000L);
            });
        });
    }

    /** Update `version`: what's new since this one, then Install runs `install`. */
    void whatsNew(String version, Runnable install) {
        String notes = Update.notes();
        new Popup(this).setTitle(App.t(R.string.home_update_title, version))
            .setMessage((notes.isEmpty() ? "" : App.t(R.string.home_whats_new) + "\n\n" + notes + "\n\n") + App.t(R.string.home_update_ask, Update.installed()))
            .setPositiveButton(App.t(R.string.home_install), (d, w) -> install.run())
            .setNegativeButton(App.t(R.string.home_later), null).show();
    }

    /** The WARP log in a scrolling box, with Share and Copy. */
    void warpLog() {
        String log = Warp.logText();
        TextView body = text(log, sp(13, 12), TEXT, false);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setPadding(dp(20), dp(8), dp(20), dp(8));
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.addView(body);
        new Popup(this).setTitle(App.t(R.string.home_warp_log)).setView(sc)
            .setPositiveButton(App.t(R.string.home_share), (d, w) -> {
                try {
                    startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log), App.t(R.string.home_share_warp_log)));
                } catch (android.content.ActivityNotFoundException e) {
                    toast(App.t(R.string.home_no_share_app));
                }
            })
            .setNeutralButton(android.R.string.copy, (d, w) -> {
                ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(android.content.ClipData.newPlainText("WARP log", log));
                toast(App.t(R.string.home_copied));
            })
            .setNegativeButton(App.t(R.string.home_close), null).show();
    }

    /** Settings: ask GitHub now, then offer the install. */
    void checkUpdate(TextView value) {
        value.setText(App.t(R.string.home_checking));
        App.io.execute(() -> {
            boolean ok = Update.check();
            runOnUiThread(() -> {
                String v = Update.latest();
                if (!ok) { value.setText(App.t(R.string.home_github_offline)); toast(App.t(R.string.home_github_offline_warp)); return; }
                if (v.isEmpty()) { value.setText(App.t(R.string.home_up_to_date)); toast(App.t(R.string.home_is_latest, Update.installed())); return; }
                value.setText(App.t(R.string.home_version_available, v));
                whatsNew(v, () -> Update.install(value::setText));
            });
        });
    }

    TextView warpValue, adValue;

    /** A full-width settings row: title and a line of help on the left, current state on the right. */
    static final java.util.Set<String> openSections = new java.util.HashSet<>();
    static String focusSection;
    boolean secOpen = true;   // whether the rows being added now are shown

    /** A Settings group: one line that opens and closes its rows, so the tab starts as a short list. */
    void section(String title, int icon) {
        section(title, icon, false);
    }

    /** `fixed`: always open, its heading is a label and not a switch (Donate, About). */
    void section(String title, int icon, boolean fixed) {
        secOpen = fixed || openSections.contains(title);
        secBox = new LinearLayout(this);   // one card per group: its heading, then its rows with a hairline between them
        secBox.setOrientation(LinearLayout.VERTICAL);
        secBox.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = dp(8);
        col.addView(secBox, bl);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(u(16, 14), u(10, 14), u(18, 16), u(10, 14));
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(secOpen ? TEXT : MUTED);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(22), dp(22));
        il.rightMargin = dp(14);
        row.addView(ic, il);
        row.addView(text(title, sp(16, 15), TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        secBox.addView(row);
        if (fixed) {
            if (tapOnce != null) {   // a fixed heading that counts taps (About, developer-options style)
                Runnable tap = tapOnce;
                tapOnce = null;
                focusable(row, dp(12));
                row.setOnClickListener(v -> tap.run());
            }
            return;
        }
        row.addView(text(secOpen ? "\u2212" : "+", sp(20, 19), MUTED, false));
        row.setBackground(rounded(0, dp(14)));
        focusable(row, dp(14));
        row.setOnClickListener(v -> {
            if (!openSections.remove(title)) openSections.add(title);
            focusSection = title;
            skipFocus = true;   // focus stays on this line, not back at the top
            build();
            skipFocus = false;
        });
        if (firstCard == null) firstCard = row;
        if (App.tv && title.equals(focusSection)) { focusSection = null; row.post(row::requestFocus); }
    }

    LinearLayout secBox;
    int rowIcon;   // the next setting row stands alone in its own card, with this icon

    /** A group of one: the setting itself is the card, nothing to open. */
    void single(int icon) {
        secOpen = true;
        rowIcon = icon;
        secBox = new LinearLayout(this);
        secBox.setOrientation(LinearLayout.VERTICAL);
        secBox.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = dp(8);
        col.addView(secBox, bl);
    }

    /** A link: always the device's own browser, never the app's. A device with none (most TVs) shows the address to open elsewhere. */
    void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (android.content.ActivityNotFoundException e) {
            new Popup(this).setMessage(url.replaceFirst("^https://", "")).setPositiveButton(android.R.string.ok, null).show();
        }
    }

    static final Object PICK = new Object();   // a value's tag: its "Off" is one of several picks behind a dialog, not a switch

    /** Where a row's value is only On or Off, a switch stands for the word (which stays as the switch's name for a screen reader). */
    void switches(TextView value, LinearLayout row) {
        Toggle t = new Toggle(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(24));
        lp.setMarginStart(dp(14));
        t.setVisibility(View.GONE);
        row.addView(t, lp);
        String on = App.t(R.string.home_on), off = App.t(R.string.home_off);
        value.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

            @Override public void afterTextChanged(android.text.Editable s) {
                boolean yes = s.toString().equals(on), sw = yes || s.toString().equals(off);
                value.setVisibility(sw ? View.GONE : View.VISIBLE);
                t.setVisibility(sw ? View.VISIBLE : View.GONE);
                t.set(yes);
                t.setContentDescription(s.toString());
            }
        });
    }

    static class Toggle extends View {
        final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float at = -1;   // 0 off, 1 on; -1 not set yet

        Toggle(Context c) { super(c); }

        void set(boolean on) {
            float to = on ? 1 : 0;
            if (at < 0 || !isLaidOut()) { at = to; invalidate(); return; }
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(at, to).setDuration(160);
            a.addUpdateListener(v -> { at = (Float) v.getAnimatedValue(); invalidate(); });
            a.start();
        }

        @Override protected void onDraw(android.graphics.Canvas cv) {
            float h = getHeight(), w = getWidth(), p = Math.max(0, at), x = h / 2 + (w - h) * (getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 1 - p : p);
            paint.setColor((Integer) new android.animation.ArgbEvaluator().evaluate(p, 0x33FFFFFF, ACCENT));
            cv.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            paint.setColor(Color.WHITE);
            cv.drawCircle(x, h / 2, h / 2 - h / 9, paint);
        }
    }

    View settingRow(int icon, String title, String help, TextView value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean alone = rowIcon != 0;   // a card of its own: the icon it was given with single()
        row.setPadding(u(16, 14), u(alone ? 10 : 7, alone ? 12 : 10), u(18, 14), u(alone ? 10 : 7, alone ? 12 : 10));
        ImageView ic = new ImageView(this);   // every row: its icon, then the text (the text lines up under the section's own heading)
        ic.setImageResource(alone ? rowIcon : icon);
        ic.setColorFilter(MUTED);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(22), dp(22));
        il.rightMargin = dp(14);
        row.addView(ic, il);
        rowIcon = 0;
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(text(title, sp(15, 15), TEXT, false));
        TextView h = text(help, sp(12, 12), MUTED, false);
        h.setPadding(0, dp(2), 0, 0);
        h.setTag("help");   // a row whose help is filled in later finds it by this
        h.setMaxLines(2);   // compact: a long help is cut after two lines
        h.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(h);
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) {
            value.setTextSize(sp(14, 13));
            value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            value.setPadding(dp(12), 0, 0, 0);
            row.addView(value);
            if (value.getTag() != PICK) switches(value, row);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        row.setLayoutParams(lp);
        row.setBackground(rounded(0, dp(12)));
        focusable(row, dp(12));
        row.setOnClickListener(click);
        if (firstCard == null && secOpen) firstCard = row;
        // the row under a hairline that lines up with the text
        LinearLayout both = new LinearLayout(this);
        both.setOrientation(LinearLayout.VERTICAL);
        View line = new View(this);
        line.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, 1);
        dl.setMargins(u(52, 50), 0, u(18, 14), 0);
        if (!alone) both.addView(line, dl);
        both.addView(row);
        both.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        return both;
    }

    /** A poster with its name and year under it. The picture is the part that takes focus and clicks. */
    View posterCard(Catalog.Title t, int w) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setLayoutParams(cardParams(w, 0));
        FrameLayout art = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(img, new FrameLayout.LayoutParams(-1, -1));
        TextView letter = text(t.name.isEmpty() ? "?" : t.name.substring(0, 1).toUpperCase(), sp(40, 30), 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        art.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        if (!t.poster.isEmpty()) loadImage(img, t.poster, letter, dp(w));
        if (kindBadges()) cornerBadge(art, App.t(t.anime ? R.string.home_tab_anime : t.series() ? R.string.home_kind_series : R.string.home_kind_movie), Gravity.START, w);
        art.setBackground(rounded(colorFor(t.name), dp(10)));
        art.setClipToOutline(true);
        art.setContentDescription(t.name);
        art.setTag("t" + t.id);
        focusable(art, dp(10));
        art.setOnClickListener(v -> openTitle(t));
        onHold(art, v -> {
            toast(App.t(Catalog.toggleMine(t) ? R.string.home_added_mylist : R.string.home_removed_mylist));
            if (tab == 0 && tabs()) build();
            return true;
        });
        card.addView(art, new LinearLayout.LayoutParams(-1, dp(w * 3 / 2)));
        TextView name = text(t.name, sp(14, 13), TEXT, false);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(0, u(9, 8), 0, 0);
        card.addView(name);
        // always there, also empty, so every card in a row is the same height
        TextView info = text(infoLine(t), 12, MUTED, false);
        info.setSingleLine();
        info.setEllipsize(TextUtils.TruncateAt.END);
        info.setPadding(0, dp(1), 0, 0);
        card.addView(info);
        if (t.age.isEmpty() && Aio.on() && t.id.startsWith("tt")) {   // not the setup's list (or no age rating in it): the title's page there (asked when the card comes near the screen)
            Runnable ask = () -> Aio.details(t, () -> info.setText(infoLine(t)));
            if (!lazyImages()) ask.run();
            else {
                lazy.add(new Object[]{img, ask});
                if (lazy.size() == 1) img.post(this::checkLazy);
            }
        }
        if (firstCard == null) firstCard = art;
        return card;
    }

    /** Under a poster: year, IMDb stars and (AIOMetadata) the age rating for the viewer's country, those it has. */
    static String infoLine(Catalog.Title t) {
        List<String> parts = new ArrayList<>();
        if (!t.year.isEmpty()) parts.add(t.year);
        if (!t.rating.isEmpty()) parts.add("\u2605 " + t.rating);
        if (!t.age.isEmpty()) parts.add(t.age);
        return String.join("  \u00B7  ", parts);
    }

    /** A small dark label in a top corner of a poster (`side` = Gravity.START or END), at most half its width. */
    void cornerBadge(FrameLayout art, String label, int side, int w) {
        TextView b = text(label, sp(11, 10), Color.WHITE, true);
        b.setPadding(u(8, 6), u(3, 2), u(8, 6), u(3, 2));
        b.setBackground(rounded(0xCC0B0B0E, dp(6)));
        b.setSingleLine();
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMaxWidth(dp(w / 2));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | side);
        lp.setMargins(u(7, 5), u(7, 5), u(7, 5), 0);
        art.addView(b, lp);
    }

    /** Refreshes the WARP and ad block state shown on the Home chips and in Settings (whichever is on screen). */
    void updateChips() {
        // Icon and text share one colour: green = working, amber = starting, red = failed, grey = off
        String label, word;   // the chip's "WARP on" and Settings' "On"
        int color, icon = R.drawable.ic_shield;
        switch (Warp.state) {
            case ON: label = App.t(R.string.home_warp_on); word = App.t(R.string.home_on); color = GREEN; icon = R.drawable.ic_shield_check; break;
            case CONNECTING: label = App.t(R.string.home_warp_connecting); word = App.t(R.string.home_connecting); color = AMBER; break;
            case FAILED: label = App.t(R.string.home_warp_failed); word = App.t(R.string.home_failed_retry); color = ACCENT; break;
            default: label = App.t(R.string.home_warp_off); word = App.t(R.string.home_off); color = MUTED;
        }
        boolean ads = AdBlock.enabled();
        if (warpChip != null) {
            warpChip.setText("");   // the icon's colour says it; words would push the bar's other buttons off the screen
            warpChip.setTooltipText(label);
            warpChip.setContentDescription(label);
            iconize(warpChip, icon, color);
            warpChip.setCompoundDrawablePadding(0);
            if (App.tv) warpChip.setPadding(dp(12), dp(10), dp(12), dp(10));
        }
        if (warpValue != null) { warpValue.setText(word); warpValue.setTextColor(color); }
        if (adValue != null) { adValue.setText(App.t(ads ? R.string.home_on : R.string.home_off)); adValue.setTextColor(ads ? GREEN : MUTED); }
    }

    /** Puts a tinted icon in front of a chip's text and colours the text to match. */
    void iconize(TextView t, int res, int color) {
        android.graphics.drawable.Drawable d = getDrawable(res).mutate();
        int size = u(20, t == warpChip ? 22 : 18);
        d.setBounds(0, 0, size, size);
        d.setTint(color);
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(u(10, 7));
        t.setTextColor(color);
    }

    /** A round icon-only button (with a spoken label for screen readers). */
    ImageView iconButton(int res, String label, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(res);
        b.setColorFilter(MUTED);
        b.setContentDescription(label);
        int pad = u(11, 11);
        b.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
        lp.topMargin = u(14, 6);
        b.setLayoutParams(lp);
        b.setBackground(rounded(0, dp(22)));   // no box: the icon is the button
        focusable(b, dp(22));
        b.setOnClickListener(click);
        return b;
    }

    TextView chip(View.OnClickListener click) {
        TextView t = text("", sp(15, 13), TEXT, true);
        t.setPadding(u(16, 14), u(9, 9), u(16, 14), u(9, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(4), u(10, 8), dp(4));
        t.setLayoutParams(lp);
        focusable(t, dp(22));
        t.setOnClickListener(click);
        return t;
    }

    /** A choice in a row of filters: the picked one is a white pill, the others plain words, so a long row stays quiet. */
    void dress(TextView c, boolean on) {
        c.setTextColor(on ? BG : MUTED);
        for (android.graphics.drawable.Drawable d : c.getCompoundDrawablesRelative()) if (d != null) d.setTint(on ? BG : MUTED);
        c.setSelected(on);   // a screen reader says which one is picked
        c.setBackground(rounded(on ? TEXT : 0, dp(22)));
        // The remote's ring is white, as the picked pill is: there it is drawn dark, inside the edge
        GradientDrawable ring = rounded(0, dp(on ? 19 : 22));
        ring.setStroke(dp(App.tv ? 3 : 2), on ? BG : Color.WHITE);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, on ? new android.graphics.drawable.InsetDrawable(ring, dp(3)) : ring);
        c.setForeground(new RippleDrawable(ColorStateList.valueOf(on ? 0x33000000 : 0x33FFFFFF), states, rounded(Color.WHITE, dp(22))));
        ((LinearLayout.LayoutParams) c.getLayoutParams()).rightMargin = u(4, 2);
    }

    /** One line of filters: its buttons (add them in front) stay put, and the chips beside them, a row that is the line's tag, scroll. */
    LinearLayout filterLine(LinearLayout parent) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setClipChildren(false);
        LinearLayout chips = row(line);
        HorizontalScrollView hs = (HorizontalScrollView) chips.getParent();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.rightMargin = -slack;
        hs.setLayoutParams(lp);
        hs.setPadding(dp(4), 0, 0, 0);   // not zero: without a padding there is nothing to clip to
        chips.setPadding(0, u(8, 3), slack, u(8, 3));
        hs.setClipToPadding(true);   // the chips slide out of sight at the buttons, fading, and not over them
        hs.setHorizontalFadingEdgeEnabled(true);
        hs.setFadingEdgeLength(dp(20));
        line.setTag(chips);
        parent.addView(line, new LinearLayout.LayoutParams(-1, -2));
        return line;
    }

    /** A filter that opens its whole list (pickFrom): a button with an edge, so it does not read as one more choice. `on`: something is picked in it. */
    TextView facet(String label, int icon, boolean on, View.OnClickListener click) {
        TextView t = chip(click);
        boolean bare = !App.tv && icon == R.drawable.ic_grid;   // "the whole list": its icon is enough on a narrow screen
        t.setText(bare ? "" : label);
        t.setContentDescription(bare ? label : null);
        android.graphics.drawable.Drawable d = getDrawable(icon).mutate();
        int size = u(18, 16);
        d.setBounds(0, 0, size, size);
        d.setTint(MUTED);
        boolean after = icon == R.drawable.ic_down;
        t.setCompoundDrawablesRelative(after ? null : d, null, after ? d : null, null);
        t.setCompoundDrawablePadding(bare ? 0 : dp(7));
        t.setMinHeight(u(40, 36));
        faceted(t, on);
        focusable(t, dp(14));
        return t;
    }

    void faceted(TextView t, boolean on) {
        GradientDrawable box = rounded(CARD, dp(14));
        box.setStroke(dp(1), on ? 0x99FFFFFF : 0x1FFFFFFF);
        t.setBackground(box);
    }

    /** The whole list of a filter in a dialog, two across on a phone, four on a TV; `counts` (or null): how many each choice has. */
    void pickFrom(String title, List<String> names, List<Integer> counts, int now, java.util.function.IntConsumer pick) {
        List<Integer> shown = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) shown.add(i);
        android.widget.GridView grid = new android.widget.GridView(this);
        android.widget.BaseAdapter list = new android.widget.BaseAdapter() {
            @Override public int getCount() { return shown.size(); }

            @Override public Object getItem(int i) { return names.get(shown.get(i)); }

            @Override public long getItemId(int i) { return shown.get(i); }

            @Override public View getView(int i, View old, android.view.ViewGroup parent) {
                TextView t = old instanceof TextView ? (TextView) old : text("", sp(15, 14), TEXT, true);
                int at = shown.get(i), n = counts == null ? 0 : counts.get(at);
                boolean on = at == now;
                android.text.SpannableString s = new android.text.SpannableString(names.get(at) + (n > 0 ? "  " + n : ""));
                s.setSpan(new android.text.style.RelativeSizeSpan(0.82f), names.get(at).length(), s.length(), 0);
                if (!on) s.setSpan(new android.text.style.ForegroundColorSpan(MUTED), names.get(at).length(), s.length(), 0);
                t.setText(s);
                t.setSingleLine();
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(14), 0, dp(10), 0);
                t.setTextColor(on ? BG : TEXT);
                t.setBackground(rounded(on ? TEXT : CARD_HI, dp(12)));
                t.setSelected(on);
                t.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(46)));
                return t;
            }
        };
        grid.setAdapter(list);
        grid.setNumColumns(App.tv ? 4 : 2);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setClipToPadding(false);
        grid.setPadding(dp(20), dp(14), dp(20), dp(8));
        GradientDrawable ring = rounded(0, dp(12));
        ring.setStroke(dp(3), Color.WHITE);
        StateListDrawable sel = new StateListDrawable();
        GradientDrawable inner = rounded(0, dp(9));   // a dark line inside the white one: seen on the picked choice too, which is white itself
        inner.setStroke(dp(2), BG);
        sel.addState(new int[]{android.R.attr.state_focused}, new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{ring, new android.graphics.drawable.InsetDrawable(inner, dp(3))}));
        sel.addState(new int[0], new android.graphics.drawable.ColorDrawable(0));
        grid.setSelector(sel);
        grid.setDrawSelectorOnTop(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        if (!App.tv && names.size() > 40) {   // a phone types faster than it scrolls; a remote does not
            EditText find = new EditText(this);
            find.setHint(R.string.filter_find);
            find.setSingleLine();
            find.setTextColor(TEXT);
            find.setHintTextColor(MUTED);
            find.setTextSize(15);
            find.setBackground(rounded(CARD_HI, dp(12)));
            find.setPadding(dp(14), dp(10), dp(14), dp(10));
            find.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }

                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

                @Override public void afterTextChanged(android.text.Editable e) {
                    shown.clear();
                    String q = Find.plain(e.toString());
                    for (int i = 0; i < names.size(); i++) if (Find.plain(names.get(i)).contains(q)) shown.add(i);
                    list.notifyDataSetChanged();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(dp(20), dp(12), dp(20), 0);
            box.addView(find, lp);
            box.setFocusableInTouchMode(true);   // no keyboard until the box is touched
        }
        box.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(box).create();
        grid.setOnItemClickListener((p, v, i, id) -> { d.dismiss(); pick.accept((int) id); });
        d.show();
        if (App.tv) d.getWindow().setLayout(Math.min(winW(), dp(780)), -2);
        if (now > 0) grid.setSelection(now);
        if (App.tv) grid.requestFocus();
    }

    TextView heading(String s) {
        return heading(s, "");
    }

    /** A row's name, with what narrows it ("Movies  New", "TV  India") quieter beside it. */
    TextView heading(String s, String sub) {
        TextView t = text(s, sp(20, 18), TEXT, true);
        if (!sub.isEmpty()) {
            android.text.SpannableString both = new android.text.SpannableString(s + "   " + sub);
            both.setSpan(new android.text.style.ForegroundColorSpan(MUTED), s.length(), both.length(), 0);
            both.setSpan(new android.text.style.RelativeSizeSpan(0.82f), s.length(), both.length(), 0);
            t.setText(both);
        }
        t.setPadding(0, u(16, 20), 0, u(4, 6));   // a gap before the cards, also on a phone (tile grids have none of their own)
        return t;
    }

    LinearLayout row() {
        return row(col);
    }

    LinearLayout row(LinearLayout parent) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        hs.setLayoutParams(lp);
        hs.setPadding(slack, u(8, 3), slack, u(8, 3));
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        hs.addView(row);
        parent.addView(hs);
        return row;
    }

    /** Site cards in whole rows across the screen (4 on a TV, 2 on a phone) inside `into`. */
    class Grid {
        final LinearLayout into;
        final int cols, gap = dp(gapDp), cell;   // cell = card width in dp
        LinearLayout row;
        int inRow;

        /** Site cards: 4 across on a TV, 2 on a phone. */
        Grid(LinearLayout into) {
            this(into, across(5, 2, 230));
            cardW = cell;
        }

        Grid(LinearLayout into, int cols) {
            this.into = into;
            this.cols = cols;
            int width = winW() - 2 * side;
            cell = (int) Math.floor((width - gap * (cols - 1)) / (float) cols / getResources().getDisplayMetrics().density) - 1;
        }

        /** The next card starts a fresh row (after a heading). */
        void breakRow() {
            row = null;
            inRow = 0;
        }

        void add(Sites.Site s) {
            add(siteCard(s, true));
        }

        /** Takes the card added last (the loading tile) out again, so the next card fills its place. */
        void remove(View card) {
            if (card.getParent() != row) return;
            row.removeView(card);
            if (--inRow == 0) { into.removeView(row); row = null; }
        }

        void add(View card) {
            if (row == null || inRow == cols) {
                row = new LinearLayout(Home.this);
                row.setClipChildren(false);
                into.setClipChildren(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = gap;
                row.setLayoutParams(lp);
                into.addView(row);
                inRow = 0;
            }
            ((LinearLayout.LayoutParams) card.getLayoutParams()).setMargins(0, 0, inRow == cols - 1 ? 0 : gap, 0);
            row.addView(card);
            inRow++;
        }
    }

    View historyCard(History.Entry e) {
        FrameLayout card = new FrameLayout(this);
        card.setLayoutParams(cardParams(App.tv ? 200 : 208, App.tv ? 112 : 117));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        TextView letter = text(e.title.isEmpty() ? "?" : e.title.substring(0, 1).toUpperCase(), sp(44, 32), 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        card.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        if (!e.image.isEmpty()) loadImage(img, e.image, letter, dp(196));

        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xE0000000}));
        card.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(u(12, 9), 0, u(12, 9), u(10, 7));
        TextView title = text(e.title, sp(14, 14), Color.WHITE, true);
        title.setMaxLines(App.tv ? 1 : 2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        long now = System.currentTimeMillis();   // under a minute reads "1 minute ago", not "0 minutes ago"
        String ago = DateUtils.getRelativeTimeSpanString(Math.min(e.time, now - 60000), now, DateUtils.MINUTE_IN_MILLIS).toString();
        TextView under = text((e.episode.isEmpty() ? "" : e.episode + "  ·  ") + e.site + "  ·  " + ago, 12, 0xFFD6D6DC, false);
        under.setMaxLines(1);
        under.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(under);
        card.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        if (e.pos > 0 && e.dur > 0) {   // how much is watched: the player carries on from there
            info.setPadding(u(12, 9), 0, u(12, 9), u(18, 14));
            float done = (float) Math.min(1.0, (double) e.pos / e.dur);
            LinearLayout track = new LinearLayout(this);
            track.setBackground(rounded(0x55FFFFFF, dp(2)));
            track.setClipToOutline(true);
            View fill = new View(this);
            fill.setBackgroundColor(ACCENT);
            track.addView(fill, new LinearLayout.LayoutParams(0, -1, done));
            track.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1 - done));
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM);
            tp.setMargins(u(12, 9), 0, u(12, 9), u(9, 7));
            card.addView(track, tp);
        }

        card.setBackground(rounded(colorFor(e.site), dp(12)));
        card.setClipToOutline(true);
        card.setTag("h" + e.url);
        focusable(card, dp(12));
        // The title's page: Resume where it was left, Restart, or another site. A card never matched to the catalog: its page, as before
        card.setOnClickListener(v -> catalogTitle(e, true));
        onHold(card, v -> {
            new Popup(this).setTitle(e.title)
                .setItems(new String[]{App.t(R.string.home_open_site_home, e.site), App.t(R.string.home_remove_continue)}, (d, i) -> {
                    if (i == 0) startActivity(WebActivity.open(this, e.site, e.siteUrl, e.siteUrl));
                    else { History.remove(e); build(); }
                }).show();
            return true;
        });
        if (firstCard == null) firstCard = card;
        return card;
    }

    /**
     * Finds a Continue watching card's title in the catalog (an older card has only its name: the first title of that exact name)
     * and keeps it on the card. `open`: then opens the title's page, or the card's own page when the catalog has no such title.
     */
    void catalogTitle(History.Entry e, boolean open) {
        Runnable page = () -> startActivity(WebActivity.open(this, e.site, e.siteUrl, e.url).putExtra("play", true).putExtra("name", e.title));
        if (!e.id.isEmpty()) { if (open) openCard(e); return; }
        App.io.execute(() -> {
            Catalog.Title found = null;
            List<Catalog.Title> l = Catalog.list(e.episode != null && !e.episode.isEmpty() ? "series" : "movie", "search=" + Uri.encode(e.title));
            for (int i = 0; l != null && i < l.size() && found == null; i++) if (History.same(l.get(i).name).equals(History.same(e.title))) found = l.get(i);
            Catalog.Title f = found;
            runOnUiThread(() -> {
                if (f != null) History.link(e, f.id, f.type, f.tmdb, f.anime);   // on the main thread, like every other history write
                if (!open || isFinishing()) return;
                if (f == null) { page.run(); return; }
                e.id = f.id;
                e.type = f.type;
                e.tmdb = f.tmdb;
                e.anime = f.anime;
                openCard(e);
            });
        });
    }

    void openCard(History.Entry e) {
        startActivity(new Intent(this, TitleActivity.class).putExtra("id", e.id).putExtra("type", e.type.isEmpty() ? "movie" : e.type).putExtra("name", e.title)
            .putExtra("poster", "").putExtra("tmdb", e.tmdb).putExtra("anime", e.anime));   // the card's picture is often a wide one: the page fetches the poster
    }

    static final java.util.Set<String> looked = new java.util.HashSet<>();   // cards already looked up this run (found or not)

    View siteCard(Sites.Site s, boolean markFavorite) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setPadding(u(16, 10), u(10, 6), u(16, 10), u(10, 6));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        // Letter tile until (or unless) the site's icon loads
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(rounded(colorFor(s.name), dp(6)));
        TextView letter = text(s.name.isEmpty() ? "?" : s.name.substring(0, 1).toUpperCase(), sp(14, 12), 0xCCFFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        tile.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView icon = new ImageView(this);
        String host = String.valueOf(Uri.parse(s.url).getHost());
        tile.addView(icon, new FrameLayout.LayoutParams(-1, -1));
        loadImage(icon, "https://www.google.com/s2/favicons?domain=" + host + "&sz=64", letter);
        top.addView(tile, new LinearLayout.LayoutParams(u(26, 22), u(26, 22)));
        String domain = Sites.hostOf(s.url);   // the full address (7movies.mn), not the list's name: mirrors and moves tell apart
        TextView name = text(domain, sp(17, 15), TEXT, true);
        android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder();
        if (markFavorite && Sites.isFavorite(s.url)) {
            label.append("\u2665  ");
            label.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 0, 1, 0);
        }
        label.append(domain);
        if (!s.mirrors.isEmpty()) label.append(" *");   // the site has mirrors (its list's "2", "3" links): held OK lists them
        name.setText(label);
        name.setMaxLines(1);   // not setSingleLine: a single-line TextView scrolls sideways and never shrinks its text
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(u(10, 8), 0, 0, 0);
        // a long address shrinks to fit (down to 11sp) before it is cut, so its ending shows
        name.setAutoSizeTextTypeUniformWithConfiguration(11, (int) sp(17, 15), 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(top);
        TextView tags = text(!s.tags.isEmpty() ? s.tags : s.name.equalsIgnoreCase(domain) ? "" : s.name, sp(12, 11), MUTED, false);
        tags.setSingleLine();
        tags.setEllipsize(TextUtils.TruncateAt.END);
        tags.setPadding(0, u(6, 2), 0, 0);
        if (cardH < 70) { tags.setTextSize(sp(11, 10)); tags.setPadding(0, u(2, 1), 0, 0); }   // the slim card: smaller, close under the name
        if (cardH >= 52) card.addView(tags);

        GradientDrawable fill = rounded(picked(s) ? CARD_HI : CARD, dp(14));
        if (picked(s)) fill.setStroke(dp(2), ACCENT);   // the site Watch will use
        card.setBackground(fill);
        focusable(card, dp(14));
        card.setTag("s" + s.url);
        card.setOnClickListener(v -> openSite(s));
        // Hold OK (or press Menu) for: favorite, mirrors, remove
        onHold(card, v -> {
            List<String> items = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            items.add(App.t(Sites.isFavorite(s.url) ? R.string.home_remove_favorite : R.string.home_add_favorite));
            actions.add(() -> { Sites.toggleFavorite(s); build(); });
            for (String m : s.mirrors) {
                items.add(App.t(R.string.home_open_mirror, Uri.parse(m).getHost()));
                actions.add(() -> openMirror(s, m));
            }
            if (Sites.isAdultCustom(s.url)) { items.add(App.t(R.string.home_remove)); actions.add(() -> { Sites.removeAdultCustom(s.url); build(); }); }
            siteMenu(s, items, actions);
            new Popup(this).setTitle(s.name)
                .setItems(items.toArray(new String[0]), (d, i) -> actions.get(i).run()).show();
            return true;
        });
        if (firstCard == null) firstCard = card;
        return card;
    }

    /** More entries for a site's hold menu (the title page adds Move). */
    void siteMenu(Sites.Site s, List<String> items, List<Runnable> actions) { }

    /** A mirror from a site's menu (the "2", "3" links of its list): its front page here; a title's page opens the title there. */
    void openMirror(Sites.Site s, String mirror) {
        startActivity(WebActivity.open(this, s.name, mirror, mirror));
    }

    /** What tapping a site card does; the title page overrides it to search for the title there. */
    void openSite(Sites.Site s) {
        startActivity(WebActivity.open(this, s.name, s.url, s.url));
    }

    /** True for the site card that is the title page's current pick (it gets an outline). */
    boolean picked(Sites.Site s) { return false; }

    View languageCard(String language, int count) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setPadding(u(16, 10), u(10, 6), u(16, 10), u(10, 6));
        TextView name = text(language, sp(17, 15), TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(name);
        TextView n = text(App.t(count == 1 ? R.string.home_sites_one : R.string.home_sites_many, count), sp(12, 11), MUTED, false);
        n.setPadding(0, u(6, 2), 0, 0);
        card.addView(n);
        card.setBackground(rounded(CARD, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> startActivity(new Intent(this, CategoryActivity.class).putExtra("language", language)));
        return card;
    }

    View allCard(String category, int count) {
        TextView card = text(App.t(R.string.home_all_count, count), sp(17, 15), TEXT, true);
        card.setGravity(Gravity.CENTER);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setBackground(rounded(CARD_HI, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> startActivity(new Intent(this, CategoryActivity.class).putExtra("category", category)));
        return card;
    }

    View addCard() {
        TextView card = text("+", sp(28, 24), TEXT, true);
        card.setContentDescription(App.t(R.string.home_add_site_card));
        card.setGravity(Gravity.CENTER);
        card.setLayoutParams(cardParams(cardH, cardH));   // square, as tall as the site cards beside it
        card.setBackground(rounded(CARD_HI, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> addSiteDialog());
        return card;
    }

    void openSources() {
        startActivity(new android.content.Intent(this, SourcesActivity.class));
    }

    /** Where sites or channels would be while no source of that kind is added: a line and a button to Settings, Sources. */
    void sourcesNote(String type) {
        if (!Sources.added(type).isEmpty()) return;
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, dp(4), 0, dp(10));
        h.addView(text(App.t(R.string.sources_none), sp(13, 12), MUTED, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView add = chip(v -> openSources());
        add.setText(App.t(R.string.sources_add_chip));
        add.setTextColor(0xFFFFFFFF);
        add.setBackground(rounded(ACCENT, dp(22)));
        focusable(add, dp(22));
        h.addView(add);
        col.addView(h);
    }

    /** Once, after an update from AnantPlay: the new name, and where the sites and channels went. */
    void sourcesNotice() {
        if (!App.prefs.getBoolean("sourcesNotice", false)) return;
        App.prefs.edit().putBoolean("sourcesNotice", false).apply();
        new Popup(this).setTitle(App.t(R.string.sources_notice_title)).setMessage(App.t(R.string.sources_notice_msg))
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(App.t(R.string.sources_notice_open), (d, w) -> openSources())
            .show();
    }

    void addSiteDialog() {
        EditText in = WebActivity.field(this, "https://example.com", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new Popup(this).setTitle(App.t(R.string.home_add_site)).setView(WebActivity.box(this, in))
            .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                if (in.getText().toString().trim().isEmpty()) return;
                Sites.addCustom(in.getText().toString());
                build();
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    /** The + button in Adult Sites: a site typed here stays in that section, at its front (hold a site to remove it). */
    View addAdultSiteCard() {
        TextView card = text("+", sp(24, 20), TEXT, true);
        card.setContentDescription(App.t(R.string.home_add_site_card));
        card.setGravity(Gravity.CENTER);
        card.setLayoutParams(cardParams(cardH, cardH));   // square, as tall as the compact site cards beside it
        card.setBackground(rounded(CARD_HI, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> {
            EditText in = WebActivity.field(this, "https://example.com", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            new Popup(this).setTitle(App.t(R.string.home_add_site)).setView(WebActivity.box(this, in))
                .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                    if (in.getText().toString().trim().isEmpty()) return;
                    Sites.addAdultCustom(in.getText().toString());
                    build();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        });
        return card;
    }

    LinearLayout.LayoutParams cardParams(int w, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(w), h > 0 ? dp(h) : -2);   // h 0: as tall as its content
        lp.setMargins(0, 0, dp(gapDp), 0);
        return lp;
    }

    // A card's options: holding OK or a finger (long click), the Menu key (onKeyUp), and a mouse's right button. Android
    // gives a right click to a view as a context click, never as a long click, so on a PC (and a tablet with a mouse) the
    // options would not open without it.
    static void onHold(View v, View.OnLongClickListener options) {
        v.setOnLongClickListener(options);
        v.setOnContextClickListener(options::onLongClick);
    }

    // Focus = a white ring and a lift; cards also grow a little (rows keep slack for it), wide rows only get the ring
    void focusable(View v, int radius) {
        v.setFocusable(true);
        v.setClickable(true);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius);
        ring.setStroke(dp(App.tv ? 3 : 2), Color.WHITE);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, ring);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), states, rounded(Color.WHITE, radius)));
        v.setOnFocusChangeListener((view, has) -> {
            // not a text box, and not a view focused before it has a size (width 0 passed as "small": the search box grew off the screen)
            // only cards on the page grow: the rail's buttons keep their size (grown, the rail cut their rings)
            boolean card = false;
            for (android.view.ViewParent q = view.getParent(); q != null && !card; q = q.getParent()) card = q == col;
            float s = has && card && !(view instanceof EditText) && view.getWidth() > 0 && view.getWidth() < dp(330) ? 1.05f : 1f;
            view.animate().scaleX(s).scaleY(s).translationZ(has ? dp(8) : 0).setDuration(120).start();
            if (has) view.post(() -> reveal(view));
        });
        if (!(v.getBackground() instanceof GradientDrawable) && !(v instanceof FrameLayout)) v.setBackground(rounded(CARD, radius));
    }

    // Keep the focused card (grown + ring) fully on screen with a margin, and its row heading visible
    void reveal(View v) {
        // A delayed focus callback can outlive its card when the rows are rebuilt; the top bar is not part of the page
        View up = v;
        HorizontalScrollView hs = null;
        while (up != null && up != page) {
            up = up.getParent() instanceof View ? (View) up.getParent() : null;
            if (hs == null && up instanceof HorizontalScrollView) hs = (HorizontalScrollView) up;
        }
        if (up == null) return;
        Rect r = new Rect();
        if (hs != null) {
            v.getDrawingRect(r);
            hs.offsetDescendantRectToMyCoords(v, r);
            int x = hs.getScrollX(), w = hs.getWidth();
            if (r.left - x < slack) hs.smoothScrollTo(r.left - slack, 0);
            else if (r.right - x > w - slack) hs.smoothScrollTo(r.right - w + slack, 0);
        }
        v.getDrawingRect(r);
        page.offsetDescendantRectToMyCoords(v, r);
        int y = page.getScrollY(), h = page.getHeight();
        if (r.top - dp(64) < y) page.smoothScrollTo(0, Math.max(0, r.top - dp(64)));
        else if (r.bottom + dp(48) > y + h) page.smoothScrollTo(0, r.bottom + dp(48) - h);
    }

    /** A turning arc, drawn frame by frame from the clock. The stock ProgressBar stands still where the system's animations are off (Mi TV), which looks like a hang. */
    static class Spinner extends View {
        final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Spinner(Context c) {
            super(c);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(ACCENT);
        }

        @Override protected void onDraw(android.graphics.Canvas cv) {
            float side = Math.min(getWidth(), getHeight()), w = side / 9;
            float x = (getWidth() - side) / 2 + w, y = (getHeight() - side) / 2 + w;
            paint.setStrokeWidth(w);
            cv.rotate(android.os.SystemClock.uptimeMillis() % 900 * 0.4f, getWidth() / 2f, getHeight() / 2f);   // a turn in 0.9 s
            cv.drawArc(x, y, x + side - 2 * w, y + side - 2 * w, 0, 270, false, paint);
            postInvalidateOnAnimation();   // only while it is drawn: hidden, it stops
        }
    }

    static GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static int colorFor(String s) {
        float[] hsv = {Math.abs(s.hashCode()) % 360, 0.45f, 0.35f};
        return Color.HSVToColor(hsv);
    }

    // Small image loader: memory + disk cache, fetched through WARP
    void loadImage(ImageView into, String url, View placeholder) {
        loadImage(into, url, placeholder, 480);
    }

    /** `min`: the least width in pixels the picture is kept at (the card's own width; backdrops more). Decoded once per size, shared by every card that shows it. */
    void loadImage(ImageView into, String url, View placeholder, int min) {
        String key = url + "@" + min;
        into.setTag(key);
        Bitmap hit = images.get(key);
        if (hit != null) { show(into, hit, placeholder); return; }
        if (lazyImages()) {   // fetched and decoded when the card is on screen or close to it, not for a whole page of rows at once
            lazy.add(new Object[]{into, (Runnable) () -> startLoad(into, url, placeholder, min, key)});
            if (lazy.size() == 1) into.post(this::checkLazy);
            return;
        }
        startLoad(into, url, placeholder, min, key);
    }

    /** Whether this screen loads pictures as they come near the screen (a recycling grid loads its own way). */
    boolean lazyImages() { return true; }

    final List<Object[]> lazy = new ArrayList<>();   // {the view (a card's picture, a row), what starts its load}

    /** Runs `load` once `near` is on screen or within half a screen of it: a row asks for its list only when you get close to it. */
    void whenNear(View near, Runnable load) {
        lazy.add(new Object[]{near, load});
        near.post(this::checkLazy);
    }

    /** Starts the pictures (and rows) whose views are on screen or within half a screen of it. Runs after every layout and scroll. */
    void checkLazy() {
        if (lazy.isEmpty()) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int[] at = new int[2];
        List<Runnable> ready = new ArrayList<>();   // run after the walk: one may add a new check (the next batch of cards)
        for (java.util.Iterator<Object[]> it = lazy.iterator(); it.hasNext(); ) {
            Object[] o = it.next();
            View v = (View) o[0];
            if (!v.isAttachedToWindow()) { it.remove(); continue; }   // its card or row is gone (the page was rebuilt)
            if (v.getWidth() == 0 || !v.isShown()) continue;
            v.getLocationOnScreen(at);
            if (at[0] > dm.widthPixels * 3 / 2 || at[0] + v.getWidth() < -dm.widthPixels / 2
                || at[1] > dm.heightPixels * 3 / 2 || at[1] + v.getHeight() < -dm.heightPixels / 2) continue;
            it.remove();
            ready.add((Runnable) o[1]);
        }
        for (Runnable r : ready) r.run();
    }

    void startLoad(ImageView into, String url, View placeholder, int min, String key) {
        java.util.function.Consumer<Bitmap> done = b -> {
            if (b == null || !key.equals(into.getTag())) return;   // failed, or the view shows something else by now
            boolean had = into.getDrawable() != null;   // another size already shows: swapped in place, no fade from nothing
            show(into, b, placeholder);
            if (had) return;
            into.setAlpha(0f);
            into.animate().alpha(1).setDuration(180).start();
        };
        synchronized (loading) {
            List<java.util.function.Consumer<Bitmap>> waiting = loading.get(key);
            if (waiting != null) { waiting.add(done); return; }   // already on its way
            loading.put(key, new ArrayList<>(java.util.Collections.singletonList(done)));
        }
        imagePool.execute(() -> {
            Bitmap b = fetch(url, min);
            if (b != null) images.put(key, b);
            List<java.util.function.Consumer<Bitmap>> waiting;
            synchronized (loading) { waiting = loading.remove(key); }
            for (java.util.function.Consumer<Bitmap> c : waiting) App.main.post(() -> c.accept(b));
        });
    }

    /** The same picture at any size already in memory (a card shows a poster smaller than a title page does); null when none is. */
    static Bitmap anySize(String url) {
        for (Map.Entry<String, Bitmap> e : images.snapshot().entrySet()) if (e.getKey().startsWith(url + "@")) return e.getValue();
        return null;
    }

    void show(ImageView into, Bitmap b, View placeholder) {
        into.setImageBitmap(b);
        if (placeholder != null) placeholder.setVisibility(View.GONE);
    }

    static Bitmap fetch(String url) {
        return fetch(url, 480);
    }

    /** Pictures nobody has looked at for 60 days leave the disk (reading one counts as looking), and the oldest go first when the folder passes 200 MB. */
    static void trimImages() {
        File[] all = new File(App.app.getFilesDir(), "img").listFiles();
        if (all == null) return;
        long old = System.currentTimeMillis() - 60L * 24 * 3600 * 1000, total = 0;
        java.util.Arrays.sort(all, java.util.Comparator.comparingLong(File::lastModified).reversed());   // newest first
        for (File f : all) {
            total += f.length();
            boolean stale = f.getName().endsWith(".tmp") && System.currentTimeMillis() - f.lastModified() > 3600000;   // not one being written now
            if (f.lastModified() < old || total > IMAGE_DISK_MAX || stale) f.delete();
        }
    }

    static Bitmap fetch(String url, int min) {
        Long bad = failed.get(url);
        if (bad != null && System.currentTimeMillis() - bad < 10 * 60000) return null;   // a missing picture is not asked for on every redraw
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest(url.getBytes("UTF-8"));
            StringBuilder name = new StringBuilder();
            for (byte x : sha) name.append(String.format("%02x", x));
            // Kept in app storage (not cache) so Continue watching posters survive cache clears
            File dir = new File(App.app.getFilesDir(), "img");
            dir.mkdirs();
            File f = new File(dir, name.toString());
            if (!f.exists()) {
                File tmp = new File(dir, name + "." + Thread.currentThread().getId() + ".tmp");   // two sizes of one picture can load at once
                try (InputStream in = Warp.openPublic(url, 6000, 20000); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                }
                if (!tmp.renameTo(f)) return null;
            } else if (System.currentTimeMillis() - f.lastModified() > 24L * 3600 * 1000) f.setLastModified(System.currentTimeMillis());
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            o.inSampleSize = 1;
            while (o.outWidth / (o.inSampleSize * 2) >= min) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            // No bigger than it is shown: a 500 px poster on a 280 px card was four times the memory it needed
            int w = o.outWidth / o.inSampleSize;
            if (w > min * 1.2f) { o.inScaled = true; o.inDensity = w; o.inTargetDensity = min; }
            // Photos on cards need no see-through layer: half the memory (big backdrops keep full colour for their soft shades)
            if (min <= 400 && "image/jpeg".equals(o.outMimeType)) o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            if (b != null) b.setDensity(Bitmap.DENSITY_NONE);   // the scaling above was ours, not a screen density
            if (b == null) { f.delete(); failed.put(url, System.currentTimeMillis()); }   // not a picture (an error page): don't keep it
            return b;
        } catch (Exception e) {
            failed.put(url, System.currentTimeMillis());
            return null;
        } catch (OutOfMemoryError e) {
            images.evictAll();
            return null;
        }
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
