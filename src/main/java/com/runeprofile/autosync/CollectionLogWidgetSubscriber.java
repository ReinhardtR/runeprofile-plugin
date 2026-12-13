package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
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
import java.util.HashSet;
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
            diagnosticsLog.write("CLOGTX", "requesting a full transmit (search op) " + diagnosticsProbe.clogCounts());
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

        Map<Integer, Integer> transmitted = playerDataService.getStoredItems();
        int countVarp = client.getVarpValue(VarPlayerID.COLLECTION_COUNT);

        diagnosticsLog.write("CLOGTX", "done: script_calls=" + transmitItemCount
                + " stored_items=" + transmitted.size()
                + " ticks=" + (client.getTickCount() - transmitStartTick)
                + " client_cycles=" + (client.getGameCycle() - transmitStartCycle)
                + " " + diagnosticsProbe.clogCounts()
                + " obtained_vs_count_varp=" + (transmitted.size() - countVarp)
                + " manual=" + isManualSync
                + " pending_deltas=" + playerDataService.getPendingItemDeltas()
                + " arg3_values=" + (transmitThirdArguments.size() <= 40
                ? transmitThirdArguments.toString() : transmitThirdArguments.size() + " distinct"));
        diagnosticsLog.count("clog.transmits");

        writeDrift(transmitted);

        transmitItemCount = 0;
        transmitThirdArguments.clear();
        transmitSeenIds.clear();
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

            if (before == 0 && after == 0 && !transmitSeenIds.contains(itemId)) {
                // Looted, but the log has never named it: not a log item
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
                        + " before=" + before + " after=" + after + " looted=" + lootedQuantity);
                continue;
            }

            wrong++;
            String kind;
            if (lootedQuantity == 0) {
                kind = "gained-with-no-loot-seen";
            } else if (gained == 0) {
                kind = "looted-but-log-did-not-move";
            } else {
                kind = lootedQuantity > gained ? "loot-overcounts" : "loot-undercounts";
            }
            diagnosticsLog.count("clog.drift." + kind);
            if (wrong <= 300) {
                diagnosticsLog.write("DRIFT", kind + " " + itemId + " " + diagnosticsProbe.itemName(itemId)
                        + " before=" + before + " after=" + after + " gained=" + gained
                        + " looted=" + lootedQuantity + (before == 0 ? " (new item)" : ""));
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
