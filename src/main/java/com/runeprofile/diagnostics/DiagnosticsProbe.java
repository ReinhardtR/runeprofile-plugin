package com.runeprofile.diagnostics;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.autosync.ManifestService;
import com.runeprofile.data.Manifest;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.ScriptEvent;
import net.runelite.api.TileItem;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Passive observer that writes everything relevant to loot and collection log
 * tracking into the {@link DiagnosticsLog}: what the game sent, what RuneLite
 * made of it and what the player did around it. It never changes plugin
 * behaviour and is only registered in a development client.
 * <p>
 * The point is to answer questions about game behaviour from one play session's
 * log instead of a new in-game test per question. See docs/diagnostics.md for
 * the line categories and the experiments they answer.
 */
@Slf4j
@Singleton
public class DiagnosticsProbe {
    // How long every var change is logged after something interesting happened,
    // and how far back the buffer of changes before it reaches
    private static final int VAR_WINDOW_TICKS_AFTER = 6;
    private static final int VAR_WINDOW_TICKS_BEFORE = 3;
    private static final int VAR_WINDOW_MAX_LINES = 120;
    private static final int VAR_BUFFER_SIZE = 600;

    private static final int GROUND_ITEMS_PER_TICK = 30;
    private static final int CONTAINER_ITEMS_PER_LINE = 80;

    // Vars are not populated the instant the game state flips to logged in, so
    // the state is written twice to show what arrives when
    private static final int[] LOGIN_SNAPSHOT_TICKS = {2, 10, 50};

    private static final Map<Integer, String> SCRIPTS = new HashMap<>();

    static {
        SCRIPTS.put(2240, "collection_init");
        SCRIPTS.put(2730, "collection_draw_list");
        SCRIPTS.put(2733, "collection_item_click");
        SCRIPTS.put(4084, "collection_toggle_search");
        SCRIPTS.put(4087, "collection_search_button_press");
        SCRIPTS.put(4900, "collection_tab_link");
        SCRIPTS.put(7797, "collection_draw");
        SCRIPTS.put(7802, "collection_overview_init_frame");
        SCRIPTS.put(7808, "collection_overview_draw");
        SCRIPTS.put(7810, "collection_overview_last_obtained");
        SCRIPTS.put(3343, "notification_display_init");
        SCRIPTS.put(3345, "notification_store_data");
        SCRIPTS.put(3346, "notification_start");
        SCRIPTS.put(3347, "notification_delay");
        SCRIPTS.put(3348, "notification_end");
        SCRIPTS.put(7189, "loottracker_clear_data");
        SCRIPTS.put(7191, "loottracker_register_source_npc");
        SCRIPTS.put(7192, "loottracker_add_drop_npc");
        SCRIPTS.put(7193, "loottracker_register_source_loc");
        SCRIPTS.put(7194, "loottracker_add_drop_loc");
        SCRIPTS.put(7195, "loottracker_register_source_obj");
        SCRIPTS.put(7196, "loottracker_add_drop_obj");
        SCRIPTS.put(7197, "loottracker_register_source_custom");
        SCRIPTS.put(7198, "loottracker_add_drop_custom");
    }

    // Page draws worth a header read afterwards
    private static final int SCRIPT_COLLECTION_DRAW_LIST = 2730;
    private static final int SCRIPT_COLLECTION_DRAW = 7797;
    private static final int SCRIPT_NOTIFICATION_DELAY = 3347;
    private static final int SCRIPT_COLLECTION_TRANSMIT = 4100;
    private static final int EVENT_SOURCE_NAME_ENUM = 4976;

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ItemManager itemManager;

    @Inject
    private ConfigManager configManager;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private ManifestService manifestService;

    private boolean registered;

    // A var that changes this often is a clock or a timer, not a finding
    private static final int VAR_WINDOW_MUTE_AFTER = 40;
    private final Map<Long, Integer> varWindowWrites = new HashMap<>();

    // Log items that entered the inventory since the last full transmit
    private final Map<Integer, Integer> inventoryGains = new ConcurrentHashMap<>();

    // For spotting loot one side saw and the other did not
    private int lastFeedScriptTick = -100;
    private final List<Object[]> pendingDeaths = new ArrayList<>();
    private boolean notificationTextWritten;
    private static final int KILL_FEED_WAIT_TICKS = 10;

    private final Map<Long, Integer> lastVarValues = new HashMap<>();
    private final Deque<String[]> recentVarChanges = new ArrayDeque<>();
    private int varWindowUntilTick = -1;
    private int varWindowLines;

    private final Map<Integer, Map<Integer, Long>> containerSnapshots = new HashMap<>();
    private final List<String> groundItemsThisTick = new ArrayList<>();
    private int groundItemsSkippedThisTick;

    private int loggedInTick = -1;
    private int nextLoginSnapshot;
    private int lastRegion = -1;
    private boolean lastInstanced;

    // What each new-item signal reported this session, compared on shutdown
    private final Set<Integer> notificationItemIds = new LinkedHashSet<>();
    private final Set<String> unresolvedNotificationNames = new LinkedHashSet<>();
    private final Set<Integer> lastItemVarpItemIds = new LinkedHashSet<>();

    public void startUp() {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }
        eventBus.register(this);
        registered = true;
        diagnosticsLog.write("PROBE", "started: named varbits=" + GameValNames.varbits().size()
                + " varps=" + GameValNames.varps().size()
                + " loottracker_plugin=" + configManager.getConfiguration("runelite", "loottrackerplugin")
                + " chatcommands_plugin=" + configManager.getConfiguration("runelite", "chatcommandsplugin"));
    }

    public void shutDown() {
        if (!registered) {
            return;
        }
        eventBus.unregister(this);
        registered = false;
        writeReconciliation("shutdown");
    }

    // ---------------------------------------------------------------- hooks
    // Called by the tracking code so the log can say how the signals compare.

    /** The chat message or popup announced a new collection log item. */
    public void noteNotificationItem(String via, String itemName, Integer itemId, String outcome) {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }
        if (itemId != null) {
            notificationItemIds.add(itemId);
        } else {
            unresolvedNotificationNames.add(itemName);
        }
        diagnosticsLog.write("CLOGNEW", "via=" + via + " name=\"" + itemName + "\" id=" + itemId
                + " outcome=" + outcome + " " + clogCounts());
        diagnosticsLog.count("clognew." + via);
        openVarWindow("clog-notification");
    }

    /** The last-obtained varps reported a new collection log item. */
    public void noteLastItemVarpItem(int itemId) {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }
        lastItemVarpItemIds.add(itemId);
        openVarWindow("clog-last-item-varp");
    }

    /** Every var change is logged for a few ticks around the reason given. */
    public void openVarWindow(String reason) {
        if (!diagnosticsLog.isEnabled()) {
            return;
        }

        int tick = client.getTickCount();
        boolean alreadyOpen = tick <= varWindowUntilTick;
        varWindowUntilTick = tick + VAR_WINDOW_TICKS_AFTER;
        if (alreadyOpen) {
            return;
        }

        varWindowLines = 0;
        diagnosticsLog.write("VARWIN", "open reason=" + reason);
        for (String[] change : recentVarChanges) {
            if (Integer.parseInt(change[0]) >= tick - VAR_WINDOW_TICKS_BEFORE) {
                writeVarWindowLine("(t=" + change[0] + ") " + change[1]);
            }
        }
    }

    /** Log items that entered the inventory since {@link #resetInventoryGains()}. */
    public Map<Integer, Integer> getInventoryGains() {
        return new HashMap<>(inventoryGains);
    }

    public void resetInventoryGains() {
        inventoryGains.clear();
    }

    /** " [log]" after a collection log item's name, so any item list shows which ones matter. */
    private static String logMark(int itemId) {
        return ClogItems.isLogItem(itemId) ? " [log]" : "";
    }

    public String itemName(int itemId) {
        try {
            return itemManager.getItemComposition(itemId).getName();
        } catch (Exception e) {
            return "?";
        }
    }

    /** "1234 Name xN" for each stack, the common way items are written. */
    public String describeItems(Collection<ItemStack> items) {
        StringBuilder builder = new StringBuilder();
        for (ItemStack item : items) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(item.getId()).append(' ').append(itemName(item.getId()))
                    .append(" x").append(item.getQuantity()).append(logMark(item.getId()));
        }
        return builder.length() > 0 ? builder.toString() : "(none)";
    }

    public String clogCounts() {
        return "clog_count=" + client.getVarpValue(VarPlayerID.COLLECTION_COUNT)
                + "/" + client.getVarpValue(VarPlayerID.COLLECTION_COUNT_MAX);
    }

    // ---------------------------------------------------------- game state

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState gameState = event.getGameState();
        diagnosticsLog.write("STATE", gameState.name());

        if (gameState == GameState.LOGGED_IN) {
            if (loggedInTick < 0) {
                loggedInTick = client.getTickCount();
                nextLoginSnapshot = 0;
            }
            return;
        }

        if (gameState == GameState.LOGIN_SCREEN) {
            writeReconciliation("logout");
            loggedInTick = -1;
            lastVarValues.clear();
            recentVarChanges.clear();
            containerSnapshots.clear();
            lastRegion = -1;
        }
    }

    @Subscribe(priority = 100)
    public void onGameTick(GameTick event) {
        int tick = client.getTickCount();
        diagnosticsLog.setTick(tick);

        if (!groundItemsThisTick.isEmpty()) {
            diagnosticsLog.write("GROUND", String.join(", ", groundItemsThisTick)
                    + (groundItemsSkippedThisTick > 0 ? " (+" + groundItemsSkippedThisTick + " more)" : ""));
            groundItemsThisTick.clear();
            groundItemsSkippedThisTick = 0;
        }

        if (loggedInTick >= 0 && nextLoginSnapshot < LOGIN_SNAPSHOT_TICKS.length
                && tick >= loggedInTick + LOGIN_SNAPSHOT_TICKS[nextLoginSnapshot]) {
            writeSnapshot("login+" + LOGIN_SNAPSHOT_TICKS[nextLoginSnapshot]);
            nextLoginSnapshot++;
        }

        writeRegionIfChanged();
        writeKillsWithoutFeed(tick);
    }

    /** A kill of ours with no loot script in the ticks after it. */
    private void writeKillsWithoutFeed(int tick) {
        for (java.util.Iterator<Object[]> it = pendingDeaths.iterator(); it.hasNext(); ) {
            Object[] death = it.next();
            int deathTick = (Integer) death[0];
            if (lastFeedScriptTick >= deathTick) {
                it.remove();
            } else if (tick > deathTick + KILL_FEED_WAIT_TICKS) {
                diagnosticsLog.write("LOOTGAP", "kill-without-feed " + death[1] + " (no loot script within "
                        + KILL_FEED_WAIT_TICKS + " ticks; either it dropped nothing or the feed missed it)");
                diagnosticsLog.count("lootgap.kill_without_feed");
                it.remove();
            }
        }
    }

    private void writeRegionIfChanged() {
        Player player = client.getLocalPlayer();
        if (player == null) {
            return;
        }

        WorldPoint location = player.getWorldLocation();
        int region = location.getRegionID();
        boolean instanced = client.isInInstancedRegion();
        if (region == lastRegion && instanced == lastInstanced) {
            return;
        }

        lastRegion = region;
        lastInstanced = instanced;
        diagnosticsLog.write("REGION", region + " instanced=" + instanced
                + " at=" + location.getX() + "," + location.getY() + "," + location.getPlane());
    }

    /** The account, world and every collection log / loot tracker var that is set. */
    private void writeSnapshot(String reason) {
        diagnosticsLog.write("SNAPSHOT", reason + " world=" + client.getWorld()
                + " world_types=" + client.getWorldType()
                + " account_type=" + client.getVarbitValue(VarbitID.IRONMAN)
                + " valid_player_state=" + PlayerState.isValidPlayerState(client)
                + " loottracker_disabled=" + client.getVarbitValue(VarbitID.OPTION_LOOTTRACKER_DISABLED)
                + " loottracker_ignore_consumed=" + client.getVarbitValue(VarbitID.OPTION_LOOTTRACKER_IGNORE_CONSUMED_DROPS)
                + " clog_new_item_option=" + client.getVarbitValue(VarbitID.OPTION_COLLECTION_NEW_ITEM)
                + " (bit0=chat bit1=popup)"
                + " poh_host_book_open=" + client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN)
                + " " + clogCounts());

        writeSetVars(reason, "varp", GameValNames.varps(), false);
        writeSetVars(reason, "varbit", GameValNames.varbits(), true);

        Manifest manifest = manifestService.getManifest();
        diagnosticsLog.write("CONFIG", reason + " autosync=" + config.autosyncProfile()
                + " track_valuable_drops=" + config.trackValuableDrops()
                + " clog_sync_button=" + config.clogSyncButtonMode()
                + " shadow_mode=" + ShadowMode.ACTIVE
                + " bundled_log_items=" + ClogItems.ids().size()
                + (manifest == null ? " manifest=not loaded"
                : " manifest_version=" + manifest.getVersion()
                + " valuable_drop_threshold=" + manifest.getValuableDropThreshold()
                + " special_valuable_drops=" + manifest.getSpecialValuableDrops().size()
                + " manifest_log_item_ids=" + manifest.getCollectionLogItemIds().size()
                + " deltas_enabled=" + manifest.isItemQuantityDeltasEnabled()
                + " new_item_varps_enabled=" + manifest.isNewItemVarpsEnabled()));
    }

    private void writeSetVars(String reason, String kind, Map<Integer, String> names, boolean varbits) {
        StringBuilder builder = new StringBuilder();
        int inLine = 0;
        int total = 0;

        for (Map.Entry<Integer, String> entry : new TreeMap<>(names).entrySet()) {
            if (!isWatched(entry.getValue())) {
                continue;
            }

            int value;
            try {
                value = varbits ? client.getVarbitValue(entry.getKey()) : client.getVarpValue(entry.getKey());
            } catch (Exception e) {
                continue;
            }
            if (value == 0) {
                continue;
            }

            builder.append(' ').append(entry.getValue()).append('=').append(describeVarValue(entry.getValue(), value));
            total++;
            if (++inLine == 12) {
                diagnosticsLog.write("SNAPSHOT", reason + " " + kind + "s:" + builder);
                builder.setLength(0);
                inLine = 0;
            }
        }

        if (inLine > 0) {
            diagnosticsLog.write("SNAPSHOT", reason + " " + kind + "s:" + builder);
        }
        diagnosticsLog.write("SNAPSHOT", reason + " " + kind + "s set (non-zero)=" + total);
    }

    // ----------------------------------------------------------------- vars

    private static boolean isWatched(String name) {
        return name.startsWith("COLLECTION") || name.startsWith("OPTION_COLLECTION") || name.contains("LOOTTRACKER");
    }

    private String describeVarValue(String name, int value) {
        if (name.contains("LAST_ITEM") && !name.endsWith("_DATE") && value > 0) {
            return value + "(" + itemName(value) + ")";
        }
        return String.valueOf(value);
    }

    @Subscribe
    public void onVarbitChanged(VarbitChanged event) {
        boolean isVarbit = event.getVarbitId() != -1;
        int id = isVarbit ? event.getVarbitId() : event.getVarpId();
        int value = event.getValue();
        String name = isVarbit ? GameValNames.varbit(id) : GameValNames.varp(id);

        long key = isVarbit ? (1L << 32) | id : id;
        Integer previous = lastVarValues.put(key, value);

        String text = (isVarbit ? "varbit " : "varp ") + id + " " + name + " "
                + (previous != null ? describeVarValue(name, previous) : "?") + " -> " + describeVarValue(name, value);

        if (isWatched(name)) {
            diagnosticsLog.write("VAR", text);
            diagnosticsLog.count("var.watched_changes");
            return;
        }

        int tick = client.getTickCount();
        if (tick <= varWindowUntilTick) {
            int writes = varWindowWrites.merge(key, 1, Integer::sum);
            if (writes < VAR_WINDOW_MUTE_AFTER) {
                writeVarWindowLine(text);
            } else if (writes == VAR_WINDOW_MUTE_AFTER) {
                writeVarWindowLine(text + "  (changes constantly, not written again this session)");
            }
            return;
        }

        recentVarChanges.addLast(new String[]{String.valueOf(tick), text});
        if (recentVarChanges.size() > VAR_BUFFER_SIZE) {
            recentVarChanges.removeFirst();
        }
    }

    private void writeVarWindowLine(String text) {
        if (varWindowLines == VAR_WINDOW_MAX_LINES) {
            diagnosticsLog.write("VARWIN", "(line limit reached, rest of this window dropped)");
        }
        if (varWindowLines++ < VAR_WINDOW_MAX_LINES) {
            diagnosticsLog.write("VARWIN", text);
        }
    }

    // -------------------------------------------------------------- scripts

    @Subscribe
    public void onScriptPreFired(ScriptPreFired event) {
        int scriptId = event.getScriptId();
        if (scriptId == SCRIPT_COLLECTION_TRANSMIT) {
            // Written in bulk by CollectionLogWidgetSubscriber
            return;
        }

        String name = SCRIPTS.get(scriptId);
        if (name == null) {
            return;
        }

        ScriptEvent scriptEvent = event.getScriptEvent();
        Object[] arguments = scriptEvent != null ? scriptEvent.getArguments() : null;

        StringBuilder builder = new StringBuilder();
        builder.append(scriptId).append(' ').append(name).append(" args=[");
        if (arguments != null) {
            // arguments[0] is the script id itself
            for (int i = 1; i < arguments.length; i++) {
                if (i > 1) {
                    builder.append(", ");
                }
                Object argument = arguments[i];
                builder.append(argument instanceof String ? "\"" + argument + "\"" : String.valueOf(argument));
            }
        } else {
            builder.append("none");
        }
        builder.append(']');

        if (name.startsWith("loottracker_")) {
            lastFeedScriptTick = client.getTickCount();
            builder.append(describeLootScript(scriptId, arguments));
            diagnosticsLog.write("LTSCRIPT", builder.toString());
            diagnosticsLog.count("script." + name);
            openVarWindow("loot-script");
            return;
        }

        // The popup animation runs these every frame; one line per popup is enough
        if (scriptId == 3343) {
            notificationTextWritten = false;
        } else if (scriptId == 3346) {
            diagnosticsLog.count("script." + name);
            return;
        } else if (scriptId == SCRIPT_NOTIFICATION_DELAY) {
            diagnosticsLog.count("script." + name);
            if (notificationTextWritten) {
                return;
            }
            notificationTextWritten = true;
        }

        if (scriptId == SCRIPT_NOTIFICATION_DELAY) {
            builder.append(" title=\"").append(Utils.sanitize(client.getVarcStrValue(VarClientID.NOTIFICATION_TITLE)))
                    .append("\" main=\"").append(Utils.sanitize(client.getVarcStrValue(VarClientID.NOTIFICATION_MAIN)))
                    .append('"');
        }

        diagnosticsLog.write(name.startsWith("notification_") ? "NOTIFY" : "CLOGSCRIPT", builder.toString());
        diagnosticsLog.count("script." + name);
    }

    /** Names the source and item of a loot tracker script call. */
    private String describeLootScript(int scriptId, Object[] arguments) {
        if (arguments == null || arguments.length < 2 || !(arguments[1] instanceof Integer)) {
            return "";
        }

        StringBuilder builder = new StringBuilder();
        int sourceId = (int) arguments[1];
        try {
            switch (scriptId) {
                case 7191:
                case 7192:
                    builder.append(" source=npc \"").append(client.getNpcDefinition(sourceId).getName()).append('"');
                    break;
                case 7193:
                case 7194:
                    builder.append(" source=loc \"").append(client.getObjectDefinition(sourceId).getName()).append('"');
                    break;
                case 7195:
                case 7196:
                    builder.append(" source=obj \"").append(itemName(sourceId)).append('"');
                    break;
                case 7197:
                case 7198:
                    builder.append(" source=custom \"")
                            .append(client.getEnum(EVENT_SOURCE_NAME_ENUM).getStringValue(sourceId)).append('"');
                    break;
                default:
                    break;
            }
        } catch (Exception e) {
            builder.append(" source=unresolved");
        }

        boolean isDrop = scriptId == 7192 || scriptId == 7194 || scriptId == 7196 || scriptId == 7198;
        if (isDrop && arguments.length >= 5 && arguments[3] instanceof Integer) {
            int itemId = (int) arguments[3];
            builder.append(" event=").append(arguments[2])
                    .append(" item=\"").append(itemName(itemId)).append("\" qty=").append(arguments[4]);
            try {
                int unnoted = itemManager.canonicalize(itemId);
                if (unnoted != itemId) {
                    builder.append(" canonical=").append(unnoted);
                }
            } catch (Exception e) {
                // name alone is enough
            }
        }
        return builder.toString();
    }

    @Subscribe
    public void onScriptPostFired(ScriptPostFired event) {
        int scriptId = event.getScriptId();
        if (scriptId != SCRIPT_COLLECTION_DRAW_LIST && scriptId != SCRIPT_COLLECTION_DRAW) {
            return;
        }

        // What the page header shows: the three count lines and the two personal
        // best lines are page-scoped varps the server sets as a page is drawn
        diagnosticsLog.write("CLOGPAGE", "after script " + scriptId
                + " header=\"" + collectionLogHeader() + "\""
                + " counts=[" + client.getVarpValue(VarPlayerID.COLLECTION_CATEGORY_COUNT)
                + ", " + client.getVarpValue(VarPlayerID.COLLECTION_CATEGORY_COUNT2)
                + ", " + client.getVarpValue(VarPlayerID.COLLECTION_CATEGORY_COUNT3) + "]"
                + " pb=[" + client.getVarpValue(VarPlayerID.COLLECTION_PERSONAL_BEST_TRANSMIT)
                + ", " + client.getVarpValue(VarPlayerID.COLLECTION_PERSONAL_BEST_TRANSMIT_2) + "]"
                + " poh_host_book_open=" + client.getVarbitValue(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN)
                + " " + clogCounts());
    }

    private String collectionLogHeader() {
        try {
            Widget header = client.getWidget(InterfaceID.Collection.HEADER_TEXT);
            if (header == null) {
                return "";
            }

            StringBuilder builder = new StringBuilder(Utils.sanitize(header.getText()));
            Widget[] children = header.getDynamicChildren();
            if (children != null) {
                for (Widget child : children) {
                    String text = child != null ? Utils.sanitize(child.getText()) : "";
                    if (!text.isEmpty()) {
                        builder.append(builder.length() > 0 ? " | " : "").append(text.replace('\n', ' '));
                    }
                }
            }
            return builder.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    // ------------------------------------------------- RuneLite loot events
    // Written next to our own LOOT lines so the log shows which producer saw
    // what, and what the loot tracker plugin would have reported.

    @Subscribe(priority = 100)
    public void onServerNpcLoot(ServerNpcLoot event) {
        // The list is reused by RuneLite after the event returns, so it is read here
        diagnosticsLog.write("RL-SERVER", "ServerNpcLoot npc=" + event.getComposition().getId()
                + " \"" + event.getComposition().getName() + "\" lvl=" + event.getComposition().getCombatLevel()
                + " items: " + describeItems(event.getItems()));
        diagnosticsLog.count("rl.server_npc_loot");
    }

    @Subscribe(priority = 100)
    public void onNpcLootReceived(NpcLootReceived event) {
        NPC npc = event.getNpc();
        diagnosticsLog.write("RL-GROUND", "NpcLootReceived (ground tiles) npc=" + npc.getId()
                + " \"" + npc.getName() + "\" index=" + npc.getIndex()
                + " items: " + describeItems(event.getItems()));
        diagnosticsLog.count("rl.npc_loot_received");
    }

    @Subscribe(priority = 100)
    public void onPlayerLootReceived(PlayerLootReceived event) {
        diagnosticsLog.write("RL-PLAYER", "PlayerLootReceived items: " + describeItems(event.getItems()));
        diagnosticsLog.count("rl.player_loot_received");
    }

    @Subscribe(priority = 100)
    public void onLootReceived(LootReceived event) {
        diagnosticsLog.write("RL-LOOT", "LootReceived type=" + event.getType()
                + " name=\"" + event.getName() + "\" lvl=" + event.getCombatLevel()
                + " amount=" + event.getAmount() + " metadata=" + event.getMetadata()
                + " items: " + describeItems(event.getItems()));
        diagnosticsLog.count("rl.loot_received." + event.getType());

        // RuneLite reports npc loot from the feed itself, so only the other
        // types can be something the feed never mentioned
        if (client.getTickCount() - lastFeedScriptTick > 2) {
            int logItems = 0;
            for (ItemStack item : event.getItems()) {
                if (ClogItems.isLogItem(item.getId())) {
                    logItems++;
                }
            }
            diagnosticsLog.write("LOOTGAP", "runelite-only type=" + event.getType() + " name=\"" + event.getName()
                    + "\" log_items=" + logItems + " (no loot script in the last 2 ticks) items: "
                    + describeItems(event.getItems()));
            diagnosticsLog.count("lootgap.runelite_only." + event.getType());
        }
    }

    // ------------------------------------------------- interfaces and items

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event) {
        String name = GameValNames.interfaceGroup(event.getGroupId());
        diagnosticsLog.write("IFACE", "open " + event.getGroupId() + " " + name);
        if (name.contains("REWARD") || name.contains("CHEST") || name.contains("LOOT")) {
            openVarWindow("reward-interface");
        }
    }

    @Subscribe
    public void onWidgetClosed(WidgetClosed event) {
        diagnosticsLog.write("IFACE", "close " + event.getGroupId() + " "
                + GameValNames.interfaceGroup(event.getGroupId()) + " unload=" + event.isUnload());
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event) {
        int containerId = event.getContainerId();
        ItemContainer container = event.getItemContainer();
        if (container == null) {
            return;
        }

        Map<Integer, Long> current = new TreeMap<>();
        for (Item item : container.getItems()) {
            if (item.getId() > -1 && item.getQuantity() > 0) {
                current.merge(item.getId(), (long) item.getQuantity(), Long::sum);
            }
        }

        Map<Integer, Long> previous = containerSnapshots.put(containerId, current);
        String label = containerId + " " + GameValNames.inventory(containerId);

        // The collection log page: the whole page is the interesting part
        if (containerId == InventoryID.COLLECTION_TRANSMIT) {
            diagnosticsLog.write("CLOGINV", "page items (" + current.size() + " obtained): "
                    + describeContents(current));
            return;
        }

        if (previous == null) {
            if (containerId == InventoryID.BANK) {
                diagnosticsLog.write("CONTAINER", label + " first seen, " + current.size() + " item ids");
            } else {
                diagnosticsLog.write("CONTAINER", label + " first seen: " + describeContents(current));
            }
            return;
        }

        if (containerId == InventoryID.INV) {
            for (Map.Entry<Integer, Long> entry : current.entrySet()) {
                long gained = entry.getValue() - previous.getOrDefault(entry.getKey(), 0L);
                if (gained > 0 && ClogItems.isLogItem(entry.getKey())) {
                    inventoryGains.merge(entry.getKey(), (int) Math.min(gained, Integer.MAX_VALUE), Integer::sum);
                }
            }
        }

        // Reward chests and the like: the whole content each time, since the
        // same loot twice in a row would otherwise leave no line
        if (containerId != InventoryID.INV && containerId != InventoryID.WORN && containerId != InventoryID.BANK) {
            diagnosticsLog.write("CONTAINER", label + " now: " + describeContents(current));
            return;
        }

        String diff = describeDiff(previous, current);
        if (diff.isEmpty()) {
            return;
        }

        String category = containerId == InventoryID.INV ? "INV"
                : containerId == InventoryID.WORN ? "WORN" : "CONTAINER";
        diagnosticsLog.write(category, (category.equals("CONTAINER") ? label + " " : "") + diff);
    }

    private String describeContents(Map<Integer, Long> contents) {
        StringBuilder builder = new StringBuilder();
        int written = 0;
        for (Map.Entry<Integer, Long> entry : contents.entrySet()) {
            if (written == CONTAINER_ITEMS_PER_LINE) {
                builder.append(", (+").append(contents.size() - written).append(" more)");
                break;
            }
            if (written++ > 0) {
                builder.append(", ");
            }
            builder.append(entry.getKey()).append(' ').append(itemName(entry.getKey()))
                    .append(" x").append(entry.getValue()).append(logMark(entry.getKey()));
        }
        return builder.length() > 0 ? builder.toString() : "(empty)";
    }

    private String describeDiff(Map<Integer, Long> previous, Map<Integer, Long> current) {
        Set<Integer> ids = new TreeSet<>(previous.keySet());
        ids.addAll(current.keySet());

        StringBuilder builder = new StringBuilder();
        int written = 0;
        for (Integer id : ids) {
            long change = current.getOrDefault(id, 0L) - previous.getOrDefault(id, 0L);
            if (change == 0) {
                continue;
            }
            if (written == CONTAINER_ITEMS_PER_LINE) {
                builder.append(", (more changes not shown)");
                break;
            }
            if (written++ > 0) {
                builder.append(", ");
            }
            builder.append(change > 0 ? "+" : "").append(change).append(' ')
                    .append(id).append(' ').append(itemName(id)).append(logMark(id));
        }
        return builder.toString();
    }

    @Subscribe
    public void onItemSpawned(ItemSpawned event) {
        Player player = client.getLocalPlayer();
        if (player == null) {
            return;
        }

        TileItem item = event.getItem();
        WorldPoint tile = event.getTile().getWorldLocation();
        int distance = tile.distanceTo2D(player.getWorldLocation());

        // Items that are ours wherever they land, and anything right next to us
        if (item.getOwnership() != TileItem.OWNERSHIP_SELF && distance > 1) {
            return;
        }

        if (groundItemsThisTick.size() >= GROUND_ITEMS_PER_TICK) {
            groundItemsSkippedThisTick++;
            return;
        }

        groundItemsThisTick.add("+" + item.getId() + " " + itemName(item.getId()) + " x" + item.getQuantity()
                + " own=" + ownership(item.getOwnership()) + " dist=" + distance);
    }

    private static String ownership(int ownership) {
        switch (ownership) {
            case TileItem.OWNERSHIP_SELF:
                return "self";
            case TileItem.OWNERSHIP_OTHER:
                return "other";
            case TileItem.OWNERSHIP_GROUP:
                return "group";
            default:
                return "none";
        }
    }

    // --------------------------------------------------- chat, clicks, kills

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        ChatMessageType type = event.getType();
        if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM
                && type != ChatMessageType.MESBOX && type != ChatMessageType.ENGINE) {
            return;
        }

        diagnosticsLog.write("CHAT", type + " \"" + Utils.sanitize(event.getMessage()).replace('\n', ' ') + "\"");
    }

    @Subscribe
    public void onMenuOptionClicked(MenuOptionClicked event) {
        MenuAction action = event.getMenuAction();
        if (action == MenuAction.WALK || action == MenuAction.CANCEL) {
            return;
        }

        diagnosticsLog.write("CLICK", "\"" + event.getMenuOption() + "\" \""
                + Utils.sanitize(event.getMenuTarget()) + "\" action=" + action
                + " id=" + event.getId() + " p0=" + event.getParam0() + " p1=" + event.getParam1()
                + (event.isItemOp() ? " item=" + event.getItemId() + " op=" + event.getItemOp() : ""));
    }

    @Subscribe
    public void onActorDeath(ActorDeath event) {
        Actor actor = event.getActor();
        Player player = client.getLocalPlayer();
        if (!(actor instanceof NPC) || player == null) {
            return;
        }

        // Only npcs we were fighting: a kill without a loot line right after it
        // is a kill the loot feed did not cover
        if (actor.getInteracting() != player && player.getInteracting() != actor) {
            return;
        }

        NPC npc = (NPC) actor;
        diagnosticsLog.write("NPCDEATH", npc.getId() + " \"" + npc.getName() + "\" index=" + npc.getIndex()
                + " lvl=" + npc.getCombatLevel());
        diagnosticsLog.count("npc_deaths");
        pendingDeaths.add(new Object[]{client.getTickCount(), npc.getId() + " \"" + npc.getName() + "\""});
        openVarWindow("npc-death");
    }

    // ------------------------------------------------------- reconciliation

    /**
     * Whether the notification path and the last-obtained varps agreed on which
     * items were new this session. Anything on one side only is a miss by the
     * other signal.
     */
    private void writeReconciliation(String reason) {
        if (notificationItemIds.isEmpty() && lastItemVarpItemIds.isEmpty() && unresolvedNotificationNames.isEmpty()) {
            return;
        }

        Set<Integer> notificationOnly = new TreeSet<>(notificationItemIds);
        notificationOnly.removeAll(lastItemVarpItemIds);
        Set<Integer> varpOnly = new TreeSet<>(lastItemVarpItemIds);
        varpOnly.removeAll(notificationItemIds);

        diagnosticsLog.write("RECON", "(" + reason + ") new clog items: notification=" + notificationItemIds.size()
                + " last_item_varp=" + lastItemVarpItemIds.size()
                + " notification_only=" + named(notificationOnly)
                + " varp_only=" + named(varpOnly)
                + " unresolved_notification_names=" + unresolvedNotificationNames);

        notificationItemIds.clear();
        lastItemVarpItemIds.clear();
        unresolvedNotificationNames.clear();
    }

    private String named(Set<Integer> itemIds) {
        List<String> names = new ArrayList<>();
        for (Integer itemId : itemIds) {
            names.add(itemId + " " + itemName(itemId));
        }
        return names.toString();
    }
}
