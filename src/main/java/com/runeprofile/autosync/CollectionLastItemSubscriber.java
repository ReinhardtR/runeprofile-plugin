package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.utils.AccountHash;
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
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.RuneScapeProfileChanged;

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
 * name, so ambiguous names are no problem, and still holds items obtained
 * while the plugin was not running. The varps change in the same tick as the
 * item is credited, for every source, including ones with no loot event.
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

    // Not the settings' group: saving there tells everything that follows the
    // settings that they changed, which among others restarts the sync timer
    private static final String BASELINE_CONFIG_GROUP = RuneProfilePlugin.CONFIG_GROUP + "-data";
    private static final String BASELINE_CONFIG_KEY = "clogLastItems";

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ConfigManager configManager;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    // item id -> day obtained, as the varps last stood
    private Map<Integer, Integer> known = new LinkedHashMap<>();
    private int loggedInTick = -1;
    private boolean settled;
    private boolean dirty;
    // Only remembered once the new items in it reached the server, so they are
    // found again at the next login if they never do
    private boolean baselineDue;

    public void startUp() {
        eventBus.register(this);
        // Turned on while playing: no login is coming
        clientThread.invokeLater(() -> {
            if (loggedInTick < 0 && LoginLoading.isInGame(client.getGameState())) {
                loggedInTick = client.getTickCount();
            }
        });
    }

    public void shutDown() {
        eventBus.unregister(this);
        reset();
    }

    public void reset() {
        known = new LinkedHashMap<>();
        loggedInTick = -1;
        settled = false;
        dirty = false;
        baselineDue = false;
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

    /** A hop to or from a seasonal world: another list, with its own baseline. */
    @Subscribe
    public void onRuneScapeProfileChanged(RuneScapeProfileChanged event) {
        reset();
        if (LoginLoading.isInGame(client.getGameState())) {
            loggedInTick = client.getTickCount();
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
            // Without an account nothing found could be credited
            if (client.getTickCount() >= loggedInTick + SETTLE_TICKS
                    && AccountHash.isAccount(client.getAccountHash())) {
                settle();
            }
            return;
        }

        if (dirty) {
            dirty = false;
            handleChange();
        }

        if (baselineDue && !playerDataService.hasUnsentNewItems()) {
            baselineDue = false;
            storeBaseline(known);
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
                    + " stored_baseline=" + (baseline == null ? "none" : describe(baseline)));
        }

        if (current.isEmpty()) {
            // Nothing obtained yet, or not sent yet: later changes are compared
            // with last session's list
            known = baseline != null ? baseline : current;
            return;
        }

        if (baseline != null) {
            List<Integer> obtainedWhileAway = newItems(baseline, current);
            if (!isShift(baseline, current, obtainedWhileAway)) {
                if (current.size() < baseline.size()) {
                    // Still filling in; the rest arrives as a change
                    known = baseline;
                    return;
                }
                diagnosticsLog.write("LASTITEM", "not credited: list is not last session's with new items in front");
            } else if (!obtainedWhileAway.isEmpty()) {
                credit(obtainedWhileAway, current, false);
            }
        }

        known = current;
        baselineDue = true;
    }

    private void handleChange() {
        Map<Integer, Integer> current = readList();
        List<Integer> added = newItems(known, current);

        boolean viewingAnotherLog = client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) == 1;

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LASTITEM", "changed: new=" + describeIds(added, current)
                    + " viewing_another_log=" + viewingAnotherLog);
        }

        if (viewingAnotherLog) {
            // The overview of another player's log may be drawn from these same
            // varps, so nothing read now can be trusted or remembered
            return;
        }

        if (!isShift(known, current, added)) {
            if (current.size() < known.size()) {
                // Part of the list read as empty, as on a world hop: wait for the rest
                diagnosticsLog.write("LASTITEM", "ignored: partial list of " + current.size());
                return;
            }
            diagnosticsLog.write("LASTITEM", "not credited: list is not the last one with new items in front");
            known = current;
            baselineDue = true;
            return;
        }

        if (added.size() > MAX_PLAUSIBLE_NEW_ITEMS) {
            diagnosticsLog.write("LASTITEM", "ignored: " + added.size() + " new items at once is not a drop");
            known = current;
            baselineDue = true;
            return;
        }

        if (!added.isEmpty()) {
            credit(added, current, true);
        }

        known = current;
        baselineDue = true;
    }

    /**
     * @param live false for items obtained while the plugin was not running,
     *             whose loot is not coming
     */
    private void credit(List<Integer> itemIds, Map<Integer, Integer> list, boolean live) {
        if (!config.autosyncProfile() || !PlayerState.isValidPlayerState(client)) {
            return;
        }

        for (Integer itemId : itemIds) {
            playerDataService.storeNewItem(itemId, live);
            if (diagnosticsLog.isEnabled()) {
                diagnosticsLog.write("LASTITEM", "credited (" + (live ? "live" : "while-away") + ") " + itemId
                        + " " + diagnosticsLog.itemName(itemId) + " day=" + list.get(itemId));
            }
        }

        autoSyncScheduler.startRapidSync("collection-last-item");
    }

    /**
     * Whether {@code current} is {@code previous} with {@code added} pushed in
     * front, the oldest falling off the end: how the game updates the list.
     * Anything else is a list being sent or reset, not items being obtained.
     */
    static boolean isShift(Map<Integer, Integer> previous, Map<Integer, Integer> current, List<Integer> added) {
        List<Integer> before = new ArrayList<>(previous.keySet());
        List<Integer> after = new ArrayList<>(current.keySet());
        int shift = added.size();
        if (after.size() != Math.min(SLOTS, before.size() + shift)) {
            return false;
        }
        for (int i = 0; i < after.size(); i++) {
            boolean expected = i < shift ? added.contains(after.get(i)) : after.get(i).equals(before.get(i - shift));
            if (!expected) {
                return false;
            }
        }
        return true;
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

    Map<Integer, Integer> loadBaseline() {
        try {
            String stored = configManager.getRSProfileConfiguration(BASELINE_CONFIG_GROUP, BASELINE_CONFIG_KEY);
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
    void storeBaseline(Map<Integer, Integer> list) {
        if (!config.autosyncProfile() || !PlayerState.isValidPlayerState(client)
                || configManager.getRSProfileKey() == null) {
            return;
        }

        StringBuilder builder = new StringBuilder();
        for (Map.Entry<Integer, Integer> entry : list.entrySet()) {
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(entry.getKey()).append(':').append(entry.getValue());
        }
        configManager.setRSProfileConfiguration(BASELINE_CONFIG_GROUP, BASELINE_CONFIG_KEY, builder.toString());
    }

    private String describe(Map<Integer, Integer> list) {
        List<String> entries = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : list.entrySet()) {
            entries.add(entry.getKey() + " " + diagnosticsLog.itemName(entry.getKey()) + " day=" + entry.getValue());
        }
        return entries.toString();
    }

    private String describeIds(List<Integer> itemIds, Map<Integer, Integer> list) {
        List<String> entries = new ArrayList<>();
        for (Integer itemId : itemIds) {
            entries.add(itemId + " " + diagnosticsLog.itemName(itemId) + " day=" + list.get(itemId));
        }
        return entries.toString();
    }
}
