package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.Manifest;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private ManifestService manifestService;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @Inject
    private RuneProfilePlugin plugin;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    private boolean isManualSync = false;
    private boolean isAutoClogRetrieval = false;
    private int tickCollectionLogScriptFired = -1;

    // The log is read once each time it is opened: the setup script also runs
    // when the player switches tabs, and each read is a full transmit
    private boolean readRequestedThisOpen = false;

    // item id -> quantity, as the transmit in progress reported them
    private final Map<Integer, Integer> transmitted = new HashMap<>();

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
        reset();
    }

    public void reset() {
        isManualSync = false;
        isAutoClogRetrieval = false;
        tickCollectionLogScriptFired = -1;
        readRequestedThisOpen = false;
        transmitted.clear();
        playerDataService.onCollectionLogReadAborted();
    }

    @Subscribe
    public void onWidgetClosed(WidgetClosed event) {
        if (event.getGroupId() == InterfaceID.COLLECTION) {
            readRequestedThisOpen = false;
        }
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
            playerDataService.onCollectionLogTransmitted(new HashMap<>(transmitted));
            transmitted.clear();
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
            return;
        }

        tickCollectionLogScriptFired = client.getTickCount();

        Object[] args = preFired.getScriptEvent().getArguments();
        int itemId = (int) args[1];
        int quantity = (int) args[2];
        log.debug("Item id: {}, Quantity: {}", itemId, quantity);

        // Applied all at once when the transmit is over, see onGameTick
        transmitted.put(itemId, quantity);
        playerDataService.onCollectionLogItemRead(itemId, quantity);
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
            dropReadItems();
            return;
        }

        // guard against re-triggering from the init script we run below (which
        // re-fires setup), and from tab switches while the log stays open
        if (isAutoClogRetrieval || readRequestedThisOpen) {
            return;
        }

        isAutoClogRetrieval = true;
        readRequestedThisOpen = true;
        diagnosticsLog.write("CLOGTX", "requesting a full transmit");
        client.menuAction(-1, InterfaceID.Collection.SEARCH_TOGGLE, MenuAction.CC_OP, 1, -1, "Search", null);
        client.runScript(COLLECTION_INIT_SCRIPT);
    }

    /**
     * Compares a finished transmit with what this session expected the log to
     * hold: the quantities it synced plus the increases it recorded since. Each
     * difference is a place where tracking from loot or new items went wrong.
     */
    private void writeTransmitDiagnostics() {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }

        Manifest manifest = manifestService.getManifest();
        Set<Integer> logItemIds = manifest != null ? manifest.getCollectionLogItemIds() : Collections.emptySet();
        Map<Integer, Integer> expected = playerDataService.getExpectedItems();

        List<String> unknown = new ArrayList<>();
        List<String> differences = new ArrayList<>();
        int obtained = 0;
        for (Map.Entry<Integer, Integer> item : transmitted.entrySet()) {
            int itemId = item.getKey();
            int quantity = item.getValue();
            if (quantity > 0) {
                obtained++;
            }
            if (!logItemIds.isEmpty() && !logItemIds.contains(itemId) && quantity > 0) {
                unknown.add(itemId + " " + diagnosticsLog.itemName(itemId) + " x" + quantity);
            }

            Integer expectedQuantity = expected.get(itemId);
            if (expectedQuantity != null && expectedQuantity != quantity) {
                differences.add(itemId + " " + diagnosticsLog.itemName(itemId)
                        + " expected=" + expectedQuantity + " actual=" + quantity);
            }
        }
        for (Map.Entry<Integer, Integer> item : expected.entrySet()) {
            if (!transmitted.containsKey(item.getKey())) {
                differences.add(item.getKey() + " " + diagnosticsLog.itemName(item.getKey())
                        + " expected=" + item.getValue() + " actual=missing");
            }
        }

        diagnosticsLog.write("CLOGTX", "done: obtained=" + obtained
                + " count_varp=" + client.getVarpValue(VarPlayerID.COLLECTION_COUNT)
                + " manual=" + isManualSync
                + " pending_deltas=" + playerDataService.getPendingItemDeltas()
                + " not_in_manifest=" + unknown);
        diagnosticsLog.write("DRIFT", (expected.isEmpty() ? "nothing synced yet this session"
                : "compared=" + expected.size() + " differences=" + differences.size() + " " + differences));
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
                dropReadItems();
            }
        }
    }

    private void dropReadItems() {
        // Including those of a read that has not finished
        reset();
        playerDataService.clearItems();
    }
}
