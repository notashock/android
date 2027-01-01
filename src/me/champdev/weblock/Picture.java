package me.champdev.weblock;

/**
 * Where the picture goes on the screen: the sizes the player's picture button steps through, and the stages a pinch stops at.
 * Plain Java: test/EngineTest.java runs it.
 */
final class Picture {
    /** FIT: all of it, nothing cut (the default). FILL: covers the screen. Above 0: cut to that shape, then as big as fits. */
    static final float FIT = 0, FILL = -1, STRETCH = -2;
    static final float[] MODES = {FIT, FILL, 16 / 9f, 4 / 3f, 2f, 2.39f, STRETCH};
    static final String[] NAMES = {null, null, "16:9", "4:3", "18:9", "21:9", null};
    static final float MAX_PINCH = 3;

    /**
     * @param r the video's shape (width / height); @param pinch how much bigger than FIT, for FIT only;
     * @param barX,barY the share of the picture, each side, that is black bars baked into the video (0 = none)
     * @return {width, height} of the part that is seen, {width, height} of the whole picture behind it, all about the same middle
     */
    static float[] place(float w, float h, float r, float mode, float pinch, float barX, float barY) {
        float pw, ph;
        if (mode == STRETCH) { pw = w / (1 - 2 * barX); ph = h / (1 - 2 * barY); return new float[]{w, h, pw, ph}; }
        if (mode > 0) {
            float seenW = Math.min(r, mode), seenH = r > mode ? 1 : r / mode, k = Math.min(w / seenW, h / seenH);
            return new float[]{seenW * k, seenH * k, r * k, k};
        }
        ph = Math.min(w / r, h) * (mode == FILL ? fill(w, h, r, barX, barY) : pinch);
        pw = ph * r;
        return new float[]{Math.min(w, pw), Math.min(h, ph), pw, ph};
    }

    /** How much bigger than FIT the picture is when it covers the screen. */
    static float fill(float w, float h, float r, float barX, float barY) {
        return Math.max(w / (r * (1 - 2 * barX)), h / (1 - 2 * barY)) / Math.min(w / r, h);
    }

    /** What a pinch stops at: all of the picture, the screen covered, and then half as big again, twice and three times. */
    static float[] stages(float fill) {
        float[] out = {1, 0, 0, 0, 0};
        int n = 1;
        boolean put = fill < 1.04f || fill > MAX_PINCH;   // the picture has the screen's shape: one stage for both
        for (float s : new float[]{1.5f, 2, MAX_PINCH}) {
            if (!put && fill < s * 1.08f) { out[n++] = fill; put = true; if (fill > s * 0.92f) continue; }
            out[n++] = s;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    static float nearest(float scale, float[] stages) {
        float best = stages[0];
        for (float s : stages) if (Math.abs(Math.log(scale / s)) < Math.abs(Math.log(scale / best))) best = s;
        return best;
    }

    /** While the fingers move: the picture follows them, and holds still around each stage. */
    static float held(float scale, float[] stages) {
        float s = nearest(scale, stages);
        return Math.abs(scale / s - 1) < 0.07f ? s : scale;
    }

    private Picture() { }
}
