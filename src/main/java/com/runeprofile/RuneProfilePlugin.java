package com.runeprofile;

import com.google.inject.Provides;

import com.runeprofile.autosync.*;
import com.runeprofile.data.AddActivities;
import com.runeprofile.data.CustomizePage;
import com.runeprofile.data.PlayerData;
import com.runeprofile.data.UpdateProfileResult;
import com.runeprofile.data.activities.Activity;
import com.runeprofile.data.activities.ActivityData;
import com.runeprofile.events.ProfileCreated;
import com.runeprofile.events.ProfileUpdated;
import com.runeprofile.pluginmessage.CollectionLogPluginMessage;
import com.runeprofile.events.ProfileDeleted;
import com.runeprofile.ui.*;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import com.runeprofile.utils.RuneProfileApiException;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.util.LinkBrowser;

import javax.inject.Inject;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@PluginDescriptor(
        name = "RuneProfile"
)
public class RuneProfilePlugin extends Plugin {
    public static final String CONFIG_GROUP = "runeprofile";
    // For what the plugin remembers. Not the settings' group: saving there tells
    // everything that follows the settings that they changed, which among others
    // restarts the sync timer
    public static final String DATA_CONFIG_GROUP = CONFIG_GROUP + "-data";

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private EventBus eventBus;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private RuneProfileApiClient runeProfileApiClient;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private ClanSyncService clanSyncService;

    @Inject
    private ProfileCreationService profileCreationService;

    @Inject
    private ManifestService manifestService;

    @Inject
    private CollectionLogWidgetSubscriber collectionLogWidgetSubscriber;

    @Inject
    private LootTrackerFallbackSubscriber lootTrackerFallbackSubscriber;

    @Inject
    private RsnChangeSubscriber rsnChangeSubscriber;

    @Inject
    private ServerLootSubscriber serverLootSubscriber;

    @Inject
    private RewardContainerSubscriber rewardContainerSubscriber;

    @Inject
    private ValuableDropSubscriber valuableDropSubscriber;

    @Inject
    private ClogQuantitySubscriber clogQuantitySubscriber;

    @Inject
    private PetDropSubscriber petDropSubscriber;

    @Inject
    private SkillSubscriber skillSubscriber;

    @Inject
    private QuestCompletedSubscriber questCompletedSubscriber;

    @Inject
    private AchievementDiarySubscriber achievementDiarySubscriber;

    @Inject
    private CombatAchievementSubscriber combatAchievementSubscriber;

    @Inject
    private ConfigMigration configMigration;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    @Inject
    private CollectionLastItemSubscriber collectionLastItemSubscriber;

    @Inject
    private ManualUpdateButtonManager manualUpdateButtonManager;

    @Inject
    private CollectionLogPageMenuOption collectionLogPageMenuOption;

    @Inject
    private PlayerMenuOption playerMenuOption;

    @Inject
    private ChatPlayerMenuOption chatPlayerMenuOption;

    @Inject
    private CollectionLogCommand collectionLogCommand;

    @Inject
    private CommandSuggestionOverlay commandSuggestionOverlay;

    @Inject
    private ModelDumpCommand modelDumpCommand;

    @Inject
    private CollectionLogPluginMessage collectionLogPluginMessage;

    private RuneProfilePanel runeProfilePanel;

    // A profile sync reads and uploads the player's full state, so only one may
    // run at a time no matter which of the sync entry points triggered it.
    private final AtomicBoolean syncInProgress = new AtomicBoolean(false);

    // Set when a sync is requested while one is running, so the data that
    // request would have carried is sent right after instead of waiting for the
    // next scheduled sync.
    private final AtomicBoolean syncRequestedWhileRunning = new AtomicBoolean(false);
    // The event source of a manual sync among those, so the player gets an answer
    private final AtomicReference<String> manualSyncRequestedWhileRunning = new AtomicReference<>();
    // Off once the plugin is turned off, which a sync may outlive
    private volatile boolean running;

    @Provides
    RuneProfileConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(RuneProfileConfig.class);
    }

    @Override
    protected void startUp() {
        running = true;
        configMigration.migrate();

        this.runeProfilePanel = injector.getInstance(RuneProfilePanel.class);
        runeProfilePanel.startUp();

        diagnosticsLog.startUp();
        diagnosticsLog.sessionStart();

        manifestService.startUp();
        playerDataService.startUp();

        autoSyncScheduler.startUp();
        clanSyncService.startUp();
        profileCreationService.startUp();
        serverLootSubscriber.startUp();
        rewardContainerSubscriber.startUp();
        valuableDropSubscriber.startUp();
        clogQuantitySubscriber.startUp();
        petDropSubscriber.startUp();
        collectionLogWidgetSubscriber.startUp();
        lootTrackerFallbackSubscriber.startUp();
        collectionLastItemSubscriber.startUp();
        rsnChangeSubscriber.startUp();
        skillSubscriber.startUp();
        questCompletedSubscriber.startUp();
        achievementDiarySubscriber.startUp();
        combatAchievementSubscriber.startUp();

        manualUpdateButtonManager.startUp();
        collectionLogPageMenuOption.startUp();
        playerMenuOption.startUp();
        chatPlayerMenuOption.startUp();
        collectionLogCommand.startUp();
        commandSuggestionOverlay.startUp();
        modelDumpCommand.startUp();
        collectionLogPluginMessage.startUp();
    }

    @Override
    protected void shutDown() {
        running = false;
        runeProfilePanel.shutDown();

        manifestService.shutDown();
        playerDataService.shutDown();

        autoSyncScheduler.shutDown();
        clanSyncService.shutDown();
        profileCreationService.shutDown();
        serverLootSubscriber.shutDown();
        rewardContainerSubscriber.shutDown();
        valuableDropSubscriber.shutDown();
        clogQuantitySubscriber.shutDown();
        petDropSubscriber.shutDown();
        collectionLogWidgetSubscriber.shutDown();
        lootTrackerFallbackSubscriber.shutDown();
        collectionLastItemSubscriber.shutDown();
        rsnChangeSubscriber.shutDown();
        skillSubscriber.shutDown();
        questCompletedSubscriber.shutDown();
        achievementDiarySubscriber.shutDown();
        combatAchievementSubscriber.shutDown();

        manualUpdateButtonManager.shutDown();
        collectionLogPageMenuOption.shutDown();
        playerMenuOption.shutDown();
        chatPlayerMenuOption.shutDown();
        collectionLogCommand.shutDown();
        commandSuggestionOverlay.shutDown();
        modelDumpCommand.shutDown();
        collectionLogPluginMessage.shutDown();

        diagnosticsLog.shutDown();
    }

    public CompletableFuture<UpdateProfileResult> updateProfileAsync(boolean isAutoSync, String eventSource) {
        if (!PlayerState.isValidPlayerState(client)) {
            if (!isAutoSync) {
                clientThread.invokeLater(() -> {
                    client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "You are not allowed to update your profile on this world.", "RuneProfile");
                });
            }

            throw new IllegalStateException("Invalid player state");
        }

        if (!syncInProgress.compareAndSet(false, true)) {
            // Whatever this sync would have carried is still pending, so ask for
            // a follow-up rather than dropping it
            if (isAutoSync) {
                syncRequestedWhileRunning.set(true);
            } else {
                manualSyncRequestedWhileRunning.set(eventSource);
            }
            if (!syncInProgress.get()) {
                // It ended in between and did not see the request
                runSkippedSync();
            }
            log.debug("Sync already in progress, skipping {}", eventSource);

            if (!isAutoSync) {
                clientThread.invokeLater(() -> {
                    client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Another update is still running, yours starts right after it.", "RuneProfile");
                });
            }

            throw new IllegalStateException("Sync already in progress");
        }

        if (!isAutoSync) {
            // If this is a manual sync, reset the auto-sync timer
            autoSyncScheduler.resetAutoSyncTimer();
        }

        // Remembered so a successful sync only clears the data it actually sent
        final AtomicReference<PlayerData> sentData = new AtomicReference<>();
        final long startedAt = System.currentTimeMillis();
        diagnosticsLog.write("SYNC", "start (" + eventSource + ") auto=" + isAutoSync);

        return playerDataService.getPlayerDataAsync().thenCompose((data) -> {
                    // Set first: building the data took the pending increases,
                    // and a failure must be able to hand them back
                    sentData.set(data);
                    // sanity check: a player reported syncs going through on invalid worlds
                    if (!PlayerState.isValidPlayerState(client)) {
                        throw new IllegalStateException("Invalid player state after fetching player data");
                    }
                    return runeProfileApiClient.updateProfileAsync(data, eventSource)
                            .thenApply((result) -> {
                                if (result != null && result.isCreated()) {
                                    onProfileCreated(data.getId());
                                }
                                return result;
                            });
                })
                .whenComplete((result, ex) -> {
                    // Before the next sync may start: it would take new
                    // increases while this one's are still being settled
                    try {
                        if (ex != null) {
                            // Increases are relative, so they go back to the
                            // pending pile for the next sync rather than be lost
                            playerDataService.onSyncFailed(sentData.get(), RuneProfileApiClient.mayHaveArrived(ex));
                        } else {
                            // Only drops what this sync sent — anything obtained while it
                            // was in flight stays pending for the next one
                            playerDataService.onSyncSucceeded(sentData.get());
                        }
                    } finally {
                        syncInProgress.set(false);
                    }

                    if (ex != null) {
                        log.error("Error updating profile", ex);

                        final String errorMessage = Utils.getApiErrorMessage(ex, "Failed to update your profile.");

                        autoSyncScheduler.onSyncFinished(false);
                        runSkippedSync();

                        diagnosticsLog.write("SYNC", "failed (" + eventSource + ") after "
                                + (System.currentTimeMillis() - startedAt) + "ms: " + errorMessage
                                + " cause=" + ex);

                        if (!isAutoSync) {
                            clientThread.invokeLater(() -> {
                                client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", errorMessage, "RuneProfile");
                            });
                        }

                        throw new RuneProfileApiException(errorMessage);
                    }

                    if (!isAutoSync) {
                        clientThread.invokeLater(() -> {
                            client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Your profile has been updated!", "RuneProfile");
                        });
                    }

                    PlayerData data = sentData.get();
                    if (diagnosticsLog.isEnabled()) {
                        diagnosticsLog.write("SYNC", "ok (" + eventSource + ") after "
                                + (System.currentTimeMillis() - startedAt) + "ms items=" + data.getItems().size()
                                + " deltas=" + data.getItemDeltas().size()
                                + " follow_up=" + syncRequestedWhileRunning.get());
                    }

                    autoSyncScheduler.onSyncFinished(true);
                    eventBus.post(new ProfileUpdated(data.getId(), data.getUsername()));

                    runSkippedSync();
                });
    }

    private void runSkippedSync() {
        boolean requested = syncRequestedWhileRunning.getAndSet(false);
        String manualSource = manualSyncRequestedWhileRunning.getAndSet(null);
        if (!running) {
            return;
        }
        if (manualSource != null) {
            // Carries whatever a skipped automatic sync would have
            scheduledExecutorService.execute(() -> updateProfileAsync(false, manualSource));
            return;
        }
        if (requested && autoSyncScheduler.isEnabled()) {
            log.debug("Running the sync that was skipped while another was in progress");
            autoSyncScheduler.startRapidSync("skipped-sync-follow-up");
        }
    }

    /**
     * Called when a profile update response indicates the profile was newly created.
     * Runs for every creation path: auto-creation at login, the panel's Create Profile
     * button, and re-creation after a profile deletion.
     */
    private void onProfileCreated(String accountId) {
        clientThread.invokeLater(() -> {
            client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Your RuneProfile has been created! Open your collection log in-game to sync your collection log data. You can update your player model from the RuneProfile side panel.", "RuneProfile");
        });

        eventBus.post(new ProfileCreated(accountId));

        // Upload the player model once so the profile doesn't show the default model.
        // Delayed a bit so the local player is fully rendered.
        scheduledExecutorService.schedule(() -> {
            if (!PlayerState.isValidPlayerState(client)) {
                log.debug("Skipping initial model upload: invalid player state");
                return;
            }
            updateModelAsync(true);
        }, 5, TimeUnit.SECONDS);
    }

    public void deleteProfileAsync() {
        if (!PlayerState.isValidPlayerState(client)) {
            throw new IllegalStateException("Invalid player state");
        }

        playerDataService.getAccountIdAsync().thenCompose((accountId) -> runeProfileApiClient.deleteProfileAsync(accountId).thenApply((v) -> accountId))
                .whenComplete((accountId, ex) -> {
                    if (ex != null) {
                        log.error("Error deleting profile", ex);

                        final String errorMessage = Utils.getApiErrorMessage(ex, "Failed to delete your profile.");

                        clientThread.invokeLater(() -> {
                            client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", errorMessage, "RuneProfile");
                        });

                        throw new RuneProfileApiException(errorMessage);
                    }

                    eventBus.post(new ProfileDeleted(accountId));

                    clientThread.invokeLater(() -> {
                        client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Your profile has been deleted!", "RuneProfile");
                    });
                });
    }

    /**
     * Opens the website, logged in to this profile, to change how it looks.
     */
    public CompletableFuture<Void> openCustomizePageAsync(CustomizePage page) {
        return playerDataService.getAccountIdAsync()
                .thenCompose((accountId) -> {
                    if (accountId == null) {
                        throw new RuneProfileApiException("Log in to the game first.");
                    }
                    return runeProfileApiClient.getCustomizeLinkAsync(accountId, page);
                })
                .thenAccept((link) -> LinkBrowser.browse(link.getUrl()));
    }

    /**
     * Sends who is in the clan. Opens the website when the list has to be checked first.
     */
    public CompletableFuture<Void> syncClanAsync() {
        return clanSyncService.syncAsync().thenAccept((result) -> {
            clientThread.invokeLater(() -> {
                client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", result.describe(), "RuneProfile");
            });
            if (result.getUrl() != null) {
                LinkBrowser.browse(result.getUrl());
            }
        });
    }

    public void updateModelAsync() {
        updateModelAsync(false);
    }

    public void updateModelAsync(boolean quiet) {
        if (!PlayerState.isValidPlayerState(client)) {
            throw new IllegalStateException("Invalid player state");
        }

        playerDataService.getPlayerModelDataAsync()
                .whenComplete((data, ex) -> {
                    if (ex == null) return;

                    log.error("Error exporting player model", ex);
                    if (!quiet) {
                        clientThread.invokeLater(() -> {
                            client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Failed to export your player model.", "RuneProfile");
                        });
                    }
                })
                .thenCompose((data) -> runeProfileApiClient.updateModelAsync(data)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Error updating model", ex);

                        final String errorMessage = Utils.getApiErrorMessage(ex, "Failed to update your player model.");

                        if (quiet) {
                            log.warn("Initial model upload failed: {}", errorMessage);
                            return;
                        }

                        clientThread.invokeLater(() -> {
                            client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", errorMessage, "RuneProfile");
                        });

                        throw new RuneProfileApiException(errorMessage);
                    }

                    if (quiet) return;

                    clientThread.invokeLater(() -> {
                        client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", "Your player model has been updated!", "RuneProfile");
                    });
                }));
    }

    public void addActivitiesAsync(List<? extends Activity<? extends ActivityData>> activities) {
        if (!PlayerState.isValidPlayerState(client)) {
            throw new IllegalStateException("Invalid player state");
        }

        playerDataService.getAccountIdAsync().thenCompose((accountId) -> runeProfileApiClient.addActivities(new AddActivities(accountId, activities))).whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("Error adding activities", ex);

                final String errorMessage = Utils.getApiErrorMessage(ex, "Failed to add activities.");

                clientThread.invokeLater(() -> {
                    client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", errorMessage, "RuneProfile");
                });

                throw new RuneProfileApiException(errorMessage);
            }
        });
    }

}
