package me.champdev.weblock;

/**
 * When a second site joins in. The best site starts alone; when it takes longer than it usually does, the next best one is opened
 * behind it and the first stream that really delivers video is played ("hedged requests": a spare is only paid for in the slow
 * cases). Never more than two pages at once. Plain Java: test/EngineTest.java runs it; desktop/core/src/engine.rs is the same.
 */
final class Race {
    static final int MAX_PAGES = 2;
    static final long FIRST_TIME_MS = 5000, MIN_MS = 2500, MAX_MS = 8000;
    /** A stream counts as working for its site once it has really played this long. */
    static final long PROVEN_MS = 30000;
    /** A site whose stream is being tested when its time is up gets this much longer. */
    static final long TEST_MS = 15000;
    /** A spare stream's address is trusted this long; older ones are looked up again (signed addresses run out). */
    static final long SPARE_FRESH_MS = 10 * 60000;

    /** How long the first site gets alone: one and a half times what it usually takes, 5 s for a site with no history. */
    static long delay(double avgMs) {
        return avgMs <= 0 ? FIRST_TIME_MS : (long) Math.max(MIN_MS, Math.min(MAX_MS, avgMs * 1.5));
    }

    /** A site without a video after this long has failed: 20 s (12 more when it has to search), up to 30 for one that is known to be slow. */
    static long limit(double avgMs, boolean searches) {
        return (long) Math.max(20000, Math.min(30000, avgMs * 2)) + (searches ? 12000 : 0);
    }

    /** A page that is slow to load is no dead one (a weak TV, a thin line): time it still gets when its limit is up, 0 = none. */
    static long more(long sinceStart, long sinceLoaded) {
        if (sinceLoaded < 0) return sinceStart < 40000 ? 5000 : 0;
        return sinceStart < 50000 ? Math.max(0, 10000 - sinceLoaded) : 0;
    }

    /** A page that says itself that it cannot play gets this much longer: some go on to another server by themselves. */
    static final long TROUBLE_MS = 6000;
    /** In the player: an empty buffer for this long gets a spare ready; with the spare there, or nothing coming in, the film moves on. */
    static final long SPARE_AFTER_MS = 3000, MOVE_MS = 6000, STUCK_MS = 12000, TRICKLE_MS = 30000, TRICKLE_BYTES = 512 << 10;

    /** The player's buffer has been empty for `ms` and `bytes` came in since: this stream is given up. */
    static boolean dead(long ms, long bytes, boolean spareReady, boolean started) {
        if (!started) ms -= spareReady ? 2000 : 8000;   // the first picture: a weak device is busy with opening the player too
        if (bytes > TRICKLE_BYTES) return ms >= (spareReady ? STUCK_MS : TRICKLE_MS);   // a slow line still moves
        return ms >= (spareReady ? MOVE_MS : STUCK_MS);
    }

    private Race() { }
}
