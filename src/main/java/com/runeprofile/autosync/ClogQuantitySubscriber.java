package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.Manifest;
import com.runeprofile.diagnostics.ClogItems;
import com.runeprofile.diagnostics.ShadowMode;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.ItemUtils;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.ItemComposition;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.Set;

/**
 * Reports collection log quantity increases from looted items, as deltas that
 * ride along with the next sync.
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

    private boolean isEnabled() {
        return config.autosyncProfile() && PlayerState.isValidPlayerState(client);
    }

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    @Subscribe
    public void onServerLootReceived(ServerLootReceived event) {
        if (ShadowMode.ACTIVE) {
            recordForDiagnostics(event);
            return;
        }

        if (!isEnabled()) {
            return;
        }

        Manifest manifest = manifestService.getManifest();
        if (manifest == null || !manifest.isItemQuantityDeltasEnabled()) {
            diagnosticsLog.count("clog.skipped_feature_off");
            writeSkipped(event, manifest, manifest == null ? "no manifest loaded" : "feature off in manifest");
            return;
        }

        // Read from the same manifest as the flag above, so a refresh in between
        // cannot pair one manifest's flag with another's item ids
        Set<Integer> collectionLogItemIds = manifest.getCollectionLogItemIds();
        if (collectionLogItemIds.isEmpty()) {
            diagnosticsLog.count("clog.skipped_no_item_ids");
            writeSkipped(event, manifest, "manifest has no collection log item ids");
            return;
        }

        int recorded = 0;

        for (ItemStack itemStack : event.getItems()) {
            Integer itemId = unnotedItemId(itemStack.getId());
            if (itemId == null || !collectionLogItemIds.contains(itemId)) {
                diagnosticsLog.count("clog.loot_items_not_in_log");
                continue;
            }

            playerDataService.addItemDelta(itemId, itemStack.getQuantity());
            recorded++;
            diagnosticsLog.count("clog.items_recorded");

            if (diagnosticsLog.isEnabled()) {
                diagnosticsLog.write("CLOGDELTA", "+" + itemStack.getQuantity() + " " + itemId
                        + " " + itemName(itemId)
                        + (itemId != itemStack.getId() ? " (looted as noted " + itemStack.getId() + ")" : "")
                        + " from=" + event.getSourceType() + ":" + event.getSourceId()
                        + " pending=" + playerDataService.getPendingItemDeltas());
            }
        }

        if (recorded == 0) {
            return;
        }

        autoSyncScheduler.startRapidSync("server-loot");
    }

    /**
     * Shadow mode: keeps a running total of what was looted since the last full
     * transmit, which the next transmit is compared with. Nothing is sent and no
     * sync is started. Without the manifest's item ids every looted item is
     * kept, and the transmit itself later shows which of them are log items.
     */
    private void recordForDiagnostics(ServerLootReceived event) {
        if (!diagnosticsLog.isEnabled() || !PlayerState.isValidPlayerState(client)) {
            return;
        }

        Manifest manifest = manifestService.getManifest();
        Set<Integer> manifestIds = manifest != null ? manifest.getCollectionLogItemIds() : null;
        boolean fromManifest = manifestIds != null && !manifestIds.isEmpty();
        Set<Integer> collectionLogItemIds = fromManifest ? manifestIds : ClogItems.ids();
        boolean liveWouldRecord = fromManifest && manifest.isItemQuantityDeltasEnabled() && config.autosyncProfile();

        StringBuilder builder = new StringBuilder("observed from=" + event.getSourceType() + ":" + event.getSourceId()
                + " log_membership=" + (fromManifest ? "manifest" : "bundled")
                + " live_would_send=" + liveWouldRecord);

        int notLogItems = 0;
        for (ItemStack itemStack : event.getItems()) {
            Integer itemId = unnotedItemId(itemStack.getId());
            if (itemId == null) {
                builder.append("  ?").append(itemStack.getId()).append(" x").append(itemStack.getQuantity());
                continue;
            }
            if (!collectionLogItemIds.contains(itemId)) {
                diagnosticsLog.count("clog.loot_items_not_in_log");
                notLogItems++;
                continue;
            }

            playerDataService.addItemDelta(itemId, itemStack.getQuantity());
            diagnosticsLog.count("clog.items_observed");
            builder.append("  +").append(itemStack.getQuantity()).append(' ').append(itemId)
                    .append(' ').append(itemName(itemId)).append(" (").append(ClogItems.pages(itemId)).append(')');
            if (itemId != itemStack.getId()) {
                builder.append(" (noted ").append(itemStack.getId()).append(')');
            }
        }
        builder.append("  other_items=").append(notLogItems);

        diagnosticsLog.write("CLOGDELTA", builder.toString());
    }

    /**
     * Says what would have been recorded had the feature been on, so a session
     * against a backend that has it off still shows what the loot feed offers.
     */
    private void writeSkipped(ServerLootReceived event, @Nullable Manifest manifest, String reason) {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }

        Set<Integer> collectionLogItemIds = manifest != null ? manifest.getCollectionLogItemIds() : null;
        StringBuilder builder = new StringBuilder("skipped (" + reason + ") from="
                + event.getSourceType() + ":" + event.getSourceId());

        for (ItemStack itemStack : event.getItems()) {
            Integer itemId = unnotedItemId(itemStack.getId());
            if (itemId == null) {
                continue;
            }
            if (collectionLogItemIds == null || collectionLogItemIds.isEmpty()) {
                builder.append("  ").append(itemId).append(' ').append(itemName(itemId))
                        .append(" x").append(itemStack.getQuantity()).append(" (log membership unknown)");
            } else if (collectionLogItemIds.contains(itemId)) {
                builder.append("  would +").append(itemStack.getQuantity()).append(' ')
                        .append(itemId).append(' ').append(itemName(itemId));
            }
        }
        diagnosticsLog.write("CLOGDELTA", builder.toString());
    }

    /**
     * The game normalises noted ids inside the loot script itself, after the
     * arguments we read, so it has to be done here.
     */
    private @Nullable Integer unnotedItemId(int itemId) {
        try {
            ItemComposition composition = itemManager.getItemComposition(itemId);
            return ItemUtils.getUnnotedItemId(composition);
        } catch (Exception e) {
            log.debug("Failed to resolve item {}", itemId, e);
            return null;
        }
    }

    private String itemName(int itemId) {
        try {
            return itemManager.getItemComposition(itemId).getName();
        } catch (Exception e) {
            return "?";
        }
    }
}
