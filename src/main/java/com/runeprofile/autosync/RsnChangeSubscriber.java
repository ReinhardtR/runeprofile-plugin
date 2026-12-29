package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.events.ProfileUpdated;
import com.runeprofile.utils.AccountHash;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;

/**
 * Syncs soon after the player got another name, found by comparing it with the
 * name in the account's last successful sync.
 * <p>
 * RuneLite's NameableNameChanged is no use here: it is about friends, ignored
 * players and chat members, never the player, and comes in bulk. This only looks
 * at the local player, and starts at most a few syncs per login or world hop.
 */
@Slf4j
@Singleton
public class RsnChangeSubscriber {
    private static final String SYNCED_NAME_KEY = "syncedName";
    // Changing names twice in a row is common; more than this is something else
    private static final int MAX_SYNCS = 3;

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
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    private String comparedName;
    private int syncsStarted;

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
        reset();
    }

    private void reset() {
        comparedName = null;
        syncsStarted = 0;
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (!LoginLoading.isInGame(event.getGameState())) {
            reset();
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        Player player = client.getLocalPlayer();
        String name = player == null ? null : player.getName();
        if (name == null || syncsStarted >= MAX_SYNCS || name.equals(comparedName)
                || !config.autosyncProfile() || !PlayerState.isValidPlayerState(client)) {
            return;
        }
        comparedName = name;

        String syncedName = loadSyncedName();
        if (syncedName == null) {
            // Not a change as far as we know: every player's first login with this
            storeSyncedName(name);
            return;
        }
        if (!syncedName.equals(name)) {
            log.debug("Player name changed since the last sync, scheduling rapid sync");
            diagnosticsLog.write("NAME", "changed from " + syncedName + " to " + name);
            syncsStarted++;
            autoSyncScheduler.startRapidSync("rsn-change");
        }
    }

    @Subscribe
    public void onProfileUpdated(ProfileUpdated event) {
        clientThread.invokeLater(() -> {
            // Another account may be playing by now, or this one on a seasonal world
            if (PlayerState.isValidPlayerState(client)
                    && event.getAccountId().equals(AccountHash.getHashed(client))
                    && !event.getUsername().equals(loadSyncedName())) {
                storeSyncedName(event.getUsername());
                // The name may have changed again, even back, while this was on its way
                comparedName = null;
            }
        });
    }

    @Nullable
    String loadSyncedName() {
        return configManager.getRSProfileConfiguration(RuneProfilePlugin.DATA_CONFIG_GROUP, SYNCED_NAME_KEY);
    }

    void storeSyncedName(String name) {
        configManager.setRSProfileConfiguration(RuneProfilePlugin.DATA_CONFIG_GROUP, SYNCED_NAME_KEY, name);
    }
}
