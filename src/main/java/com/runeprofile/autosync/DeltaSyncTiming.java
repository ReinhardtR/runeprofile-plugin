package com.runeprofile.autosync;

/**
 * When quantity increases from loot are sent. They wait for a quiet spell so a
 * kill streak becomes one sync, but never longer than a cap so steady killing
 * still syncs.
 */
final class DeltaSyncTiming {
    static final long QUIET_MILLIS = 3 * 60 * 1000;
    static final long MAX_WAIT_MILLIS = 10 * 60 * 1000;

    private DeltaSyncTiming() {
    }

    /**
     * @param batchStartedAt when the first increase still waiting was recorded
     * @param now            when the latest one was
     */
    static long dueAt(long batchStartedAt, long now) {
        return Math.min(now + QUIET_MILLIS, batchStartedAt + MAX_WAIT_MILLIS);
    }
}
