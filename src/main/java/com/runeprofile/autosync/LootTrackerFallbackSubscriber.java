package com.runeprofile.autosync;

import com.google.common.collect.ImmutableSet;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.http.api.loottracker.LootRecordType;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.Set;

/**
 * Passes on loot from RuneLite's Loot Tracker plugin that neither the game's
 * loot feed nor the reward chests we read cover: Wintertodt, Tempoross,
 * Guardians of the Rift, Herbiboar, caskets and the like. Those come from the
 * Loot Tracker's own chat and inventory rules, as in earlier versions.
 * <p>
 * See docs/loot-tracking.md.
 */
@Singleton
public class LootTrackerFallbackSubscriber {
    /**
     * Loot Tracker event names for the reward chests RewardContainerSubscriber
     * reads, which would otherwise count twice. "Loot Chest" is a wilderness
     * loot key: another player's items, never tracked.
     */
    private static final Set<String> COVERED_EVENTS = ImmutableSet.of(
            "Barrows",
            "Chambers of Xeric",
            "Theatre of Blood",
            "Tombs of Amascut",
            "Fractured Archive",
            "Kingdom of Miscellania",
            "Fishing Trawler",
            "Drift Net",
            "Lunar Chest",
            "Fortis Colosseum",
            "Loot Chest"
    );

    private static final String CLUE_EVENT_PREFIX = "Clue Scroll (";

    @Inject
    private EventBus eventBus;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    @Subscribe
    public void onLootReceived(LootReceived event) {
        boolean covered = isCovered(event.getType(), event.getName());
        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LOOT", "runelite " + event.getType() + " \"" + event.getName() + "\" "
                    + (covered ? "(covered elsewhere) " : "(fallback) ")
                    + diagnosticsLog.describeItems(event.getItems()));
        }
        if (covered || event.getItems().isEmpty()) {
            return;
        }

        eventBus.post(new ServerLootReceived(
                ServerLootReceived.SourceType.LOOT_TRACKER, -1, new ArrayList<ItemStack>(event.getItems())));
    }

    /**
     * Npc kills and pickpockets arrive through the game's loot feed (the Loot
     * Tracker reads the same feed for them), and player kills are never ours.
     */
    static boolean isCovered(LootRecordType type, String name) {
        if (type == LootRecordType.NPC || type == LootRecordType.PICKPOCKET || type == LootRecordType.PLAYER) {
            return true;
        }
        return name != null && (COVERED_EVENTS.contains(name) || name.startsWith(CLUE_EVENT_PREFIX));
    }
}
