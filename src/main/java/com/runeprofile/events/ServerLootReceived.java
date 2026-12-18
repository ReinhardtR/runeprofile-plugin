package com.runeprofile.events;

import lombok.Data;
import net.runelite.client.game.ItemStack;

import java.util.List;

/**
 * Loot the player received, from whichever producer saw it. Never player kills.
 * <p>
 * See docs/loot-tracking.md.
 */
@Data
public class ServerLootReceived {
    public enum SourceType {
        /** Script 7192 — npc kills and pickpockets. */
        NPC,
        /** Script 7194 — objects, e.g. chests. */
        OBJECT,
        /** Script 7196 — opening an item, e.g. clue caskets. */
        ITEM,
        /** Script 7198 — named events. */
        EVENT,
        /** A reward interface read directly, not from a loot script. */
        INTERFACE,
        /** RuneLite's Loot Tracker, for what the two above do not cover. */
        LOOT_TRACKER
    }

    private final SourceType sourceType;
    private final int sourceId;
    private final List<ItemStack> items;
}
