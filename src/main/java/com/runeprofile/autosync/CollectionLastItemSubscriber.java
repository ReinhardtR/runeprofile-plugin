package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.Manifest;
import com.runeprofile.diagnostics.DiagnosticsProbe;
import com.runeprofile.diagnostics.ShadowMode;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads newly obtained collection log items from the game's own "last obtained"
 * list: twelve item id varps, newest first, each with the day it was obtained.
 * <p>
 * Unlike the chat message and the popup this carries the item id rather than a
 * name, works with both notification settings off, and still holds items
 * obtained while the plugin was not running. It is unproven in a live client,
 * so it only credits items when the manifest switches it on; until then it
 * observes and writes what it would have done to the diagnostics log.
 * <p>
 * See docs/loot-tracking.md.
 */
@Slf4j
@Singleton
public class CollectionLastItemSubscriber {
    private static final int SLOTS = 12;

    // LAST_ITEM0, LAST_ITEM0_DATE, LAST_ITEM1, ... are consecutive varps
    private static final int FIRST_ITEM_VARP = VarPlayerID.COLLECTION_OVERVIEW_LAST_ITEM0;
    private static final int LAST_DATE_VARP = VarPlayerID.COLLECTION_OVERVIEW_LAST_ITEM11_DATE;

    // Varps are not populated the instant the game state flips to logged in
    private static final int SETTLE_TICKS = 5;

    // More new items than this in one go is not how items are obtained: it is
    // the list being filled for the first time or replaced with someone else's
    private static final int MAX_PLAUSIBLE_NEW_ITEMS = 6;

    private static final String BASELINE_CONFIG_KEY = "clogLastItems";

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ConfigManager configManager;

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

    @Inject
    private DiagnosticsProbe diagnosticsProbe;

    // item id -> day obtained, as the varps last stood
    private Map<Integer, Integer> known = new LinkedHashMap<>();
    private int loggedInTick = -1;
    private boolean settled;
    private boolean dirty;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        known = new LinkedHashMap<>();
        loggedInTick = -1;
        settled = false;
        dirty = false;
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState gameState = event.getGameState();
        if (gameState == GameState.LOGGED_IN) {
            if (loggedInTick < 0) {
                loggedInTick = client.getTickCount();
            }
            return;
        }
        if (gameState != GameState.HOPPING && gameState != GameState.LOADING) {
            reset();
        }
    }

    @Subscribe
    public void onVarbitChanged(VarbitChanged event) {
        if (event.getVarbitId() != -1) {
            return;
        }
        int varpId = event.getVarpId();
        if (varpId >= FIRST_ITEM_VARP && varpId <= LAST_DATE_VARP) {
            // A new item shifts every slot, so the list is read once the tick is over
            dirty = true;
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        if (loggedInTick < 0) {
            return;
        }

        if (!settled) {
            if (client.getTickCount() >= loggedInTick + SETTLE_TICKS) {
                settle();
            }
            return;
        }

        if (dirty) {
            dirty = false;
            handleChange();
        }
    }

    /** First read after login: compares with what the list held last session. */
    private void settle() {
        settled = true;
        dirty = false;

        Map<Integer, Integer> current = readList();
        Map<Integer, Integer> baseline = loadBaseline();

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LASTITEM", "settled: list=" + describe(current)
                    + " stored_baseline=" + (baseline == null ? "none" : describe(baseline))
                    + " " + diagnosticsProbe.clogCounts());
        }

        if (current.isEmpty()) {
            // Either nothing obtained yet or the varps are only sent while the
            // log is open; later changes are still picked up
            diagnosticsLog.count("lastitem.empty_at_login");
            known = current;
            return;
        }

        if (baseline != null) {
            List<Integer> obtainedWhileAway = newItems(baseline, current);
            if (!obtainedWhileAway.isEmpty()) {
                credit(obtainedWhileAway, current, "while-away");
            }
        }

        known = current;
        storeBaseline(current);
    }

    private void handleChange() {
        Map<Integer, Integer> current = readList();
        List<Integer> added = newItems(known, current);

        boolean viewingAnotherLog = client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) == 1;

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LASTITEM", "changed: new=" + describeIds(added, current)
                    + " list=" + describe(current)
                    + " viewing_another_log=" + viewingAnotherLog
                    + " " + diagnosticsProbe.clogCounts());
        }

        if (viewingAnotherLog) {
            // The overview of another player's log may be drawn from these same
            // varps, so nothing read now can be trusted or remembered
            diagnosticsLog.count("lastitem.ignored_other_players_log");
            return;
        }

        if (added.size() > MAX_PLAUSIBLE_NEW_ITEMS) {
            diagnosticsLog.write("LASTITEM", "ignored: " + added.size() + " new items at once is not a drop");
            diagnosticsLog.count("lastitem.ignored_bulk_change");
            known = current;
            storeBaseline(current);
            return;
        }

        if (!added.isEmpty()) {
            credit(added, current, "live");
        }

        known = current;
        storeBaseline(current);
    }

    private void credit(List<Integer> itemIds, Map<Integer, Integer> list, String reason) {
        Manifest manifest = manifestService.getManifest();
        boolean featureOn = !ShadowMode.ACTIVE && manifest != null && manifest.isNewItemVarpsEnabled();
        boolean allowed = config.autosyncProfile() && PlayerState.isValidPlayerState(client);

        for (Integer itemId : itemIds) {
            diagnosticsProbe.noteLastItemVarpItem(itemId);
            diagnosticsLog.count("lastitem.new_items");
            if (diagnosticsLog.isEnabled()) {
                diagnosticsLog.write("LASTITEM", (featureOn && allowed ? "credited" : "would credit")
                        + " (" + reason + ") " + itemId + " " + diagnosticsProbe.itemName(itemId)
                        + " day=" + list.get(itemId)
                        + " feature_on=" + featureOn + " allowed=" + allowed);
            }

            if (featureOn && allowed) {
                playerDataService.storeNewItem(itemId);
            }
        }

        if (featureOn && allowed) {
            autoSyncScheduler.startRapidSync("collection-last-item");
        }
    }

    /** Ids in {@code current} that {@code previous} did not hold, newest first. */
    private static List<Integer> newItems(Map<Integer, Integer> previous, Map<Integer, Integer> current) {
        List<Integer> added = new ArrayList<>();
        for (Integer itemId : current.keySet()) {
            if (!previous.containsKey(itemId)) {
                added.add(itemId);
            }
        }
        return added;
    }

    private Map<Integer, Integer> readList() {
        Map<Integer, Integer> list = new LinkedHashMap<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            int itemId = client.getVarpValue(FIRST_ITEM_VARP + slot * 2);
            int day = client.getVarpValue(FIRST_ITEM_VARP + slot * 2 + 1);
            if (itemId > 0) {
                list.putIfAbsent(itemId, day);
            }
        }
        return list;
    }

    private Map<Integer, Integer> loadBaseline() {
        try {
            String stored = configManager.getRSProfileConfiguration(RuneProfilePlugin.CONFIG_GROUP, BASELINE_CONFIG_KEY);
            if (stored == null) {
                return null;
            }

            Map<Integer, Integer> baseline = new LinkedHashMap<>();
            for (String entry : stored.split(",")) {
                if (entry.isEmpty()) {
                    continue;
                }
                String[] parts = entry.split(":");
                baseline.put(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
            }
            return baseline;
        } catch (Exception e) {
            log.debug("Unreadable last item baseline", e);
            return null;
        }
    }

    /**
     * Remembered per RuneScape profile so items obtained while the plugin was
     * not running show up as new at the next login.
     */
    private void storeBaseline(Map<Integer, Integer> list) {
        if (!PlayerState.isValidPlayerState(client) || configManager.getRSProfileKey() == null) {
            return;
        }

        // Nothing is kept for players the feature is not switched on for
        Manifest manifest = manifestService.getManifest();
        boolean featureOn = manifest != null && manifest.isNewItemVarpsEnabled();
        if (!featureOn && !diagnosticsLog.isEnabled()) {
            return;
        }

        StringBuilder builder = new StringBuilder();
        for (Map.Entry<Integer, Integer> entry : list.entrySet()) {
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(entry.getKey()).append(':').append(entry.getValue());
        }
        configManager.setRSProfileConfiguration(RuneProfilePlugin.CONFIG_GROUP, BASELINE_CONFIG_KEY, builder.toString());
    }

    private String describe(Map<Integer, Integer> list) {
        List<String> entries = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : list.entrySet()) {
            entries.add(entry.getKey() + " " + diagnosticsProbe.itemName(entry.getKey()) + " day=" + entry.getValue());
        }
        return entries.toString();
    }

    private String describeIds(List<Integer> itemIds, Map<Integer, Integer> list) {
        List<String> entries = new ArrayList<>();
        for (Integer itemId : itemIds) {
            entries.add(itemId + " " + diagnosticsProbe.itemName(itemId) + " day=" + list.get(itemId));
        }
        return entries.toString();
    }
}
