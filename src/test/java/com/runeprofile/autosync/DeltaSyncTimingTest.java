package com.runeprofile.autosync;

import org.junit.Test;

import static com.runeprofile.autosync.DeltaSyncTiming.MAX_WAIT_MILLIS;
import static com.runeprofile.autosync.DeltaSyncTiming.QUIET_MILLIS;
import static org.junit.Assert.assertEquals;

public class DeltaSyncTimingTest {
    @Test
    public void waitsForAQuietSpell() {
        assertEquals(QUIET_MILLIS, DeltaSyncTiming.dueAt(0, 0));
        assertEquals(60_000 + QUIET_MILLIS, DeltaSyncTiming.dueAt(0, 60_000));
    }

    @Test
    public void steadyLootStillSyncsWithinTheCap() {
        long now = MAX_WAIT_MILLIS - 1000;
        assertEquals(MAX_WAIT_MILLIS, DeltaSyncTiming.dueAt(0, now));
    }
}
