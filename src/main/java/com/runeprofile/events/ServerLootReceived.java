package com.runeprofile.events;

import lombok.Data;
import net.runelite.client.game.ItemStack;

import java.util.List;

/**
 * Loot reported by the game's own loot tracker.
 * <p>
 * The server invokes one of four client scripts per looted item, which the
 * {@link com.runeprofile.autosync.ServerLootSubscriber} groups back into a
 * single event. Unlike the loot tracker plugin's {@code LootReceived}, this
 * needs no other plugin to be enabled and always carries exact item ids.
 * <p>
 * Player kills never appear here — those only ever arrive as
 * {@code PlayerLootReceived}.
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
        EVENT
    }

    private final SourceType sourceType;
    private final int sourceId;
    private final List<ItemStack> items;
}
