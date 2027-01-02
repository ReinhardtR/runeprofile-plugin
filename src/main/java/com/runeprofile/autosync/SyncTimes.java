package com.runeprofile.autosync;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * The moments the API wants a sync at: when a competition starts or ends.
 */
final class SyncTimes {
    /** Everyone of a clan has the same moment, so they don't all sync in the same second. */
    static final int SPREAD_MILLIS = 60 * 1000;
    private static final long MAX_AHEAD_MILLIS = 25L * 60 * 60 * 1000;
    private static final int MAX_TIMES = 20;

    private SyncTimes() {
    }

    /** In milliseconds since 1970, without those that passed or make no sense. */
    static Set<Long> parse(Collection<String> times, long now) {
        Set<Long> parsed = new TreeSet<>();
        for (String time : times) {
            try {
                long at = Instant.parse(time).toEpochMilli();
                if (at > now && at <= now + MAX_AHEAD_MILLIS && parsed.size() < MAX_TIMES) {
                    parsed.add(at);
                }
            } catch (DateTimeException | NullPointerException ignored) {
                // The others still count
            }
        }
        return parsed;
    }
}
