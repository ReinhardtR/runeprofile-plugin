package com.runeprofile.autosync;

import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.ClanRoster;
import com.runeprofile.data.ClanSyncResult;
import com.runeprofile.data.MyClan;
import com.runeprofile.events.ClanRoleChanged;
import com.runeprofile.utils.AccountHash;
import com.runeprofile.utils.PlayerState;
import com.runeprofile.utils.RuneProfileApiException;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.clan.ClanSettings;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the clan on RuneProfile the same as in the game, for who manages it or when
 * nobody does, and syncs the profile when a competition of the clan starts or ends.
 */
@Slf4j
@Singleton
public class ClanSyncService {
    private static final long LOOK_EVERY_SECONDS = 30;
    private static final long HOUR_MILLIS = 60 * 60 * 1000;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private EventBus eventBus;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private RuneProfileApiClient apiClient;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private RuneProfilePlugin plugin;

    private ScheduledFuture<?> lookFuture;
    private final Map<Long, ScheduledFuture<?>> profileSyncs = new HashMap<>();

    // Whose answer this is, and when we asked
    @Nullable
    private String accountId;
    private long askedAt;
    // The clan they manage
    @Nullable
    private String managedClan;
    private boolean isListAsked;
    @Nullable
    private ClanRoster lastSent;
    private long lastSentAt;

    public synchronized void startUp() {
        lookFuture = scheduledExecutorService.scheduleWithFixedDelay(
                () -> clientThread.invokeLater(this::look), LOOK_EVERY_SECONDS, LOOK_EVERY_SECONDS, TimeUnit.SECONDS);
    }

    public synchronized void shutDown() {
        if (lookFuture != null) {
            lookFuture.cancel(false);
            lookFuture = null;
        }
        forget(null);
    }

    /** The whole list, because the player asks for it. */
    public CompletableFuture<ClanSyncResult> syncAsync() {
        CompletableFuture<ClanSyncResult> future = new CompletableFuture<>();
        clientThread.invokeLater(() -> {
            ClanRoster roster = PlayerState.isValidPlayerState(client) ? readRoster() : null;
            if (roster == null) {
                future.completeExceptionally(new RuneProfileApiException("The game hasn't loaded your clan yet. Try again in a moment."));
                return;
            }
            send(AccountHash.getHashed(client), roster, false).whenComplete((result, ex) -> {
                if (ex == null) {
                    future.complete(result);
                } else {
                    future.completeExceptionally(ex);
                }
            });
        });
        return future;
    }

    /** On the client thread. */
    synchronized void look() {
        if (lookFuture == null || !config.autosyncProfile() || !config.includeClanData()) {
            forget(null);
            return;
        }
        if (!PlayerState.isValidPlayerState(client) || client.getClanSettings() == null) return;

        String currentAccountId = AccountHash.getHashed(client);
        if (!Objects.equals(accountId, currentAccountId)) {
            forget(currentAccountId);
        }

        long now = System.currentTimeMillis();
        if (now - askedAt >= HOUR_MILLIS) {
            askedAt = now;
            ask(currentAccountId);
            return;
        }
        if (isListAsked) {
            ClanRoster roster = readRoster();
            if (roster == null) return;
            isListAsked = false;
            apiClient.checkClanAsync(currentAccountId, roster).exceptionally((ex) -> {
                log.debug("Could not send who is in the clan", ex);
                return null;
            });
            return;
        }
        if (managedClan == null || now - lastSentAt < HOUR_MILLIS) return;

        ClanRoster roster = readRoster();
        if (roster == null || roster.equals(lastSent) || !roster.getClanName().equalsIgnoreCase(managedClan)) return;
        send(currentAccountId, roster, true).exceptionally((ex) -> {
            log.debug("Could not sync the clan", ex);
            return null;
        });
    }

    private void ask(String id) {
        apiClient.getMyClanAsync(id).whenComplete((answer, ex) -> {
            if (ex != null || answer == null) {
                log.debug("Could not get the clan of this player", ex);
                return;
            }
            synchronized (this) {
                if (lookFuture == null || !id.equals(accountId)) return;
                isListAsked = answer.isListAsked();
                setManagedClan(answer.getClan() == null ? null : answer.getClan().getName());
                planProfileSyncs(answer.getSyncTimes() == null
                        ? Collections.emptySet()
                        : SyncTimes.parse(answer.getSyncTimes(), System.currentTimeMillis()));
            }
        });
    }

    private CompletableFuture<ClanSyncResult> send(String id, ClanRoster roster, boolean isAutomatic) {
        synchronized (this) {
            lastSent = roster;
            lastSentAt = System.currentTimeMillis();
        }
        return apiClient.syncClanAsync(id, roster, isAutomatic).whenComplete((result, ex) -> {
            if (ex == null && !"too_soon".equals(result.getResult())) return;
            // In an hour, or when the player asks for it
            synchronized (this) {
                lastSent = null;
            }
        });
    }

    private @Nullable ClanRoster readRoster() {
        // Without an argument it's the player's own clan, not that of their ironman group
        ClanSettings clan = client.getClanSettings();
        return clan == null ? null : ClanRoster.of(clan);
    }

    private synchronized void planProfileSyncs(Set<Long> times) {
        long now = System.currentTimeMillis();
        profileSyncs.entrySet().removeIf((planned) -> {
            // One that started its minute is still going to happen
            if (times.contains(planned.getKey()) || planned.getKey() <= now) return false;
            planned.getValue().cancel(false);
            return true;
        });
        for (long time : times) {
            profileSyncs.computeIfAbsent(time, (key) -> {
                long delay = key - now + ThreadLocalRandom.current().nextInt(SyncTimes.SPREAD_MILLIS);
                return scheduledExecutorService.schedule(() -> syncProfile(key), delay, TimeUnit.MILLISECONDS);
            });
        }
    }

    private void syncProfile(long time) {
        synchronized (this) {
            profileSyncs.remove(time);
        }
        try {
            plugin.updateProfileAsync(true, "competition");
        } catch (Exception e) {
            log.debug("Sync did not start (competition): {}", e.getMessage());
        }
    }

    private synchronized void forget(@Nullable String nextAccountId) {
        accountId = nextAccountId;
        askedAt = 0;
        isListAsked = false;
        lastSent = null;
        lastSentAt = 0;
        setManagedClan(null);
        profileSyncs.values().forEach((planned) -> planned.cancel(false));
        profileSyncs.clear();
    }

    private void setManagedClan(@Nullable String name) {
        boolean couldSync = managedClan != null;
        managedClan = name;
        if (couldSync != (name != null)) {
            eventBus.post(new ClanRoleChanged(name != null));
        }
    }
}
