package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.Manifest;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.ItemUtils;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.Set;

/**
 * Records looted collection log items, which the next sync sends as quantity
 * increases (or as the quantity of an item that just became new).
 * <p>
 * See docs/loot-tracking.md.
 */
@Slf4j
@Singleton
public class ClogQuantitySubscriber {
    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ItemManager itemManager;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private ManifestService manifestService;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    @Subscribe
    public void onServerLootReceived(ServerLootReceived event) {
        if (!config.autosyncProfile() || !PlayerState.isValidPlayerState(client)) {
            return;
        }

        // An older manifest has no item ids, which leaves this off
        Manifest manifest = manifestService.getManifest();
        Set<Integer> collectionLogItemIds = manifest != null ? manifest.getCollectionLogItemIds() : null;
        if (collectionLogItemIds == null || collectionLogItemIds.isEmpty()) {
            return;
        }

        // Chests and Loot Tracker events can come well after the item was credited
        boolean fromChest = event.getSourceType() == ServerLootReceived.SourceType.INTERFACE
                || event.getSourceType() == ServerLootReceived.SourceType.LOOT_TRACKER;
        boolean recorded = false;
        for (ItemStack itemStack : event.getItems()) {
            Integer itemId = unnotedItemId(itemStack.getId());
            if (itemId == null || !collectionLogItemIds.contains(itemId) || PetDropSubscriber.isPet(manifest, itemId)) {
                continue;
            }

            int increase = playerDataService.addLoot(itemId, itemStack.getQuantity(), fromChest);
            recorded |= increase > 0;

            if (diagnosticsLog.isEnabled()) {
                diagnosticsLog.write("CLOGDELTA", itemId + " " + diagnosticsLog.itemName(itemId)
                        + " looted=" + itemStack.getQuantity() + " increase=" + increase
                        + (increase < itemStack.getQuantity() ? " (the drop that made it new)" : "")
                        + " from=" + event.getSourceType() + ":" + event.getSourceId()
                        + " pending=" + playerDataService.getPendingItemDeltas());
            }
        }

        if (recorded) {
            autoSyncScheduler.scheduleDeltaSync();
        }
    }

    /**
     * The game normalises noted ids inside the loot script itself, after the
     * arguments we read, so it has to be done here.
     */
    private @Nullable Integer unnotedItemId(int itemId) {
        try {
            return ItemUtils.getUnnotedItemId(itemManager.getItemComposition(itemId));
        } catch (Exception e) {
            log.debug("Failed to resolve item {}", itemId, e);
            return null;
        }
    }
}
