package com.runeprofile.autosync;

import net.runelite.client.game.ItemStack;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UnclaimedChestLootTest {
    private static final int CHEST = 1029;
    private static final ItemStack TOADFLAX = new ItemStack(3049, 26);
    private static final ItemStack SHARDS = new ItemStack(34669, 93);

    private final UnclaimedChestLoot loot = new UnclaimedChestLoot();

    @Test
    public void unclaimedLootIsReadOnce() {
        assertTrue(loot.markRead(CHEST, Arrays.asList(TOADFLAX, SHARDS)));
        assertFalse(loot.markRead(CHEST, Arrays.asList(SHARDS, TOADFLAX)));
        assertFalse(loot.markRead(CHEST, Collections.singletonList(SHARDS)));
    }

    @Test
    public void nextRaidIsReadWhetherOrNotTheLastOneWasClaimed() {
        assertTrue(loot.markRead(CHEST, Arrays.asList(TOADFLAX, SHARDS)));
        assertTrue(loot.markRead(CHEST, Collections.singletonList(new ItemStack(34669, 94))));
        loot.onEmptied(CHEST);
        assertTrue(loot.markRead(CHEST, Collections.singletonList(new ItemStack(34669, 94))));
    }
}
