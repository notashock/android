package me.champdev.weblock;

/**
 * What to do when a film stops: the cheapest thing that can work first. The same address again, then a fresh address from the same
 * page, then the title on another site, and only then give up. Plain Java: test/EngineTest.java runs it; the Windows app has the
 * same ladder in desktop/core/src/engine.rs.
 */
final class Recovery {
    enum Trouble {
        NETWORK,   // no answer, cut off, timed out
        STALLED,   // still "playing", but nothing has come in for a long while
        REFUSED,   // the address ran out or was turned down (401, 403, 410)
        GONE,      // the server says it is not there or is broken (404, 5xx)
        BAD_DATA   // what came is not video, or this device cannot decode it
    }

    enum Step { WAIT_FOR_NETWORK, RETRY, REFRESH, SPARE, GIVE_UP }

    static final int RETRIES = 2, REFRESHES = 1;
    static final long CALM_MS = 120000;   // this much smooth playback and the count starts over

    private int retries, refreshes;

    static Trouble of(int httpStatus, boolean badData) {
        if (httpStatus == 401 || httpStatus == 403 || httpStatus == 410) return Trouble.REFUSED;
        if (httpStatus >= 400) return Trouble.GONE;
        return badData ? Trouble.BAD_DATA : Trouble.NETWORK;
    }

    /** @param canRefresh the page the stream came from is known; @param canSpare another site is left for this title; @param ready its stream is found already */
    Step next(Trouble t, boolean online, boolean canRefresh, boolean canSpare, boolean ready) {
        if (!online) return Step.WAIT_FOR_NETWORK;   // every address fails alike without a network: none of them is used up
        if (ready && (t != Trouble.NETWORK || retries > 0)) return Step.SPARE;   // a second's work, sooner than asking this site again
        if (t == Trouble.NETWORK && retries < RETRIES || t == Trouble.STALLED && retries < 1) { retries++; return Step.RETRY; }
        // another address of the same file would hold the same bytes
        if (t != Trouble.BAD_DATA && canRefresh && refreshes < REFRESHES) { refreshes++; return Step.REFRESH; }
        return canSpare ? Step.SPARE : Step.GIVE_UP;
    }

    /** Playing well again for `ms`, or on another site: the next trouble starts at the first step. */
    void calm(long ms) { if (ms >= CALM_MS) reset(); }

    void reset() { retries = refreshes = 0; }
}
