package com.runeprofile.data;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ClanSyncResultTest {
    @Test
    public void saysWhatHappened() {
        assertEquals("Your clan is synced: 1 member left and 2 ranks changed.", describe("applied", 1, 2));
        assertEquals("1 player on RuneProfile isn't in the clan anymore. Confirm the list there to remove them.", describe("waiting", 1, 0));
        assertEquals("89 players on RuneProfile aren't in the clan anymore. Confirm the list there to remove them.", describe("waiting", 89, 3));
        assertEquals("Your clan's list is on RuneProfile. Confirm it there to finish.", describe("waiting", 0, 3));
        assertEquals("Your clan is already up to date.", describe("unchanged", 0, 0));
        assertEquals("Your clan is already up to date.", describe(null, 0, 0));
    }

    private static String describe(String result, int leavers, int rankChanges) {
        return new ClanSyncResult(result, leavers, rankChanges, null).describe();
    }
}
