package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.diagnostics.ClogItems;
import com.runeprofile.diagnostics.DiagnosticsProbe;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.MenuAction;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ScheduledExecutorService;

@Slf4j
@Singleton
public class CollectionLogWidgetSubscriber {
    private static final int COLLECTION_DELAYED_TRANSMIT = 4100;
    private static final int COLLECTION_LOG_SETUP = 7797;
    private static final int COLLECTION_INIT_SCRIPT = 2240;

    @Inject
    private EventBus eventBus;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private Client client;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @Inject
    private DiagnosticsProbe diagnosticsProbe;

    @Inject
    private RuneProfilePlugin plugin;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    private boolean isManualSync = false;
    private boolean isAutoClogRetrieval = false;
    private int tickCollectionLogScriptFired = -1;

    // Diagnostics only: the transmit in progress
    private int transmitItemCount;
    private int transmitStartTick;
    private int transmitStartCycle;
    private int transmitLineItems;
    private final StringBuilder transmitLine = new StringBuilder();
    private final Map<String, Integer> transmitThirdArguments = new TreeMap<>();
    // Every id the transmit named, including ones reported with quantity 0
    private final Set<Integer> transmitSeenIds = new HashSet<>();
    private int lastTransmitRequestTick = -1;
    // third argument -> the ids sent with it, to find out what it stands for
    private final Map<String, List<Integer>> transmitIdsByThirdArgument = new TreeMap<>();
    private final Map<Integer, Integer> transmitCallsPerId = new TreeMap<>();
    private final Map<Integer, Set<Integer>> transmitQuantitiesPerId = new TreeMap<>();
    private final Map<Integer, Integer> transmitLatestQuantity = new HashMap<>();

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        isManualSync = false;
        isAutoClogRetrieval = false;
        tickCollectionLogScriptFired = -1;
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged gameStateChanged) {
        GameState gameState = gameStateChanged.getGameState();
        if (gameState != GameState.HOPPING && gameState != GameState.LOGGED_IN) {
            reset();
        }
    }

    // Code from: WikiSync
    // Repository: https://github.com/weirdgloop/WikiSync
    // License: BSD 2-Clause License
    @Subscribe
    public void onGameTick(GameTick gameTick) {
        int tick = client.getTickCount();
        boolean hasClogScriptFired = tickCollectionLogScriptFired != -1;
        boolean hasBufferPassed = tickCollectionLogScriptFired + 2 < tick;
        if (hasClogScriptFired && hasBufferPassed) {
            tickCollectionLogScriptFired = -1;
            log.debug("Clog items script has fired, is manual sync: {}", isManualSync);
            writeTransmitDiagnostics();
            playerDataService.onCollectionLogTransmitted();
            if (isManualSync) {
                scheduledExecutorService.execute(() -> plugin.updateProfileAsync(false, "manual-update-button-clog"));
                isManualSync = false;
            } else if (config.autosyncProfile() && PlayerState.isValidPlayerState(client)
                    && playerDataService.hasUnsyncedItems()) {
                log.debug("Collection log has unsynced items, syncing");
                autoSyncScheduler.startRapidSync("collection-log-open");
            }
            isAutoClogRetrieval = false;
        }
    }

    // Code from: WikiSync
    // Repository: https://github.com/weirdgloop/WikiSync
    // License: BSD 2-Clause License
    @Subscribe
    public void onScriptPreFired(ScriptPreFired preFired) {
        if (preFired.getScriptId() != COLLECTION_DELAYED_TRANSMIT) {
            return;
        }

        // prevent reacting to scripts fired when opened from adventure log
        // e.g. other plugins might fire the collection log script when viewing other players' collection logs
        boolean isOpenedFromAdventureLog = client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) == 1;
        if (isOpenedFromAdventureLog) {
            diagnosticsLog.count("clog.transmit_ignored_other_players_log");
            return;
        }

        tickCollectionLogScriptFired = client.getTickCount();

        Object[] args = preFired.getScriptEvent().getArguments();
        int itemId = (int) args[1];
        int quantity = (int) args[2];
        log.debug("Item id: {}, Quantity: {}", itemId, quantity);

        if (diagnosticsLog.isEnabled()) {
            recordTransmittedItem(itemId, quantity, args.length > 3 ? args[3] : null);
        }

        playerDataService.storeItem(itemId, quantity);
    }

    // When the collection log is opened, automatically make the server transmit every clog
    // entry so the full collection log is stored for the next auto-sync (no profile update is
    // triggered here). The menuAction "Search" op is what requests the data from the server;
    // re-running the collection log init script then resets the view, closing the search again.
    @Subscribe
    public void onScriptPostFired(ScriptPostFired scriptPostFired) {
        if (scriptPostFired.getScriptId() != COLLECTION_LOG_SETUP) {
            return;
        }

        // disallow retrieving from the adventure log, to avoid storing another player's
        // collection log while viewing it through the POH adventure log.
        boolean isOpenedFromAdventureLog = client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) == 1;
        if (isOpenedFromAdventureLog) {
            playerDataService.clearItems();
            return;
        }

        // guard against re-triggering from the init script we run below (which re-fires setup)
        if (isAutoClogRetrieval) {
            return;
        }

        isAutoClogRetrieval = true;
        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("CLOGTX", "requesting a full transmit (search op) " + diagnosticsProbe.clogCounts()
                    + " ticks_since_previous_request=" + (lastTransmitRequestTick < 0 ? "first"
                    : String.valueOf(client.getTickCount() - lastTransmitRequestTick)));
            lastTransmitRequestTick = client.getTickCount();
        }
        client.menuAction(-1, InterfaceID.Collection.SEARCH_TOGGLE, MenuAction.CC_OP, 1, -1, "Search", null);
        client.runScript(COLLECTION_INIT_SCRIPT);
    }

    // ------------------------------------------------------------ diagnostics

    /**
     * One transmitted item. args[3] is a third value the game's own transmit
     * script never reads; it is written out to find out what the server puts
     * there, a per-item count cap being the useful answer.
     */
    private void recordTransmittedItem(int itemId, int quantity, Object thirdArgument) {
        if (transmitItemCount == 0) {
            transmitStartTick = client.getTickCount();
            transmitStartCycle = client.getGameCycle();
        }
        transmitItemCount++;
        transmitSeenIds.add(itemId);
        transmitIdsByThirdArgument.computeIfAbsent(String.valueOf(thirdArgument), k -> new ArrayList<>()).add(itemId);
        transmitCallsPerId.merge(itemId, 1, Integer::sum);
        transmitQuantitiesPerId.computeIfAbsent(itemId, k -> new HashSet<>()).add(quantity);
        if (quantity > 0) {
            transmitLatestQuantity.put(itemId, quantity);
        }
        if (quantity <= 0) {
            diagnosticsLog.count("clog.transmit_items_with_zero_quantity");
        }
        transmitThirdArguments.merge(String.valueOf(thirdArgument), 1, Integer::sum);

        transmitLine.append(transmitLine.length() > 0 ? " " : "")
                .append(itemId).append(':').append(quantity).append(':').append(thirdArgument);
        if (++transmitLineItems == 30) {
            flushTransmitLine();
        }
    }

    private void flushTransmitLine() {
        if (transmitLineItems > 0) {
            diagnosticsLog.write("CLOGTX", "id:qty:arg3 " + transmitLine);
            transmitLine.setLength(0);
            transmitLineItems = 0;
        }
    }

    /**
     * Sums up a finished transmit and compares it with what this session
     * expected the log to hold: the quantities it synced earlier plus every
     * increase it recorded from loot since. Each difference is a place where
     * tracking increases from loot got it wrong.
     */
    private void writeTransmitDiagnostics() {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }

        flushTransmitLine();

        // Taken from the script calls themselves: a sync that finishes while the
        // transmit is still being buffered empties the service's stored items.
        Map<Integer, Integer> transmitted = new HashMap<>(transmitLatestQuantity);
        int storedItems = playerDataService.getStoredItems().size();
        int countVarp = client.getVarpValue(VarPlayerID.COLLECTION_COUNT);

        diagnosticsLog.write("CLOGTX", "done: script_calls=" + transmitItemCount
                + " transmit_items=" + transmitted.size()
                + " stored_items=" + storedItems
                + (storedItems < transmitted.size() ? " (a sync emptied the store during this transmit)" : "")
                + " ticks=" + (client.getTickCount() - transmitStartTick)
                + " client_cycles=" + (client.getGameCycle() - transmitStartCycle)
                + " " + diagnosticsProbe.clogCounts()
                + " obtained_vs_count_varp=" + (transmitted.size() - countVarp)
                + " manual=" + isManualSync
                + " pending_deltas=" + playerDataService.getPendingItemDeltas()
                + " arg3_values=" + (transmitThirdArguments.size() <= 40
                ? transmitThirdArguments.toString() : transmitThirdArguments.size() + " distinct"));
        diagnosticsLog.count("clog.transmits");

        writeTransmitStructure(transmitted, countVarp);
        writeDrift(transmitted);
        playerDataService.setLastTransmitItems(transmitted);
        diagnosticsProbe.resetInventoryGains();

        transmitItemCount = 0;
        transmitThirdArguments.clear();
        transmitSeenIds.clear();
        transmitIdsByThirdArgument.clear();
        transmitCallsPerId.clear();
        transmitQuantitiesPerId.clear();
        transmitLatestQuantity.clear();
    }

    /**
     * What the transmit itself tells about the log: how its item count relates
     * to the count varp, which quantities look capped, and what the third
     * argument is.
     */
    private void writeTransmitStructure(Map<Integer, Integer> transmitted, int countVarp) {
        List<Integer> repeated = new ArrayList<>();
        List<String> conflicting = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Map.Entry<Integer, Integer> calls : transmitCallsPerId.entrySet()) {
            int itemId = calls.getKey();
            if (calls.getValue() > 1) {
                repeated.add(itemId);
            }
            if (transmitQuantitiesPerId.get(itemId).size() > 1) {
                conflicting.add(itemId + " " + diagnosticsProbe.itemName(itemId) + "=" + transmitQuantitiesPerId.get(itemId));
            }
            if (!ClogItems.isLogItem(itemId)) {
                unknown.add(itemId + " " + diagnosticsProbe.itemName(itemId) + " x" + transmitted.getOrDefault(itemId, 0));
            }
        }

        diagnosticsLog.write("CLOGTX", "structure: unique_ids=" + transmitCallsPerId.size()
                + " with_quantity=" + transmitted.size()
                + " count_varp=" + countVarp
                + " ids_sent_more_than_once=" + repeated.size()
                + " ids_with_differing_quantities=" + conflicting
                + " ids_missing_from_bundled_list=" + unknown);

        // Quantities shared by several items are probably caps
        Map<Integer, List<Integer>> byQuantity = new TreeMap<>();
        for (Map.Entry<Integer, Integer> item : transmitted.entrySet()) {
            if (item.getValue() >= 100) {
                byQuantity.computeIfAbsent(item.getValue(), k -> new ArrayList<>()).add(item.getKey());
            }
        }
        StringBuilder caps = new StringBuilder();
        for (Map.Entry<Integer, List<Integer>> quantity : byQuantity.entrySet()) {
            if (quantity.getValue().size() < 2 && quantity.getKey() != 65535 && quantity.getKey() != 250) {
                continue;
            }
            caps.append("  ").append(quantity.getKey()).append(": ");
            for (Integer itemId : quantity.getValue()) {
                caps.append(itemId).append(' ').append(diagnosticsProbe.itemName(itemId)).append(", ");
            }
        }
        diagnosticsLog.write("CLOGTX", "quantities shared by several items (possible caps):"
                + (caps.length() > 0 ? caps : " none"));

        // If the third argument is a page, every id sent with it shares a page
        StringBuilder pages = new StringBuilder();
        int unexplained = 0;
        for (Map.Entry<String, List<Integer>> group : transmitIdsByThirdArgument.entrySet()) {
            Set<String> common = null;
            for (Integer itemId : group.getValue()) {
                String itemPages = ClogItems.pages(itemId);
                if (itemPages == null) {
                    continue;
                }
                Set<String> names = new HashSet<>(Arrays.asList(itemPages.split("; ")));
                if (common == null) {
                    common = names;
                } else {
                    common.retainAll(names);
                }
            }
            if (common == null || common.size() != 1) {
                unexplained++;
            }
            pages.append("  ").append(group.getKey()).append('=')
                    .append(common == null ? "?" : common.size() == 1 ? common.iterator().next() : common.toString())
                    .append('(').append(group.getValue().size()).append(')');
            if (pages.length() > 3500) {
                diagnosticsLog.write("CLOGTX", "arg3 -> shared page (items):" + pages);
                pages.setLength(0);
            }
        }
        diagnosticsLog.write("CLOGTX", "arg3 -> shared page (items):" + pages
                + "  | groups_without_exactly_one_shared_page=" + unexplained);
    }

    /**
     * Compares this transmit with the previous one plus everything looted in
     * between. An item whose quantity moved by exactly what was looted is
     * right; anything else is a place where counting from loot goes wrong, and
     * the line says in which direction.
     */
    private void writeDrift(Map<Integer, Integer> transmitted) {
        Map<Integer, Integer> baseline = playerDataService.getLastTransmitItems();
        Map<Integer, Integer> looted = playerDataService.getPendingItemDeltas();
        Map<Integer, Integer> pickedUp = diagnosticsProbe.getInventoryGains();

        if (baseline.isEmpty()) {
            diagnosticsLog.write("DRIFT", "summary: baseline set from this transmit (" + transmitted.size()
                    + " items); loot seen before it is not compared: " + looted);
            return;
        }

        Set<Integer> itemIds = new HashSet<>(baseline.keySet());
        itemIds.addAll(transmitted.keySet());
        itemIds.addAll(looted.keySet());

        int compared = 0;
        int exact = 0;
        int wrong = 0;
        int notLogItems = 0;

        for (Integer itemId : itemIds) {
            int before = baseline.getOrDefault(itemId, 0);
            int after = transmitted.getOrDefault(itemId, 0);
            int lootedQuantity = looted.getOrDefault(itemId, 0);
            int gained = after - before;

            int inventoryGained = pickedUp.getOrDefault(itemId, 0);
            String pages = ClogItems.pages(itemId);

            if (pages == null && before == 0 && after == 0) {
                // Looted, but neither the log nor the bundled list names it
                notLogItems++;
                continue;
            }
            if (gained == 0 && lootedQuantity == 0) {
                continue;
            }

            compared++;
            if (gained == lootedQuantity) {
                exact++;
                diagnosticsLog.write("DRIFT", "exact " + itemId + " " + diagnosticsProbe.itemName(itemId)
                        + " before=" + before + " after=" + after + " looted=" + lootedQuantity
                        + " inv_gained=" + inventoryGained + " pages=" + pages);
                continue;
            }

            wrong++;
            String kind;
            if (lootedQuantity == 0) {
                kind = "gained-with-no-loot-seen";
            } else if (gained == 0 && (after == 250 || after == 65535)) {
                kind = "looted-at-cap";
            } else if (gained == 0 && after == 1) {
                // The game counts some items once however many are obtained
                kind = "looted-but-log-stays-at-1";
            } else if (gained == 0 && after == 0) {
                kind = "looted-log-item-not-in-log";
            } else if (gained == 0) {
                kind = "looted-but-log-did-not-move";
            } else {
                kind = lootedQuantity > gained ? "loot-overcounts" : "loot-undercounts";
            }
            diagnosticsLog.count("clog.drift." + kind);
            if (wrong <= 300) {
                diagnosticsLog.write("DRIFT", kind + " " + itemId + " " + diagnosticsProbe.itemName(itemId)
                        + " before=" + before + " after=" + after + " gained=" + gained
                        + " looted=" + lootedQuantity + " inv_gained=" + inventoryGained
                        + " pages=" + pages + (before == 0 && after > 0 ? " (new item)" : ""));
            }
        }

        diagnosticsLog.write("DRIFT", "summary: changed_or_looted=" + compared + " exact=" + exact
                + " wrong=" + wrong + " looted_items_not_in_log=" + notLogItems);
    }

    public void triggerManualSync() {
        isManualSync = true;
    }

    // fail-safe to clear stored items if the collection log is opened from the adventure log
    @Subscribe
    public void onVarbitChanged(VarbitChanged varbitChanged) {
        if (varbitChanged.getVarbitId() == VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) {
            boolean isOpenedFromAdventureLog = client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN) == 1;
            if (isOpenedFromAdventureLog) {
                log.debug("Collection log opened from adventure log, clearing stored items to avoid incorrect updates.");
                playerDataService.clearItems();
            }
        }
    }
}
