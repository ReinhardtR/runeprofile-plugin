package com.runeprofile.autosync;

import net.runelite.http.api.loottracker.LootRecordType;
import net.runelite.client.game.ItemStack;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static com.runeprofile.autosync.LootTrackerFallbackSubscriber.isCovered;
import static com.runeprofile.autosync.LootTrackerFallbackSubscriber.takenOff;
import static com.runeprofile.autosync.LootTrackerFallbackSubscriber.withoutTakenOff;
import static org.junit.Assert.assertEquals;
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

    private static final int SPEAR = 11824;
    private static final int HASTA = 11889;
    private static final int NEST = 5075;

    private static List<ItemStack> received(Map<Integer, Integer> before, Map<Integer, Integer> after, ItemStack... loot) {
        return withoutTakenOff(List.of(loot), takenOff(before, after));
    }

    @Test
    public void gearSwappedWhileLootingIsNotLoot() {
        assertEquals(List.of(new ItemStack(NEST, 1)), received(Map.of(HASTA, 1), Map.of(SPEAR, 1),
                new ItemStack(HASTA, 1), new ItemStack(NEST, 1)));
        assertEquals(List.of(), received(Map.of(SPEAR, 1), Map.of(), new ItemStack(SPEAR, 1)));
    }

    @Test
    public void lootOfAnItemTakenOffStillCounts() {
        assertEquals(List.of(new ItemStack(SPEAR, 1)), received(Map.of(SPEAR, 1), Map.of(HASTA, 1),
                new ItemStack(SPEAR, 2)));
    }

    @Test
    public void lootOfAWornItemStillCounts() {
        assertEquals(List.of(new ItemStack(SPEAR, 1)), received(Map.of(SPEAR, 1), Map.of(SPEAR, 1),
                new ItemStack(SPEAR, 1)));
    }

    @Test
    public void gearIsOnlyLeftOutOnce() {
        Map<Integer, Integer> takenOff = takenOff(Map.of(SPEAR, 1), Map.of());
        assertEquals(List.of(), withoutTakenOff(List.of(new ItemStack(SPEAR, 1)), takenOff));
        assertEquals(1, withoutTakenOff(List.of(new ItemStack(SPEAR, 1)), takenOff).size());
    }
}
