package com.runeprofile.autosync;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CollectionLogItemsTest {
    private static final int WHIP = 4151;
    private static final int SHARDS = 34669;
    private static final long NOW = 1_000_000;

    private final CollectionLogItems items = new CollectionLogItems();

    private static Map<Integer, Integer> map(int... pairs) {
        Map<Integer, Integer> map = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private CollectionLogItems.Payload sync() {
        CollectionLogItems.Payload payload = items.buildPayload();
        items.onSyncSucceeded(payload);
        return payload;
    }

    @Test
    public void duplicateIsSentAsAnIncrease() {
        items.addLoot(WHIP, 1, false, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(), payload.items);
        assertEquals(map(WHIP, 1), payload.deltas);
        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void aNewItemIsJustListedForAMoment() {
        assertFalse(items.isJustListedAsNew(WHIP, NOW));
        items.creditNewItem(WHIP, true, NOW);
        sync();
        assertTrue(items.isJustListedAsNew(WHIP, NOW + 60_000));
        assertFalse(items.isJustListedAsNew(WHIP, NOW + CollectionLogItems.NEW_ITEM_CHEST_WINDOW_MILLIS + 1));
    }

    @Test
    public void newItemWithoutLootIsSentAsOne() {
        items.creditNewItem(WHIP, true, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 1), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void lootBeforeTheNewItemIsItsQuantity() {
        items.addLoot(SHARDS, 93, false, NOW);
        items.creditNewItem(SHARDS, true, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(SHARDS, 93), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void lootAfterTheNewItemIsTheSameDrop() {
        items.creditNewItem(WHIP, true, NOW);
        items.addLoot(WHIP, 1, false, NOW + 1000);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 1), payload.items);
        assertEquals(map(), payload.deltas);
    }

    // A raid can credit its purple before the chest is opened and synced
    @Test
    public void chestOpenedAfterTheNewItemSyncedIsNotADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        sync();

        assertEquals(0, items.addLoot(WHIP, 1, true, NOW + 60_000));
        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void chestOpenedWhileTheNewItemIsBeingSyncedIsNotADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        CollectionLogItems.Payload inFlight = items.buildPayload();
        assertEquals(0, items.addLoot(WHIP, 1, true, NOW + 60_000));
        items.onSyncSucceeded(inFlight);
        assertEquals(map(), sync().deltas);
    }

    @Test
    public void chestOpenedAfterTheNewItemFailedToSyncIsNotADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        items.onSyncFailed(items.buildPayload(), false);
        items.addLoot(WHIP, 1, true, NOW + 60_000);
        assertEquals(map(WHIP, 1), sync().items);
    }

    @Test
    public void aNewItemIsUnsentUntilASyncSucceeds() {
        assertFalse(items.hasUnsentChanges());
        items.creditNewItem(WHIP, true, NOW);
        assertTrue(items.hasUnsentChanges());
        items.onSyncFailed(items.buildPayload(), false);
        assertTrue(items.hasUnsentChanges());
        assertTrue(items.hasUnsentNewItems());
        sync();
        assertFalse(items.hasUnsentChanges());
        assertFalse(items.hasUnsentNewItems());
    }

    @Test
    public void anIncreaseOnAKnownCountIsUnsentAfterAFailedSync() {
        items.onTransmitted(map(WHIP, 2));
        sync();
        items.onTransmitted(map(WHIP, 2));
        items.addLoot(WHIP, 1, false, NOW);
        items.onSyncFailed(items.buildPayload(), false);
        assertTrue(items.hasUnsentChanges());
    }

    @Test
    public void stackLargerThanTheSyncedNewItemSendsTheRest() {
        items.creditNewItem(SHARDS, true, NOW);
        sync();

        assertEquals(92, items.addLoot(SHARDS, 93, true, NOW + 60_000));
        assertEquals(map(SHARDS, 92), items.pendingDeltas());
    }

    @Test
    public void onlyTheFirstLootAfterANewItemIsAbsorbed() {
        items.creditNewItem(WHIP, true, NOW);
        sync();
        items.addLoot(WHIP, 1, false, NOW + 1000);

        assertEquals(1, items.addLoot(WHIP, 1, false, NOW + 2000));
    }

    @Test
    public void lootLongAfterTheNewItemIsADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        sync();

        assertEquals(1, items.addLoot(WHIP, 1, false, NOW + CollectionLogItems.NEW_ITEM_LOOT_WINDOW_MILLIS + 1));
    }

    // A shop or quest item has no loot event; a kill shortly after is a duplicate
    @Test
    public void npcLootSoonAfterTheNewItemIsADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        sync();

        assertEquals(1, items.addLoot(WHIP, 1, false, NOW + 60_000));
    }

    @Test
    public void failedSyncAfterAnAccountSwitchHandsNothingBack() {
        items.addLoot(WHIP, 1, false, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.clear();

        items.onSyncFailed(payload, false);

        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void failedSyncKeepsIncreasesATransmitDidNotCarry() {
        items.addLoot(WHIP, 1, false, NOW);
        items.addLoot(SHARDS, 5, false, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.onTransmitted(map(WHIP, 7));

        items.onSyncFailed(payload, false);

        assertEquals(map(SHARDS, 5), items.pendingDeltas());
    }

    @Test
    public void itemsObtainedWhileAwayExpectNoLoot() {
        items.creditNewItem(WHIP, false, NOW);
        sync();

        assertEquals(1, items.addLoot(WHIP, 1, false, NOW + 1000));
    }

    @Test
    public void transmitReplacesPendingIncreasesForItsItems() {
        items.addLoot(WHIP, 1, false, NOW);
        items.addLoot(SHARDS, 5, false, NOW);
        items.onTransmitted(map(WHIP, 7));

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 7), payload.items);
        assertEquals(map(SHARDS, 5), payload.deltas);
    }

    @Test
    public void chestOpenedAfterALogReadThatCountedItsNewItemAddsNothing() {
        items.creditNewItem(WHIP, true, NOW);
        items.onTransmitted(map(WHIP, 1));

        assertEquals(0, items.addLoot(WHIP, 1, true, NOW + 60_000));
    }

    @Test
    public void lootAfterATransmitIsAddedToItsCount() {
        items.onTransmitted(map(WHIP, 7));
        items.addLoot(WHIP, 1, false, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 8), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void failedSyncHandsIncreasesBack() {
        items.addLoot(WHIP, 1, false, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.addLoot(WHIP, 2, false, NOW);

        items.onSyncFailed(payload, false);

        assertEquals(map(WHIP, 3), items.pendingDeltas());
    }

    @Test
    public void failedSyncDropsIncreasesATransmitReplaced() {
        items.addLoot(WHIP, 1, false, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.onTransmitted(map(WHIP, 7));

        items.onSyncFailed(payload, false);

        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void expectedFollowsSyncedIncreases() {
        items.onTransmitted(map(WHIP, 7));
        sync();
        items.addLoot(WHIP, 1, false, NOW);
        sync();
        items.addLoot(WHIP, 1, false, NOW);

        assertEquals(map(WHIP, 9), items.expected());
        assertTrue(!items.hasUnsyncedItems());
    }

    @Test
    public void lootWhileTheLogIsBeingReadIsAddedToItsCount() {
        items.addLoot(WHIP, 1, false, NOW);
        items.onItemRead(WHIP);
        items.addLoot(WHIP, 1, false, NOW);
        items.onTransmitted(map(WHIP, 5));

        assertEquals(map(WHIP, 6), sync().items);
    }

    @Test
    public void lootSyncedWhileTheLogIsBeingReadIsStillInItsCount() {
        items.onItemRead(WHIP);
        items.addLoot(WHIP, 1, false, NOW);
        sync();
        items.onTransmitted(map(WHIP, 5));

        assertEquals(map(WHIP, 6), sync().items);
    }

    @Test
    public void itemObtainedWhileTheLogIsBeingReadIsStillNew() {
        items.onItemRead(WHIP);
        items.creditNewItem(WHIP, true, NOW);
        items.onTransmitted(map(WHIP, 0));

        assertTrue(items.hasUnsentNewItems());
        assertEquals(map(WHIP, 1), sync().items);
    }

    @Test
    public void aSyncThatMayHaveArrivedIsNotAddedTwice() {
        items.addLoot(WHIP, 1, false, NOW);
        items.creditNewItem(SHARDS, true, NOW);
        items.addLoot(SHARDS, 93, false, NOW);
        items.onSyncFailed(items.buildPayload(), true);

        CollectionLogItems.Payload payload = sync();
        assertEquals(map(SHARDS, 93), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void anIncreaseOnAKnownCountIsSentAgainAsThatCount() {
        items.onTransmitted(map(WHIP, 5));
        items.addLoot(WHIP, 1, false, NOW);
        items.onSyncFailed(items.buildPayload(), true);

        assertEquals(map(WHIP, 6), sync().items);
        assertFalse(items.hasUnsentChanges());
    }

    @Test
    public void viewingAnotherLogAfterAFailedSyncKeepsWhatWasLooted() {
        items.onTransmitted(map(WHIP, 5));
        items.addLoot(WHIP, 1, false, NOW);
        items.creditNewItem(SHARDS, true, NOW);
        items.addLoot(SHARDS, 3, false, NOW);
        items.onSyncFailed(items.buildPayload(), false);
        items.clearTransmitted();

        CollectionLogItems.Payload payload = sync();
        assertEquals(map(SHARDS, 3), payload.items);
        assertEquals(map(WHIP, 1), payload.deltas);
    }

    @Test
    public void aStackFromAChestOpenedAfterAFailedSyncIsWhole() {
        items.creditNewItem(SHARDS, true, NOW);
        items.onSyncFailed(items.buildPayload(), false);
        items.addLoot(SHARDS, 93, true, NOW + 60_000);

        assertEquals(map(SHARDS, 93), sync().items);
    }

    @Test
    public void aSyncFinishingAfterAnAccountSwitchIsNotTheNewAccounts() {
        items.creditNewItem(WHIP, true, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.clear();
        items.onSyncSucceeded(payload);
        items.creditNewItem(WHIP, false, NOW);

        assertEquals(map(WHIP, 1), sync().items);
    }
}
