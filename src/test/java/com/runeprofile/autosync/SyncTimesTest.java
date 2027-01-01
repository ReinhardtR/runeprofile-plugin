package com.runeprofile.autosync;

import org.junit.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;

public class SyncTimesTest {
    private static final long NOW = Instant.parse("2027-01-02T12:00:00Z").toEpochMilli();

    @Test
    public void keepsWhatIsAhead() {
        assertEquals(
                new HashSet<>(Arrays.asList(NOW + 60_000, NOW + 3_600_000)),
                SyncTimes.parse(Arrays.asList("2027-01-02T13:00:00Z", "2027-01-02T12:01:00.000Z", "2027-01-02T12:01:00Z"), NOW));
    }

    @Test
    public void leavesOutWhatPassedOrMakesNoSense() {
        assertEquals(Collections.emptySet(),
                SyncTimes.parse(Arrays.asList("2027-01-02T12:00:00Z", "2027-02-02T12:00:00Z", "soon", "", null), NOW));
    }
}
