package com.runeprofile.autosync;

import com.google.common.collect.ImmutableSet;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.diagnostics.DiagnosticsProbe;
import com.runeprofile.diagnostics.ShadowMode;
import com.runeprofile.utils.ItemSearcher;
import com.runeprofile.utils.PlayerState;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Singleton
public class CollectionNotificationSubscriber {
    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private ItemSearcher itemSearcher;

    @Inject
    private DiagnosticsProbe diagnosticsProbe;

    private static final Pattern NEW_ITEM_REGEX = Pattern.compile("New item added to your collection log: (?<itemName>(.*))");
    private static final int POPUP_PREFIX_LENGTH = "New item:".length();

    private final AtomicBoolean popupStarted = new AtomicBoolean(false);

    // Items that can't be synced via collection log notifications because of non-unique names
    private final static Set<String> IGNORED_ITEMS = ImmutableSet.of(
            "Chompy bird hat",
            "Decorative sword",
            "Decorative armour",
            "Decorative helm",
            "Decorative shield",
            "Castlewars hood",
            "Castlewars cloak",
            "Rum",
            "Ancient page",
            "Graceful hood",
            "Graceful cape",
            "Graceful top",
            "Graceful legs",
            "Graceful gloves",
            "Graceful boots",
            "Mysterious page",
            "Decorative boots",
            "Decorative full helm",
            "Medallion fragment"
    );

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private boolean isEnabled() {
        return config.autosyncProfile() && PlayerState.isValidPlayerState(client);
    }

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        popupStarted.set(false);
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged gameStateChanged) {
        GameState gameState = gameStateChanged.getGameState();
        if (gameState != GameState.HOPPING && gameState != GameState.LOGGED_IN) {
            reset();
        }
    }

    // Code from: DinkPlugin
    // Repository: https://github.com/pajlads/DinkPlugin
    // License: BSD 2-Clause License
    @Subscribe
    public void onChatMessage(ChatMessage chatMessage) {
        // No check on OPTION_COLLECTION_NEW_ITEM: it is a bitfield holding both
        // notification styles, so testing it for 1 silently ignored the message
        // whenever the player had both enabled. The server only sends this
        // message when the setting is on, which makes receiving it the proof.
        if (chatMessage.getType() != ChatMessageType.GAMEMESSAGE) {
            return;
        }

        if (ShadowMode.ACTIVE) {
            // As released: the chat line only counts when chat is the one
            // notification style switched on
            int option = client.getVarbitValue(VarbitID.OPTION_COLLECTION_NEW_ITEM);
            if (option != 1) {
                Matcher ignored = NEW_ITEM_REGEX.matcher(chatMessage.getMessage());
                if (ignored.find()) {
                    String name = ignored.group("itemName");
                    String stripped = net.runelite.client.util.Text.removeTags(name);
                    diagnosticsProbe.noteNotificationItem("chat", name, itemSearcher.findItemId(name),
                            "not-stored-as-released(option=" + option + ") stripped=\"" + stripped
                                    + "\" id_if_stripped=" + itemSearcher.findItemId(stripped)
                                    + " ambiguous_name=" + IGNORED_ITEMS.contains(stripped));
                }
                return;
            }
        }

        if (!isEnabled()) {
            return;
        }

        Matcher matcher = NEW_ITEM_REGEX.matcher(chatMessage.getMessage());
        if (matcher.find()) {
            String itemName = matcher.group("itemName");
            handleAutosync(itemName, "chat");
            log.debug("Chat message found for new item: {}", itemName);
        }
    }

    // Code from: DinkPlugin
    // Repository: https://github.com/pajlads/DinkPlugin
    // License: BSD 2-Clause License
    @Subscribe
    public void onScriptPreFired(ScriptPreFired event) {
        final int scriptId = event.getScriptId();
        if (scriptId == ScriptID.NOTIFICATION_START) {
            popupStarted.set(true);
        } else if (scriptId == ScriptID.NOTIFICATION_DELAY) {
            String topText = client.getVarcStrValue(VarClientID.NOTIFICATION_TITLE);
            if (popupStarted.getAndSet(false) && "Collection log".equalsIgnoreCase(topText) && isEnabled()) {
                String bottomText = Utils.sanitize(client.getVarcStrValue(VarClientID.NOTIFICATION_MAIN));
                String itemName = bottomText.substring(POPUP_PREFIX_LENGTH).trim();
                handleAutosync(itemName, "popup");
                log.debug("Script fired for new item: {}", itemName);
            }
        }
    }

    private void handleAutosync(String itemName, String via) {
        if (IGNORED_ITEMS.contains(itemName)) {
            log.debug("Ignoring collection log item with non-unique name: {}", itemName);
            diagnosticsProbe.noteNotificationItem(via, itemName, null, "ignored-ambiguous-name");
            return;
        }

        Integer itemId = itemSearcher.findItemId(itemName);
        if (itemId == null) {
            log.debug("Failed to find item ID for: {}", itemName);
            String stripped = net.runelite.client.util.Text.removeTags(itemName);
            diagnosticsProbe.noteNotificationItem(via, itemName, null, "name-not-found stripped=\"" + stripped
                    + "\" id_if_stripped=" + itemSearcher.findItemId(stripped)
                    + " ambiguous_name=" + IGNORED_ITEMS.contains(stripped));
            return;
        }
        diagnosticsProbe.noteNotificationItem(via, itemName, itemId, "stored");
        if (ShadowMode.ACTIVE) {
            playerDataService.storeItem(itemId, 1);
        } else {
            playerDataService.storeNewItem(itemId);
        }
        autoSyncScheduler.startRapidSync("collection-notification");
    }
}
