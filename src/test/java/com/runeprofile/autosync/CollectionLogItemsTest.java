package com.runeprofile.autosync;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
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
        items.addLoot(WHIP, 1, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(), payload.items);
        assertEquals(map(WHIP, 1), payload.deltas);
        assertEquals(0, items.pendingDeltaCount());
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
        items.addLoot(SHARDS, 93, NOW);
        items.creditNewItem(SHARDS, true, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(SHARDS, 93), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void lootAfterTheNewItemIsTheSameDrop() {
        items.creditNewItem(WHIP, true, NOW);
        items.addLoot(WHIP, 1, NOW + 1000);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 1), payload.items);
        assertEquals(map(), payload.deltas);
    }

    // A raid can credit its purple before the chest is opened and synced
    @Test
    public void chestOpenedAfterTheNewItemSyncedIsNotADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        sync();

        assertEquals(0, items.addLoot(WHIP, 1, NOW + 60_000));
        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void stackLargerThanTheSyncedNewItemSendsTheRest() {
        items.creditNewItem(SHARDS, true, NOW);
        sync();

        assertEquals(92, items.addLoot(SHARDS, 93, NOW + 60_000));
        assertEquals(map(SHARDS, 92), items.pendingDeltas());
    }

    @Test
    public void onlyTheFirstLootAfterANewItemIsAbsorbed() {
        items.creditNewItem(WHIP, true, NOW);
        sync();
        items.addLoot(WHIP, 1, NOW + 1000);

        assertEquals(1, items.addLoot(WHIP, 1, NOW + 2000));
    }

    @Test
    public void lootLongAfterTheNewItemIsADuplicate() {
        items.creditNewItem(WHIP, true, NOW);
        sync();

        assertEquals(1, items.addLoot(WHIP, 1, NOW + CollectionLogItems.NEW_ITEM_LOOT_WINDOW_MILLIS + 1));
    }

    @Test
    public void itemsObtainedWhileAwayExpectNoLoot() {
        items.creditNewItem(WHIP, false, NOW);
        sync();

        assertEquals(1, items.addLoot(WHIP, 1, NOW + 1000));
    }

    @Test
    public void transmitReplacesPendingIncreasesForItsItems() {
        items.addLoot(WHIP, 1, NOW);
        items.addLoot(SHARDS, 5, NOW);
        items.storeTransmitted(WHIP, 7);
        items.onTransmitted(map(WHIP, 7));

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 7), payload.items);
        assertEquals(map(SHARDS, 5), payload.deltas);
    }

    @Test
    public void chestOpenedAfterALogReadThatCountedItsNewItemAddsNothing() {
        items.creditNewItem(WHIP, true, NOW);
        items.storeTransmitted(WHIP, 1);
        items.onTransmitted(map(WHIP, 1));

        assertEquals(0, items.addLoot(WHIP, 1, NOW + 60_000));
    }

    @Test
    public void lootAfterATransmitIsAddedToItsCount() {
        items.storeTransmitted(WHIP, 7);
        items.onTransmitted(map(WHIP, 7));
        items.addLoot(WHIP, 1, NOW);

        CollectionLogItems.Payload payload = sync();

        assertEquals(map(WHIP, 8), payload.items);
        assertEquals(map(), payload.deltas);
    }

    @Test
    public void failedSyncHandsIncreasesBack() {
        items.addLoot(WHIP, 1, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.addLoot(WHIP, 2, NOW);

        items.onSyncFailed(payload);

        assertEquals(map(WHIP, 3), items.pendingDeltas());
    }

    @Test
    public void failedSyncDropsIncreasesATransmitReplaced() {
        items.addLoot(WHIP, 1, NOW);
        CollectionLogItems.Payload payload = items.buildPayload();
        items.storeTransmitted(WHIP, 7);
        items.onTransmitted(map(WHIP, 7));

        items.onSyncFailed(payload);

        assertEquals(0, items.pendingDeltaCount());
    }

    @Test
    public void expectedFollowsSyncedIncreases() {
        items.storeTransmitted(WHIP, 7);
        sync();
        items.addLoot(WHIP, 1, NOW);
        sync();
        items.addLoot(WHIP, 1, NOW);

        assertEquals(map(WHIP, 9), items.expected());
        assertTrue(!items.hasUnsyncedItems());
    }
}
