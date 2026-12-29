package com.runeprofile.autosync;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What the plugin knows about collection log items between syncs, and how it
 * turns that into a payload. Three kinds of knowledge, from most to least
 * authoritative:
 * <ul>
 * <li>quantities read from a collection log transmit, sent as they are;</li>
 * <li>items the game listed as newly obtained, sent with the quantity looted
 * alongside them, or 1;</li>
 * <li>quantities looted of items already obtained, sent as increases the server
 * adds to what it has.</li>
 * </ul>
 * Thread safe: the game, the scheduler and HTTP callbacks all reach it.
 * <p>
 * See docs/loot-tracking.md.
 */
class CollectionLogItems {
    /**
     * How long after the game lists an item as new its loot may still show up
     * as the same drop rather than a duplicate. Loot events land within a tick
     * or two of the credit, but the log can credit an item before its chest is
     * opened (a raid's unique), so chests get longer. Unclaimed loot can wait
     * longer still; the next full log read corrects a count then.
     */
    static final long NEW_ITEM_LOOT_WINDOW_MILLIS = 10 * 1000;
    static final long NEW_ITEM_CHEST_WINDOW_MILLIS = 30 * 60 * 1000;

    /** The server applies no more of an increase than this per sync. */
    static final int MAX_INCREASE_PER_SYNC = 1000;

    private static final class AwaitingLoot {
        final long creditedAt;
        // What the new item was put in a payload with; 0 until then
        int sentQuantity;

        AwaitingLoot(long creditedAt) {
            this.creditedAt = creditedAt;
        }
    }

    // item id -> quantity read from a transmit
    private final Map<Integer, Integer> stored = new HashMap<>();
    private final Set<Integer> newItemIds = new HashSet<>();
    // item id -> quantity looted since the last sync
    private final Map<Integer, Integer> deltas = new HashMap<>();
    private final Map<Integer, AwaitingLoot> awaitingLoot = new HashMap<>();
    // item id -> quantity this session's syncs left on the server
    private final Map<Integer, Integer> synced = new HashMap<>();

    // Items the transmit in progress has sent, by id
    private final Map<Integer, Reading> reading = new HashMap<>();

    // The new items the last payload took, with their quantity
    private final Map<Integer, Integer> newItemsSent = new HashMap<>();

    // What happened since the last payload was built, so a failed sync does
    // not hand back increases a transmit or an account switch replaced
    private final Set<Integer> transmittedSinceDrain = new HashSet<>();
    private boolean clearedSinceDrain;

    /** An item in the transmit in progress, and what came after it was sent. */
    private static final class Reading {
        final int quantity;
        final int tick;
        int lootedSince;
        boolean listedAsNewSince;

        Reading(int quantity, int tick) {
            this.quantity = quantity;
            this.tick = tick;
        }
    }

    static final class Payload {
        final Map<Integer, Integer> items;
        final Map<Integer, Integer> deltas;

        Payload(Map<Integer, Integer> items, Map<Integer, Integer> deltas) {
            this.items = items;
            this.deltas = deltas;
        }
    }

    /** The transmit in progress sent this item. */
    synchronized void onItemRead(int itemId, int quantity, int tick) {
        reading.put(itemId, new Reading(quantity, tick));
    }

    /** The transmit in progress will not finish. */
    synchronized void onReadAborted() {
        reading.clear();
    }

    /**
     * A transmit finished. Its quantities are applied all at once, together
     * with dropping what was pending for those items when it sent them: they
     * include everything looted before, so pending increases would count twice.
     * A new item's drop is in its quantity too, even if the chest it sits in is
     * opened later.
     */
    synchronized void onTransmitted(Map<Integer, Integer> transmitted) {
        for (Map.Entry<Integer, Integer> item : transmitted.entrySet()) {
            int itemId = item.getKey();
            int quantity = item.getValue();
            Reading read = reading.get(itemId);
            if (quantity > 0) {
                stored.put(itemId, quantity);
            }
            transmittedSinceDrain.add(itemId);
            if (read != null && read.lootedSince > 0) {
                deltas.put(itemId, read.lootedSince);
            } else {
                deltas.remove(itemId);
            }
            // A new item that was read stays new until the server has it: the
            // read is dropped if another player's log is opened first
            if (quantity == 0 && (read == null || !read.listedAsNewSince)) {
                newItemIds.remove(itemId);
            }
            AwaitingLoot awaiting = awaitingLoot.get(itemId);
            if (awaiting != null) {
                awaiting.sentQuantity = Math.max(awaiting.sentQuantity, quantity);
            }
        }
        reading.clear();
    }

    /**
     * The game listed an item as newly obtained.
     *
     * @param lootMayFollow false when the item was obtained while the plugin was
     *                      not running, so no loot for it is coming
     */
    synchronized void creditNewItem(int itemId, boolean lootMayFollow, long now) {
        if (!lootMayFollow && synced.containsKey(itemId)) {
            // Synced just before a logout, too late to be remembered as such
            return;
        }

        Reading read = reading.get(itemId);
        int alreadyRead = read != null ? read.quantity : stored.getOrDefault(itemId, 0);
        if (alreadyRead == 0) {
            newItemIds.add(itemId);
            if (read != null) {
                read.listedAsNewSince = true;
            }
        }

        // Loot seen first is this drop already
        if (lootMayFollow && !deltas.containsKey(itemId)) {
            AwaitingLoot awaiting = new AwaitingLoot(now);
            awaiting.sentQuantity = alreadyRead;
            awaitingLoot.put(itemId, awaiting);
        }
    }

    /**
     * Records looted log items.
     *
     * @param fromChest loot read from a reward chest
     * @return the increase recorded, 0 when the loot is already counted: it was
     * the drop that made the item new, or a log read includes it
     */
    synchronized int addLoot(int itemId, int quantity, boolean fromChest, long now, int tick) {
        if (quantity <= 0) {
            return 0;
        }

        int increase = quantity;
        Reading read = reading.get(itemId);
        AwaitingLoot awaiting = awaitingLoot.get(itemId);
        if (awaiting != null) {
            long age = now - awaiting.creditedAt;
            if (age <= (fromChest ? NEW_ITEM_CHEST_WINDOW_MILLIS : NEW_ITEM_LOOT_WINDOW_MILLIS)) {
                // The drop that made the item new: only what it holds beyond
                // the quantity already synced or read is an increase
                increase = quantity - Math.max(awaiting.sentQuantity, read != null ? read.quantity : 0);
                awaitingLoot.remove(itemId);
            } else if (age > NEW_ITEM_CHEST_WINDOW_MILLIS) {
                awaitingLoot.remove(itemId);
            }
        }

        if (read != null && read.quantity > 0 && read.tick == tick) {
            // Loot is reported at the end of its tick, so which came first is
            // unknown. Missing one until the next read beats counting it twice
            return 0;
        }
        if (increase <= 0) {
            return 0;
        }

        deltas.merge(itemId, increase, Integer::sum);
        if (read != null) {
            read.lootedSince += increase;
        }
        return increase;
    }

    /**
     * Whether the game listed an item as new so recently that a drop now is that
     * same one. Allows for a raid that lists it before its chest is opened.
     */
    synchronized boolean isJustListedAsNew(int itemId, long now) {
        AwaitingLoot awaiting = awaitingLoot.get(itemId);
        return awaiting != null && now - awaiting.creditedAt <= NEW_ITEM_CHEST_WINDOW_MILLIS;
    }

    /**
     * Builds the items and increases to send. Pending increases leave right
     * away, so a sync starting while this one is in flight cannot send them
     * again; {@link #onSyncFailed} hands them back.
     * <p>
     * An increase on an item whose count is in the payload stays pending for
     * the sync after it. Adding it to the count here would hide it from the
     * server, which stops increases at the item's cap and posts duplicate pets.
     */
    synchronized Payload buildPayload() {
        Map<Integer, Integer> increases = new HashMap<>(deltas);
        // Known in a moment, when the read finishes
        increases.keySet().removeAll(reading.keySet());

        if (!hasUnsyncedItems() && !Collections.disjoint(stored.keySet(), increases.keySet())) {
            // The server has these counts, so they need not hold anything up
            stored.clear();
        }
        Map<Integer, Integer> items = new HashMap<>(stored);
        increases.keySet().removeAll(items.keySet());

        newItemsSent.clear();
        for (Integer itemId : newItemIds) {
            if (items.containsKey(itemId) || reading.containsKey(itemId)) {
                continue;
            }
            // Loot for a new item is how many were obtained, not an increase
            Integer looted = increases.remove(itemId);
            int quantity = looted != null ? looted : 1;
            newItemsSent.put(itemId, quantity);
            // Set before the sync succeeds: its chest can be opened meanwhile
            AwaitingLoot awaiting = awaitingLoot.get(itemId);
            if (awaiting != null) {
                awaiting.sentQuantity = quantity;
            }
        }
        items.putAll(newItemsSent);

        deltas.keySet().removeAll(newItemsSent.keySet());
        increases.replaceAll((itemId, quantity) -> Math.min(quantity, MAX_INCREASE_PER_SYNC));
        // What is left of a larger one goes with the next sync
        increases.forEach((itemId, sent) ->
                deltas.computeIfPresent(itemId, (id, quantity) -> quantity > sent ? quantity - sent : null));
        transmittedSinceDrain.clear();
        clearedSinceDrain = false;
        return new Payload(items, increases);
    }

    synchronized void onSyncSucceeded(Payload sent) {
        if (clearedSinceDrain) {
            // Another account's items
            return;
        }

        synced.putAll(sent.items);
        for (Map.Entry<Integer, Integer> increase : sent.deltas.entrySet()) {
            synced.computeIfPresent(increase.getKey(), (id, quantity) -> quantity + increase.getValue());
        }

        // A newer quantity that arrived while the request was out stays
        sent.items.forEach(stored::remove);
        newItemIds.removeAll(sent.items.keySet());
    }

    /**
     * Hands increases back to the next sync, except those a transmit replaced
     * meanwhile, and none after an account switch.
     *
     * @param mayHaveArrived the server may have applied the sync. Sending a count
     *                       again is harmless, but an increase would be added
     *                       twice, so those are left to the next full log read
     */
    synchronized void onSyncFailed(Payload sent, boolean mayHaveArrived) {
        if (clearedSinceDrain) {
            return;
        }
        Map<Integer, Integer> unsent = new HashMap<>(newItemsSent);
        if (!mayHaveArrived) {
            unsent.putAll(sent.deltas);
        }
        unsent.keySet().removeAll(transmittedSinceDrain);
        unsent.forEach((itemId, quantity) -> deltas.merge(itemId, quantity, Integer::sum));
    }

    /** Transmitted quantities only: they may belong to another player's log. */
    synchronized void clearTransmitted() {
        stored.clear();
    }

    synchronized void clear() {
        stored.clear();
        newItemIds.clear();
        deltas.clear();
        awaitingLoot.clear();
        synced.clear();
        reading.clear();
        transmittedSinceDrain.clear();
        clearedSinceDrain = true;
    }

    synchronized void clearSynced() {
        synced.clear();
    }

    synchronized boolean hasUnsyncedItems() {
        for (Map.Entry<Integer, Integer> item : stored.entrySet()) {
            if (!item.getValue().equals(synced.get(item.getKey()))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a sync would tell the server anything new about the log. */
    synchronized boolean hasUnsentChanges() {
        return !deltas.isEmpty() || hasUnsentNewItems() || hasUnsyncedItems();
    }

    synchronized boolean hasUnsentNewItems() {
        return !newItemIds.isEmpty();
    }

    synchronized int pendingDeltaCount() {
        return deltas.size();
    }

    synchronized Map<Integer, Integer> pendingDeltas() {
        return new HashMap<>(deltas);
    }

    /**
     * What this session expects the log to hold for each item it has synced:
     * the synced quantity plus increases still waiting to be sent.
     */
    synchronized Map<Integer, Integer> expected() {
        Map<Integer, Integer> expected = new HashMap<>(synced);
        for (Map.Entry<Integer, Integer> increase : deltas.entrySet()) {
            expected.computeIfPresent(increase.getKey(), (id, quantity) -> quantity + increase.getValue());
        }
        return expected;
    }
}
