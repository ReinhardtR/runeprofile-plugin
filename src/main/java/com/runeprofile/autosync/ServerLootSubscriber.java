package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.GameState;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.ScriptEvent;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.List;

/**
 * Republishes the game's own server-side loot feed as {@link ServerLootReceived}.
 * <p>
 * The server calls one of four client scripts per looted item, each with the
 * same argument layout: {@code [1]} source, {@code [2]} event id, {@code [3]}
 * item id, {@code [4]} quantity. Items sharing an event id belong to one loot
 * event, so they are grouped and flushed when the event id changes or the tick
 * ends — mirroring how RuneLite's own LootManager handles script 7192.
 * <p>
 * The feed is only sent when the in-game "Loot Tracker - Track loot" setting is
 * on, which is why {@link #warnIfFeedDisabled()} exists.
 */
@Slf4j
@Singleton
public class ServerLootSubscriber {
    private static final int SCRIPT_LOOT_FROM_NPC = 7192;
    private static final int SCRIPT_LOOT_FROM_OBJECT = 7194;
    private static final int SCRIPT_LOOT_FROM_ITEM = 7196;
    private static final int SCRIPT_LOOT_FROM_EVENT = 7198;

    // args[0] is the script id itself, so a loot call always has five entries
    private static final int LOOT_ARGUMENT_COUNT = 5;

    // enum mapping the event source id used by script 7198 to a display name
    private static final int EVENT_SOURCE_NAME_ENUM = 4976;

    // varbits are not populated the instant the game state flips to logged in
    private static final int FEED_CHECK_DELAY_TICKS = 5;

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ItemManager itemManager;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    private ServerLootReceived.SourceType pendingSourceType;
    private int pendingSourceId = -1;
    private int pendingEventId = -1;
    private final List<ItemStack> pendingItems = new ArrayList<>();

    private int loggedInTick = -1;
    private boolean checkedFeed = false;
    private boolean lootKeyChestOpen = false;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        clearPending();
        loggedInTick = -1;
        checkedFeed = false;
        lootKeyChestOpen = false;
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged gameStateChanged) {
        GameState gameState = gameStateChanged.getGameState();
        if (gameState == GameState.LOGGED_IN) {
            loggedInTick = client.getTickCount();
            return;
        }
        if (gameState != GameState.HOPPING) {
            reset();
        }
    }

    /**
     * Wilderness loot keys hand over whatever the player you killed was carrying.
     * The collection log does not credit any of it and none of it is your own
     * drop, so nothing reported while that chest is open is tracked at all.
     */
    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event) {
        if (event.getGroupId() == InterfaceID.WILDY_LOOT_CHEST) {
            lootKeyChestOpen = true;
            clearPending();
            diagnosticsLog.write("LOOT", "ignoring loot key chest contents");
            diagnosticsLog.count("loot.ignored_loot_key_chest");
        }
    }

    @Subscribe
    public void onWidgetClosed(WidgetClosed event) {
        if (event.getGroupId() == InterfaceID.WILDY_LOOT_CHEST) {
            lootKeyChestOpen = false;
        }
    }

    @Subscribe
    public void onScriptPreFired(ScriptPreFired preFired) {
        if (lootKeyChestOpen) {
            return;
        }

        ServerLootReceived.SourceType sourceType = sourceTypeFor(preFired.getScriptId());
        if (sourceType == null) {
            return;
        }

        ScriptEvent scriptEvent = preFired.getScriptEvent();
        if (scriptEvent == null) {
            return;
        }

        Object[] arguments = scriptEvent.getArguments();
        if (arguments == null || arguments.length < LOOT_ARGUMENT_COUNT) {
            return;
        }

        if (!(arguments[1] instanceof Integer) || !(arguments[2] instanceof Integer)
                || !(arguments[3] instanceof Integer) || !(arguments[4] instanceof Integer)) {
            return;
        }

        int sourceId = (int) arguments[1];
        int eventId = (int) arguments[2];
        int itemId = (int) arguments[3];
        int quantity = (int) arguments[4];

        if (quantity <= 0) {
            return;
        }

        // A new event id means the previous loot event is complete
        if (!pendingItems.isEmpty() && eventId != pendingEventId) {
            flush();
        }

        pendingSourceType = sourceType;
        pendingSourceId = sourceId;
        pendingEventId = eventId;
        pendingItems.add(new ItemStack(itemId, quantity));
    }

    @Subscribe
    public void onGameTick(GameTick gameTick) {
        flush();
        warnIfFeedDisabled();
    }

    private void flush() {
        if (pendingItems.isEmpty()) {
            return;
        }

        ServerLootReceived event = new ServerLootReceived(
                pendingSourceType, pendingSourceId, new ArrayList<>(pendingItems));
        clearPending();

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("LOOT", describe(event));
            diagnosticsLog.count("loot." + event.getSourceType().name().toLowerCase());
        }

        eventBus.post(event);
    }

    private void clearPending() {
        pendingItems.clear();
        pendingSourceType = null;
        pendingSourceId = -1;
        pendingEventId = -1;
    }

    /**
     * Tells the player once per session when the in-game loot tracker setting is
     * off, because both valuable drops and collection log quantities go silent
     * without it. The toggle is only reachable from the official client or
     * mobile.
     */
    private void warnIfFeedDisabled() {
        if (checkedFeed || loggedInTick < 0 || client.getTickCount() < loggedInTick + FEED_CHECK_DELAY_TICKS) {
            return;
        }

        checkedFeed = true;

        if (client.getVarbitValue(VarbitID.OPTION_LOOTTRACKER_DISABLED) != 1) {
            return;
        }

        if (!config.autosyncProfile() && !config.trackValuableDrops()) {
            return;
        }

        diagnosticsLog.write("WARN", "in-game loot tracker is disabled, no loot will be tracked");
        client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile",
                "RuneProfile can't track drops while the in-game setting 'Loot Tracker - Track loot' is off. "
                        + "It can be enabled in the official client or on mobile.", "RuneProfile");
    }

    private @Nullable ServerLootReceived.SourceType sourceTypeFor(int scriptId) {
        switch (scriptId) {
            case SCRIPT_LOOT_FROM_NPC:
                return ServerLootReceived.SourceType.NPC;
            case SCRIPT_LOOT_FROM_OBJECT:
                return ServerLootReceived.SourceType.OBJECT;
            case SCRIPT_LOOT_FROM_ITEM:
                return ServerLootReceived.SourceType.ITEM;
            case SCRIPT_LOOT_FROM_EVENT:
                return ServerLootReceived.SourceType.EVENT;
            default:
                return null;
        }
    }

    /**
     * Builds the diagnostics line for a loot event. Only called while the log is
     * enabled — resolving names costs a definition lookup per event.
     */
    private String describe(ServerLootReceived event) {
        StringBuilder builder = new StringBuilder();
        builder.append(event.getSourceType().name().toLowerCase())
                .append(" \"").append(resolveSourceName(event.getSourceType(), event.getSourceId())).append('"');

        for (ItemStack item : event.getItems()) {
            builder.append("  ").append(item.getId())
                    .append(' ').append(itemName(item.getId()))
                    .append(" x").append(item.getQuantity());
        }

        return builder.toString();
    }

    private String resolveSourceName(ServerLootReceived.SourceType sourceType, int sourceId) {
        try {
            switch (sourceType) {
                case NPC: {
                    NPCComposition composition = client.getNpcDefinition(sourceId);
                    return composition != null ? composition.getName() : String.valueOf(sourceId);
                }
                case OBJECT: {
                    ObjectComposition composition = client.getObjectDefinition(sourceId);
                    return composition != null ? composition.getName() : String.valueOf(sourceId);
                }
                case ITEM:
                    return itemName(sourceId);
                case EVENT: {
                    EnumComposition sourceNames = client.getEnum(EVENT_SOURCE_NAME_ENUM);
                    String name = sourceNames != null ? sourceNames.getStringValue(sourceId) : null;
                    return name != null && !name.isEmpty() ? name : String.valueOf(sourceId);
                }
                default:
                    return String.valueOf(sourceId);
            }
        } catch (Exception e) {
            return String.valueOf(sourceId);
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
