package com.runeprofile.autosync;

import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.diagnostics.DiagnosticsProbe;
import com.runeprofile.diagnostics.GameValNames;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.client.game.ItemStack;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads loot straight out of reward interfaces — raids, Barrows, clue caskets
 * and similar chests — which the game's loot scripts do not cover.
 * <p>
 * See docs/loot-tracking.md.
 */
@Slf4j
@Singleton
public class RewardContainerSubscriber {
    private static final Pattern CLUE_COMPLETED = Pattern.compile(
            "You have completed [0-9]+ ([a-z]+) Treasure Trails?\\.");

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @Inject
    private DiagnosticsProbe diagnosticsProbe;

    // Reopening a chest reloads its interface with the same contents. Kept
    // across logouts: unclaimed loot is still there after one.
    private final UnclaimedChestLoot unclaimedChestLoot = new UnclaimedChestLoot();

    // Clue rewards share Barrows' container, so it is only read when a clue was
    // just completed; Barrows itself comes through its own interface.
    private int expectingClueRewardUntilTick = -1;

    // The reward container changes within a tick or two of the completion
    // message; a stale expectation would read the next Barrows chest as a clue
    private static final int CLUE_REWARD_WINDOW_TICKS = 10;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        expectingClueRewardUntilTick = -1;
    }

    @Subscribe
    public void onRuneScapeProfileChanged(RuneScapeProfileChanged event) {
        unclaimedChestLoot.clear();
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState gameState = event.getGameState();
        if (gameState == GameState.LOGGED_IN && !client.isInInstancedRegion()) {
            unclaimedChestLoot.onOutsideInstance();
        }

        if (gameState != GameState.LOADING && gameState != GameState.HOPPING && gameState != GameState.LOGGED_IN) {
            reset();
        }
    }

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event) {
        int groupId = event.getGroupId();
        Integer containerId = containerFor(groupId);
        if (containerId == null) {
            return;
        }

        if (!PlayerState.isValidPlayerState(client)) {
            diagnosticsLog.write("LOOT", "interface " + groupId + " not read: invalid player state");
            return;
        }

        if (isSingleUseChest(groupId)) {
            List<ItemStack> items = readContainer(containerId);
            if (!items.isEmpty() && !unclaimedChestLoot.markRead(containerId, items, client.isInInstancedRegion())) {
                diagnosticsLog.write("LOOT", "interface " + groupId + " " + GameValNames.interfaceGroup(groupId)
                        + " not read: same unclaimed loot as last time, contents="
                        + diagnosticsProbe.describeItems(items));
                diagnosticsLog.count("loot.chest_reopened");
                return;
            }
        }

        publish(groupId, containerId);
    }

    @Subscribe
    public void onChatMessage(ChatMessage chatMessage) {
        if (CLUE_COMPLETED.matcher(chatMessage.getMessage()).find()) {
            expectingClueRewardUntilTick = client.getTickCount() + CLUE_REWARD_WINDOW_TICKS;
            diagnosticsLog.write("LOOT", "clue completed, expecting its reward container");
        }
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event) {
        if (readContainer(event.getContainerId()).isEmpty()) {
            unclaimedChestLoot.onEmptied(event.getContainerId());
        }

        if (event.getContainerId() != InventoryID.TRAIL_REWARDINV) {
            return;
        }

        if (client.getTickCount() > expectingClueRewardUntilTick) {
            diagnosticsLog.write("LOOT", "reward container changed without a recent clue completion (Barrows, or a clue"
                    + " whose message came late): " + diagnosticsProbe.describeItems(readContainer(InventoryID.TRAIL_REWARDINV)));
            return;
        }

        expectingClueRewardUntilTick = -1;
        if (PlayerState.isValidPlayerState(client)) {
            publish(InterfaceID.TRAIL_REWARDSCREEN, InventoryID.TRAIL_REWARDINV);
        }
    }

    private void publish(int sourceId, int containerId) {
        List<ItemStack> items = readContainer(containerId);
        if (items.isEmpty()) {
            // The interface can load before its container is filled
            diagnosticsLog.write("LOOT", "interface " + sourceId + " container " + containerId
                    + " was empty when read, nothing published");
            diagnosticsLog.count("loot.reward_container_empty");
            return;
        }

        ServerLootReceived event = new ServerLootReceived(
                ServerLootReceived.SourceType.INTERFACE, sourceId, items);

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LOOT", "interface " + sourceId + " " + GameValNames.interfaceGroup(sourceId)
                    + " container " + containerId + " " + GameValNames.inventory(containerId)
                    + "  " + diagnosticsProbe.describeItems(items));
        }
        diagnosticsLog.count("loot.reward_container");

        eventBus.post(event);
    }

    private List<ItemStack> readContainer(int containerId) {
        List<ItemStack> items = new ArrayList<>();

        ItemContainer container = client.getItemContainer(containerId);
        if (container == null) {
            return items;
        }

        for (Item item : container.getItems()) {
            if (item.getId() > -1 && item.getQuantity() > 0) {
                items.add(new ItemStack(item.getId(), item.getQuantity()));
            }
        }
        return items;
    }

    /** The reward container behind a reward interface, or null if untracked. */
    private @Nullable Integer containerFor(int groupId) {
        switch (groupId) {
            case InterfaceID.BARROWS_REWARD:
                return InventoryID.TRAIL_REWARDINV;
            case InterfaceID.RAIDS_REWARDS:
                return InventoryID.RAIDS_REWARDS;
            case InterfaceID.TOB_CHESTS:
                return InventoryID.TOB_CHESTS;
            case InterfaceID.TOA_CHESTS:
                return InventoryID.TOA_CHESTS;
            case InterfaceID.TFA_CHESTS:
                return InventoryID.TFA_CHESTS;
            case InterfaceID.PMOON_REWARD:
                return InventoryID.PMOON_REWARDINV;
            case InterfaceID.COLOSSEUM_REWARD_CHEST_2:
                return InventoryID.COLOSSEUM_REWARDS;
            case InterfaceID.TRAWLER_REWARD:
                return InventoryID.TRAWLER_REWARDINV;
            case InterfaceID.FOSSIL_DRIFTNET:
                return InventoryID.MACRO_CERTER;
            case InterfaceID.MISC_COLLECTION:
                return InventoryID.MISC_RESOURCES_COLLECTED;
            default:
                // Wilderness loot keys are deliberately absent: see docs/loot-tracking.md
                return null;
        }
    }

    /** Chests whose interface can be reopened on the same loot. */
    private boolean isSingleUseChest(int groupId) {
        return groupId == InterfaceID.RAIDS_REWARDS
                || groupId == InterfaceID.TOB_CHESTS
                || groupId == InterfaceID.TOA_CHESTS
                || groupId == InterfaceID.TFA_CHESTS
                || groupId == InterfaceID.COLOSSEUM_REWARD_CHEST_2;
    }
}
