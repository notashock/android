package me.champdev.weblock;

import android.annotation.TargetApi;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

/**
 * Liquid glass, for the few things that float over the page (the tab bar, a TV's rail, the back button).
 * The page is recorded once into a RenderNode; a pane draws that same node again behind itself, blurred and, from Android 13, bent
 * at its rim by a small shader, as thick glass does. All of it runs on the GPU's render thread: no bitmap is copied and nothing is
 * drawn twice in Java. Before Android 12, on a low-memory device or with the setting off, a pane is a plain dark panel.
 */
final class Glass {
    static final String PREF = "glass";   // "" = when the device can, "on", "off"

    static boolean can() { return Build.VERSION.SDK_INT >= 31; }

    static boolean on(Context c) {
        String s = App.prefs.getString(PREF, "");
        if (!can() || s.equals("off")) return false;
        return s.equals("on") || !((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).isLowRamDevice();
    }

    /** A dialog's window as a pane of glass: the system's compositor blurs whatever is behind it, a playing film too. Dark and solid where it does not. */
    static void window(android.view.Window w, float radius) {
        // Dense enough to read on its own: some devices say they blur and then draw nothing
        boolean clear = on(w.getContext()) && blurs(w);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            clear ? new int[]{0xDC202026, 0xF4101014} : new int[]{0xFA1A1A20, 0xFA131317});
        g.setCornerRadius(radius);
        g.setStroke(1, 0x2EFFFFFF);
        w.setBackgroundDrawable(g);
        if (clear) blur(w);
    }

    @TargetApi(31) private static boolean blurs(android.view.Window w) { return w.getWindowManager().isCrossWindowBlurEnabled(); }

    @TargetApi(31) private static void blur(android.view.Window w) { w.setBackgroundBlurRadius(Home.dp(w.getContext(), 24)); }

    /** What the glass is laid over: draws its children as always, by way of a node the panes can draw too. */
    static final class Backdrop extends FrameLayout {
        final boolean live;
        RenderNode node;

        Backdrop(Context c) {
            super(c);
            live = on(c);
        }

        @Override protected void dispatchDraw(Canvas cv) {
            if (!live || !cv.isHardwareAccelerated()) { super.dispatchDraw(cv); return; }
            if (node == null) node = new RenderNode("page");
            node.setPosition(0, 0, getWidth(), getHeight());
            Canvas rec = node.beginRecording();
            try { super.dispatchDraw(rec); } finally { node.endRecording(); }
            cv.drawRenderNode(node);
        }
    }

    /** A pane of glass over `page`, with its own children on top. */
    static final class Pane extends FrameLayout implements ViewTreeObserver.OnPreDrawListener {
        final Backdrop page;
        final float radius, density;
        final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF box = new RectF();
        final int[] at = new int[2], from = new int[2];
        RenderNode lens;

        /** `radius` in pixels. */
        Pane(Context c, Backdrop page, float radius) {
            super(c);
            this.page = page;
            this.radius = radius;
            density = getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(density);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Math.min(radius, Math.min(v.getWidth(), v.getHeight()) / 2f)); }
            });
            setClipToOutline(true);
            setElevation(10 * density);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); getViewTreeObserver().addOnPreDrawListener(this); }

        @Override protected void onDetachedFromWindow() { getViewTreeObserver().removeOnPreDrawListener(this); super.onDetachedFromWindow(); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            box.set(density / 2, density / 2, w - density / 2, h - density / 2);
            // light falls from the top left: a bright edge there, a faint one across from it
            rim.setShader(new LinearGradient(0, 0, w * 0.4f, h, new int[]{0x66FFFFFF, 0x14FFFFFF, 0x33FFFFFF}, new float[]{0, 0.55f, 1}, Shader.TileMode.CLAMP));
            tint.setShader(page.live ? new LinearGradient(0, 0, 0, h, 0x8C16161B, 0xA60B0B0E, Shader.TileMode.CLAMP) : new LinearGradient(0, 0, 0, h, 0xF51E1E24, 0xF5151519, Shader.TileMode.CLAMP));
            if (page.live && w > 0 && h > 0) shape(w, h);
        }

        @TargetApi(31) void shape(int w, int h) {
            if (lens == null) lens = new RenderNode("glass");
            lens.setPosition(0, 0, w, h);
            float blur = 14 * density;
            RenderEffect soft = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP);
            lens.setRenderEffect(Build.VERSION.SDK_INT >= 33 ? Bend.over(soft, w, h, Math.min(radius, Math.min(w, h) / 2f), density) : soft);
        }

        /** Every frame the window draws: the page may have moved under the glass, so the lens takes it again (only its display list: a few calls). */
        @Override public boolean onPreDraw() {
            if (lens != null && page.node != null && page.node.hasDisplayList() && getWidth() > 0 && isShown()) record();
            return true;
        }

        @TargetApi(31) void record() {
            getLocationInWindow(at);
            page.getLocationInWindow(from);
            Canvas c = lens.beginRecording();
            try {
                c.drawColor(Home.BG);
                c.translate(from[0] - at[0], from[1] - at[1]);
                c.drawRenderNode(page.node);
            } finally { lens.endRecording(); }
        }

        @Override protected void onDraw(Canvas cv) {
            float r = Math.min(radius, Math.min(getWidth(), getHeight()) / 2f);
            if (lens != null && cv.isHardwareAccelerated()) {
                if (!lens.hasDisplayList() && page.node != null && page.node.hasDisplayList()) record();
                if (lens.hasDisplayList()) cv.drawRenderNode(lens);
            }
            cv.drawRoundRect(box, r, r, tint);
            cv.drawRoundRect(box, r, r, rim);
        }
    }

    /** The lens: inside the rim the picture is pulled in from further away the closer to the edge, and colours come through a little stronger. */
    @TargetApi(33) private static final class Bend {
        static final String LENS =
            "uniform shader page; uniform float2 size; uniform float radius; uniform float rim; uniform float pull;"
            + "half4 main(float2 p) {"
            + "  float2 c = size * 0.5; float2 q = abs(p - c) - (c - radius);"
            + "  float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;"
            + "  float2 s = sign(p - c);"
            + "  float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(q) * s : (q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y));"
            + "  float t = clamp(1.0 + d / rim, 0.0, 1.0);"
            + "  float k = 1.0 - sqrt(max(0.0, 1.0 - t * t));"
            + "  half4 o = page.eval(clamp(p - n * k * pull, float2(0.5), size - 0.5));"
            + "  half g = dot(o.rgb, half3(0.3, 0.59, 0.11));"
            + "  return half4(clamp(mix(half3(g), o.rgb, 1.6) + half(k * 0.06), 0.0, 1.0), 1.0);"
            + "}";

        static RenderEffect over(RenderEffect soft, int w, int h, float radius, float density) {
            RuntimeShader s = new RuntimeShader(LENS);
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("radius", radius);
            s.setFloatUniform("rim", 18 * density);
            s.setFloatUniform("pull", 26 * density);
            return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(s, "page"), soft);
        }
    }

    private Glass() { }
}
