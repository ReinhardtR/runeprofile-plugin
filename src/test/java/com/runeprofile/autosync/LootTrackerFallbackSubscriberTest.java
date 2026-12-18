package com.runeprofile.autosync;

import net.runelite.http.api.loottracker.LootRecordType;
import org.junit.Test;

import static com.runeprofile.autosync.LootTrackerFallbackSubscriber.isCovered;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LootTrackerFallbackSubscriberTest {
    @Test
    public void feedSourcesAreCovered() {
        assertTrue(isCovered(LootRecordType.NPC, "Mithril dragon"));
        assertTrue(isCovered(LootRecordType.PICKPOCKET, "Master Farmer"));
        assertTrue(isCovered(LootRecordType.PLAYER, "Someone"));
    }

    @Test
    public void chestsWeReadAreCovered() {
        assertTrue(isCovered(LootRecordType.EVENT, "Fractured Archive"));
        assertTrue(isCovered(LootRecordType.EVENT, "Theatre of Blood"));
        assertTrue(isCovered(LootRecordType.EVENT, "Clue Scroll (Elite)"));
        assertTrue(isCovered(LootRecordType.EVENT, "Loot Chest"));
    }

    @Test
    public void otherEventsFallBackToTheLootTracker() {
        assertFalse(isCovered(LootRecordType.EVENT, "Supply crate (Wintertodt)"));
        assertFalse(isCovered(LootRecordType.EVENT, "Guardians of the Rift"));
        assertFalse(isCovered(LootRecordType.EVENT, "Doom of Mokhaiotl"));
        assertFalse(isCovered(LootRecordType.UNKNOWN, "Something new"));
    }
}
