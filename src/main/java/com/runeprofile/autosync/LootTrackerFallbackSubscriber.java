package com.runeprofile.autosync;

import com.google.common.collect.ImmutableSet;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.http.api.loottracker.LootRecordType;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Passes on loot from RuneLite's Loot Tracker plugin that neither the game's
 * loot feed nor the reward chests we read cover: Wintertodt, Tempoross,
 * Guardians of the Rift, Herbiboar, caskets and the like. Those come from the
 * Loot Tracker's own chat and inventory rules, as in earlier versions.
 * <p>
 * Those rules count anything new in the inventory as loot, including gear taken
 * off in the same tick. The worn items only update after the inventory, so loot
 * is held until the end of the tick and what left the equipment is taken out.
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
    private Client client;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    private final List<List<ItemStack>> heldLoot = new ArrayList<>();
    private Map<Integer, Integer> wornLastTick = new HashMap<>();

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
        heldLoot.clear();
        wornLastTick = new HashMap<>();
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        // The next tick may be another account's
        if (event.getGameState() == GameState.LOGIN_SCREEN) {
            heldLoot.clear();
            wornLastTick = new HashMap<>();
        }
    }

    @Subscribe
    public void onLootReceived(LootReceived event) {
        boolean feedOn = client.getVarbitValue(VarbitID.OPTION_LOOTTRACKER_DISABLED) != 1;
        boolean covered = isCovered(event.getType(), event.getName(), feedOn);
        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LOOT", "runelite " + event.getType() + " \"" + event.getName() + "\" "
                    + (covered ? "(covered elsewhere) " : "(fallback) ")
                    + diagnosticsLog.describeItems(event.getItems()));
        }
        if (covered || event.getItems().isEmpty()) {
            return;
        }

        heldLoot.add(new ArrayList<>(event.getItems()));
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        Map<Integer, Integer> worn = readWorn();
        if (!heldLoot.isEmpty()) {
            List<List<ItemStack>> loot = new ArrayList<>(heldLoot);
            heldLoot.clear();
            Map<Integer, Integer> takenOff = takenOff(wornLastTick, worn);
            for (List<ItemStack> items : loot) {
                List<ItemStack> received = withoutTakenOff(items, takenOff);
                if (!received.equals(items)) {
                    diagnosticsLog.write("LOOT", "gear taken off was left out, kept "
                            + diagnosticsLog.describeItems(received));
                }
                if (!received.isEmpty()) {
                    eventBus.post(new ServerLootReceived(
                            ServerLootReceived.SourceType.LOOT_TRACKER, -1, received));
                }
            }
        }
        wornLastTick = worn;
    }

    private Map<Integer, Integer> readWorn() {
        Map<Integer, Integer> worn = new HashMap<>();
        ItemContainer container = client.getItemContainer(InventoryID.WORN);
        if (container != null) {
            for (Item item : container.getItems()) {
                if (item.getId() > 0 && item.getQuantity() > 0) {
                    worn.merge(item.getId(), item.getQuantity(), Integer::sum);
                }
            }
        }
        return worn;
    }

    static Map<Integer, Integer> takenOff(Map<Integer, Integer> before, Map<Integer, Integer> after) {
        Map<Integer, Integer> takenOff = new HashMap<>();
        before.forEach((itemId, quantity) -> {
            int gone = quantity - after.getOrDefault(itemId, 0);
            if (gone > 0) {
                takenOff.put(itemId, gone);
            }
        });
        return takenOff;
    }

    /**
     * Loot of the same item as was taken off is kept: only the quantity that
     * came from the equipment goes.
     *
     * @param takenOff reduced by what was left out
     */
    static List<ItemStack> withoutTakenOff(List<ItemStack> items, Map<Integer, Integer> takenOff) {
        List<ItemStack> received = new ArrayList<>();
        for (ItemStack item : items) {
            int own = Math.min(item.getQuantity(), takenOff.getOrDefault(item.getId(), 0));
            if (own == 0) {
                received.add(item);
                continue;
            }
            takenOff.merge(item.getId(), -own, Integer::sum);
            if (item.getQuantity() > own) {
                received.add(new ItemStack(item.getId(), item.getQuantity() - own));
            }
        }
        return received;
    }

    /**
     * Npc kills and pickpockets arrive through the game's loot feed, and player
     * kills are never ours. The Loot Tracker reads pickpockets from the
     * inventory, so it still has those when the feed is turned off in-game.
     */
    static boolean isCovered(LootRecordType type, String name, boolean feedOn) {
        if (type == LootRecordType.NPC || type == LootRecordType.PLAYER) {
            return true;
        }
        if (type == LootRecordType.PICKPOCKET) {
            return feedOn;
        }
        return name != null && (COVERED_EVENTS.contains(name) || name.startsWith(CLUE_EVENT_PREFIX));
    }
}
