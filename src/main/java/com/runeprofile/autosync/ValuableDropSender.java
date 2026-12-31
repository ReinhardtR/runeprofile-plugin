package com.runeprofile.autosync;

import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.AddActivities;
import com.runeprofile.data.activities.ValuableDropActivity;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.RuneProfileApiException;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.callback.ClientThread;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Sends valuable drops, and sends them again when that fails. The server keeps
 * the drops of a request id once, so it doesn't matter whether a failed request
 * had arrived.
 */
@Slf4j
@Singleton
public class ValuableDropSender {
    static final int[] RETRY_DELAYS_SECONDS = {5, 30, 2 * 60, 10 * 60, 30 * 60};

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private RuneProfileApiClient runeProfileApiClient;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    private volatile boolean running;

    public void startUp() {
        running = true;
    }

    public void shutDown() {
        running = false;
    }

    /** @param accountId whose drops these are: another account may be on by the time of a retry */
    public void send(String accountId, List<ValuableDropActivity> drops) {
        send(new AddActivities(accountId, drops, UUID.randomUUID().toString()), 0);
    }

    private void send(AddActivities request, int retries) {
        runeProfileApiClient.addActivities(request).whenComplete((result, ex) -> {
            if (ex != null) {
                onFailed(request, retries, ex);
            } else if (retries > 0) {
                diagnosticsLog.write("DROP", "arrived after " + retries + " retries");
            }
        });
    }

    private void onFailed(AddActivities request, int retries, Throwable ex) {
        if (canRetry(ex) && retries < RETRY_DELAYS_SECONDS.length) {
            int delay = RETRY_DELAYS_SECONDS[retries];
            log.debug("Sending valuable drops failed, trying again in {} seconds", delay, ex);
            diagnosticsLog.write("DROP", "sending failed, trying again in " + delay + "s: " + ex.getMessage());
            scheduledExecutorService.schedule(() -> {
                if (running && config.autosyncProfile() && config.trackValuableDrops()) {
                    send(request, retries + 1);
                }
            }, delay, TimeUnit.SECONDS);
            return;
        }

        log.error("Error adding valuable drops", ex);
        diagnosticsLog.write("DROP", "not sent: " + ex.getMessage());
        String message = Utils.getApiErrorMessage(ex, "Failed to add a valuable drop.");
        clientThread.invokeLater(() -> {
            // The last retry can come long after logging out
            if (client.getGameState() == GameState.LOGGED_IN) {
                client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile", message, "RuneProfile");
            }
        });
    }

    /** Not when the server turned the request down: it would again. */
    private static boolean canRetry(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RuneProfileApiException) {
                int status = ((RuneProfileApiException) cause).getStatusCode();
                return status == -1 || status == 408 || status == 429 || status >= 500;
            }
        }
        return true;
    }
}
