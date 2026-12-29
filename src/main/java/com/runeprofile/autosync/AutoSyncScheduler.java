package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
@Singleton
public class AutoSyncScheduler {
    @Inject
    private EventBus eventBus;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private RuneProfilePlugin plugin;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private PlayerDataService playerDataService;

    // A reference to the pending auto-sync task
    private ScheduledFuture<?> autoSyncFuture;

    // The sync that sends quantity increases from loot, see DeltaSyncTiming.
    // Separate from the cycle above so a kill streak cannot keep pushing back
    // the hourly sync, and the hourly sync cannot hold back increases.
    private ScheduledFuture<?> deltaSyncFuture;
    private long deltaBatchStartedAt = -1;
    // Failed syncs since the last success; what they carried is retried a
    // couple of times, then waits for the next sync of any kind
    private int failedSyncsInARow;
    private static final int MAX_DELTA_RETRIES = 2;

    // Store remaining time when paused on logout (in milliseconds)
    private static final TimeUnit PAUSE_TIME_UNIT = TimeUnit.MILLISECONDS;
    private long remainingSyncPause = 0;

    private static final int RAPID_SYNC_SECONDS = 3;
    private static final int AUTO_SYNC_MINUTES = 60;

    public boolean isEnabled() {
        return config.autosyncProfile();
    }

    public void startUp() {
        log.debug("Auto sync scheduler starting up...");
        eventBus.register(this);
        if (isEnabled()) {
            resetAutoSyncTimer();
        }
    }

    public void shutDown() {
        log.debug("Auto sync scheduler shutting down...");
        eventBus.unregister(this);
        cancelScheduledSync();
        cancelDeltaSync();
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (!event.getGroup().equals(RuneProfilePlugin.CONFIG_GROUP)) return;

        if (isEnabled()) {
            resetAutoSyncTimer();
        } else {
            cancelScheduledSync();
            cancelDeltaSync();
        }
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (!isEnabled()) return;

        if (event.getGameState() != GameState.LOGGED_IN) {
            if (autoSyncFuture != null) {
                long remainingTime = autoSyncFuture.getDelay(PAUSE_TIME_UNIT);
                cancelScheduledSync();
                remainingSyncPause = remainingTime;
                log.debug("Player logged out, pausing sync timer. {} {} remaining.", remainingSyncPause, PAUSE_TIME_UNIT.toString().toLowerCase());
            }
        } else if (event.getGameState() == GameState.LOGGED_IN) {
            if (remainingSyncPause > 0) {
                log.debug("Resuming sync with {} {} remaining.", remainingSyncPause, PAUSE_TIME_UNIT.toString().toLowerCase());
                scheduleSyncWithDelay(remainingSyncPause, PAUSE_TIME_UNIT);
            } else if (autoSyncFuture == null) {
                // Otherwise a sync was requested while the area loaded
                resetAutoSyncTimer();
            }

            // Items and increases kept from before a logout or a failed sync
            sendUnsentChanges();
        }
    }

    /**
     * Called when a quantity increase from loot is recorded. Every sync carries
     * pending increases, so this only matters when nothing else syncs first.
     */
    public synchronized void scheduleDeltaSync() {
        if (!isEnabled()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (deltaSyncFuture == null) {
            deltaBatchStartedAt = now;
        } else {
            deltaSyncFuture.cancel(false);
        }

        long delay = Math.max(0, DeltaSyncTiming.dueAt(deltaBatchStartedAt, now) - now);
        deltaSyncFuture = scheduledExecutorService.schedule(this::syncDeltas, delay, TimeUnit.MILLISECONDS);
    }

    public synchronized void onSyncFinished(boolean succeeded) {
        if (succeeded) {
            failedSyncsInARow = 0;
        } else {
            failedSyncsInARow++;
        }
        // Also after a success: a sync that carries a log read leaves increases
        // on those items for the next one
        sendUnsentChanges();
    }

    private synchronized void sendUnsentChanges() {
        if (deltaSyncFuture == null && failedSyncsInARow <= MAX_DELTA_RETRIES
                && playerDataService.hasUnsentChanges()) {
            scheduleDeltaSync();
        }
    }

    private void syncDeltas() {
        synchronized (this) {
            deltaSyncFuture = null;
        }

        // Another sync may have carried them already
        if (playerDataService.hasUnsentChanges()) {
            performSync("loot-deltas");
        }
    }

    private synchronized void cancelDeltaSync() {
        if (deltaSyncFuture != null) {
            deltaSyncFuture.cancel(false);
            deltaSyncFuture = null;
        }
    }

    /**
     * Called when a rapid sync is requested.
     * Cancels any existing scheduled sync and schedules a sync after 3 seconds.
     */
    public synchronized void startRapidSync(String eventSource) {
        log.debug("Starting rapid sync...");
        cancelScheduledSync();
        // Schedule a sync in 3 seconds, then resume normal cycle
        autoSyncFuture = scheduledExecutorService.schedule(() -> {
            performSync(eventSource);
            scheduleNextSync();
        }, RAPID_SYNC_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Resets the auto-sync cycle.
     */
    public synchronized void resetAutoSyncTimer() {
        if (!isEnabled()) {
            log.debug("Auto-sync is disabled; ignoring reset request.");
            return;
        }

        scheduleNextSync();
    }

    /**
     * Schedules the next sync after the configured auto-sync interval.
     */
    private synchronized void scheduleNextSync() {
        log.debug("Next sync scheduled in {} minutes", AUTO_SYNC_MINUTES);
        cancelScheduledSync();
        autoSyncFuture = scheduledExecutorService.schedule(() -> {
            performSync("auto-sync-interval");
            scheduleNextSync();
        }, AutoSyncScheduler.AUTO_SYNC_MINUTES, TimeUnit.MINUTES);
    }

    /**
     * Schedules a sync after a specific delay.
     * Any existing future or pause state is cancelled.
     *
     * @param delay The amount of time to wait before syncing, in nanoseconds.
     */
    private synchronized void scheduleSyncWithDelay(long delay, TimeUnit unit) {
        cancelScheduledSync();
        autoSyncFuture = scheduledExecutorService.schedule(() -> {
            performSync("auto-sync-resume");
            scheduleNextSync();
        }, delay, unit);
    }

    /**
     * Cancels any scheduled sync and clears the pause state.
     */
    private synchronized void cancelScheduledSync() {
        if (autoSyncFuture != null) {
            autoSyncFuture.cancel(false);
            autoSyncFuture = null;
        }
        remainingSyncPause = 0;
    }

    /**
     * Starts a sync. Overlapping syncs are rejected by the plugin itself, which
     * is the only place that sees every entry point.
     * <p>
     * Nothing may escape: this runs inside the scheduled task that also queues
     * the next sync, so an exception here would end the cycle for the session.
     */
    private void performSync(String eventSource) {
        log.debug("Syncing profile...");
        try {
            plugin.updateProfileAsync(true, eventSource);
        } catch (Exception e) {
            log.debug("Sync did not start ({}): {}", eventSource, e.getMessage());
        }
    }
}
