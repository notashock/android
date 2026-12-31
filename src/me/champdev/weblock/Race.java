package me.champdev.weblock;

/**
 * When a second site joins in. The best site starts alone; when it takes longer than it usually does, the next best one is opened
 * behind it and the first stream that really delivers video is played ("hedged requests": a spare is only paid for in the slow
 * cases). Never more than two pages at once. Plain Java: test/EngineTest.java runs it; desktop/core/src/engine.rs is the same.
 */
final class Race {
    static final int MAX_PAGES = 2;
    static final long FIRST_TIME_MS = 8000, MIN_MS = 4000, MAX_MS = 15000;
    /** A stream counts as working for its site once it has really played this long. */
    static final long PROVEN_MS = 30000;
    /** A site whose stream is being tested when its time is up gets this much longer. */
    static final long TEST_MS = 15000;
    /** A spare stream's address is trusted this long; older ones are looked up again (signed addresses run out). */
    static final long SPARE_FRESH_MS = 10 * 60000;

    /** How long the first site gets alone: one and a half times what it usually takes, 8 s for a site with no history. */
    static long delay(double avgMs) {
        return avgMs <= 0 ? FIRST_TIME_MS : (long) Math.max(MIN_MS, Math.min(MAX_MS, avgMs * 1.5));
    }

    private Race() { }
}
