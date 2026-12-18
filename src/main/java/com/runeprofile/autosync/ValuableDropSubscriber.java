package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.Manifest;
import com.runeprofile.data.activities.ValuableDropActivity;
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
import java.util.ArrayList;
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

    // Player kills never reach this event: the feed never carries them and the
    // Loot Tracker fallback drops them
    @Subscribe
    public void onServerLootReceived(ServerLootReceived event) {
        if (!isEnabled()) {
            return;
        }

        List<ValuableDropActivity> valuableDrops = new ArrayList<>();

        Manifest manifest = manifestService.getManifest();
        Map<Integer, Integer> valueOverrides = buildValueOverrides(manifest);
        int threshold = resolveThreshold(manifest);

        for (ItemStack itemStack : event.getItems()) {
            ItemComposition item = itemManager.getItemComposition(itemStack.getId());
            int itemId = ItemUtils.getUnnotedItemId(item);
            long value = ItemUtils.getPerceivedItemValue(itemManager, itemId, valueOverrides);
            if (value < threshold) {
                continue;
            }

            for (int i = 0; i < itemStack.getQuantity(); i++) {
                log.debug("Valuable drop detected: {} (ID: {}, Value: {})", item.getName(), itemId, value);
                // Add each item as a separate drop
                valuableDrops.add(new ValuableDropActivity(new ValuableDropActivity.Data(itemId, value)));
            }

            diagnosticsLog.write("DROP", "sent " + itemId + " " + item.getName() + " x" + itemStack.getQuantity()
                    + " value=" + value + " threshold=" + threshold
                    + " from=" + event.getSourceType() + ":" + event.getSourceId());
        }

        if (valuableDrops.isEmpty()) {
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
