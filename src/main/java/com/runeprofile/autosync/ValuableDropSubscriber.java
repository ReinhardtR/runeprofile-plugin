package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.Manifest;
import com.runeprofile.data.activities.ValuableDropActivity;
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
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.http.api.loottracker.LootRecordType;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

@Slf4j
@Singleton
public class ValuableDropSubscriber {
    @Inject
    private EventBus eventBus;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private Client client;

    @Inject
    private ItemManager itemManager;

    @Inject
    private RuneProfilePlugin plugin;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private ManifestService manifestService;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private boolean isEnabled() {
        return config.autosyncProfile() && config.trackValuableDrops() && PlayerState.isValidPlayerState(client);
    }

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    // Player kills never reach the server loot feed, so nothing here has to
    // filter them out.
    @Subscribe
    public void onServerLootReceived(ServerLootReceived event) {
        if (!isEnabled()) {
            diagnosticsLog.write("DROP", "skipped: autosync=" + config.autosyncProfile()
                    + " track_valuable_drops=" + config.trackValuableDrops()
                    + " valid_player_state=" + PlayerState.isValidPlayerState(client));
            return;
        }

        handleItemsReceived(event.getItems(), !ShadowMode.ACTIVE,
                "server-feed " + event.getSourceType() + ":" + event.getSourceId());
    }

    /**
     * Shadow mode: the released plugin's source, RuneLite's loot tracker. This
     * is what gets sent; the server feed above is only compared against it.
     */
    @Subscribe
    public void onLootReceived(LootReceived event) {
        if (!ShadowMode.ACTIVE) {
            return;
        }

        if (!isEnabled() || event.getType() == LootRecordType.PLAYER) {
            return;
        }

        handleItemsReceived(event.getItems(), true, "runelite " + event.getType() + ":" + event.getName());
    }

    /**
     * @param send   false to only write what would have been sent
     * @param source where the items came from, for the diagnostics log
     */
    private void handleItemsReceived(Collection<ItemStack> items, boolean send, String source) {
        String outcome = send ? "SENT" : "not sent (observed only)";
        List<ValuableDropActivity> valuableDrops = new ArrayList<>();

        Manifest manifest = manifestService.getManifest();
        Map<Integer, Integer> valueOverrides = buildValueOverrides(manifest);
        int threshold = resolveThreshold(manifest);

        long topValue = -1;
        String topItem = "(no items)";

        for (ItemStack itemStack : items) {
            ItemComposition item = itemManager.getItemComposition(itemStack.getId());
            int itemId = ItemUtils.getUnnotedItemId(item);
            long value = ItemUtils.getPerceivedItemValue(itemManager, itemId, valueOverrides);

            if (value > topValue) {
                topValue = value;
                topItem = itemId + " " + item.getName() + " x" + itemStack.getQuantity();
            }

            if (value >= threshold) {
                for (int i = 0; i < itemStack.getQuantity(); i++) {
                    log.debug("Valuable drop detected: {} (ID: {}, Value: {})", item.getName(), itemId, value);
                    // Add each item as a separate drop
                    valuableDrops.add(new ValuableDropActivity(new ValuableDropActivity.Data(itemId, value)));
                }

                diagnosticsLog.write("DROP", outcome + " source=" + source + " valuable " + itemId + " " + item.getName()
                        + " x" + itemStack.getQuantity() + " value=" + value + " threshold=" + threshold
                        + " override=" + (valueOverrides != null && valueOverrides.containsKey(itemId))
                        + " manifest_loaded=" + (manifest != null));
                diagnosticsLog.count(send ? "valuable_drops.sent" : "valuable_drops.observed_only");
            } else if (value >= threshold / 4) {
                // Near misses show whether the threshold or a price is the reason
                diagnosticsLog.write("DROP", "source=" + source + " below threshold " + itemId + " " + item.getName()
                        + " x" + itemStack.getQuantity() + " value=" + value + " threshold=" + threshold);
            }
        }

        // Every loot event leaves a line, so both sources can be lined up even
        // when nothing was valuable
        diagnosticsLog.write("DROP", "eval source=" + source + " items=" + items.size()
                + " valuable=" + valuableDrops.size() + " top=" + topItem + " top_value_each=" + topValue
                + " threshold=" + threshold + " outcome=" + (valuableDrops.isEmpty() ? "nothing valuable" : outcome));

        if (valuableDrops.isEmpty() || !send) {
            return;
        }

        scheduledExecutorService.execute(() -> plugin.addActivitiesAsync(valuableDrops));
    }

    /**
     * Builds the item-id → value overrides from the manifest's special valuable
     * drops, or returns {@code null} when no manifest is loaded yet (values then
     * come straight from the GE price).
     */
    private @Nullable Map<Integer, Integer> buildValueOverrides(@Nullable Manifest manifest) {
        if (manifest == null) {
            return null;
        }

        Map<Integer, Integer> overrides = new HashMap<>();
        for (Manifest.SpecialValuableDrop drop : manifest.getSpecialValuableDrops()) {
            overrides.put(drop.getItemId(), drop.getValue());
        }
        return overrides;
    }

    private int resolveThreshold(@Nullable Manifest manifest) {
        if (manifest != null && manifest.getValuableDropThreshold() > 0) {
            return manifest.getValuableDropThreshold();
        }
        return ItemUtils.VALUABLE_DROP_THRESHOLD;
    }
}
