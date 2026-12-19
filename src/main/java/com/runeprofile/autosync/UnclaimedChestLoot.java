package com.runeprofile.autosync;

import net.runelite.client.game.ItemStack;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Recognises a reward chest that is opened again on loot already read. Loot
 * left in the Fractured Archive chest can be claimed later from the Loot
 * Wheelbarrow outside the raid, so leaving the instance does not make the
 * contents new. They are new once the container was emptied, or when a chest is
 * opened inside an instance entered since the last read: that is another raid,
 * even if it paid out the same unique again.
 */
class UnclaimedChestLoot {
    private final Map<Integer, Map<Integer, Integer>> readContents = new HashMap<>();
    private boolean leftInstanceSinceRead;

    /** Whether these contents are new; if so they count as read from now on. */
    boolean markRead(int containerId, Collection<ItemStack> items, boolean inInstance) {
        Map<Integer, Integer> contents = new HashMap<>();
        for (ItemStack item : items) {
            contents.merge(item.getId(), item.getQuantity(), Integer::sum);
        }

        Map<Integer, Integer> previous = readContents.get(containerId);
        // Part of the loot may have been taken in between
        boolean anotherRaid = inInstance && leftInstanceSinceRead;
        boolean leftovers = !anotherRaid && previous != null && contents.entrySet().stream()
                .allMatch(item -> item.getValue() <= previous.getOrDefault(item.getKey(), 0));
        if (leftovers) {
            return false;
        }

        readContents.put(containerId, contents);
        leftInstanceSinceRead = !inInstance;
        return true;
    }

    void onOutsideInstance() {
        leftInstanceSinceRead = true;
    }

    boolean hasRead(int containerId) {
        return readContents.containsKey(containerId);
    }

    void onEmptied(int containerId) {
        readContents.remove(containerId);
    }

    void clear() {
        readContents.clear();
    }
}
