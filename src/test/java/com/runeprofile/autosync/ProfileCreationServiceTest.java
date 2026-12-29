package com.runeprofile.autosync;

import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.AccountInfo;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Some clients report account number 0 for a moment after a login. */
public class ProfileCreationServiceTest {
    private final ProfileCreationService service = new ProfileCreationService();
    private final Deque<Runnable> scheduled = new ArrayDeque<>();
    private long accountHash;
    private int checks;

    @Before
    public void setUp() throws Exception {
        set("eventBus", new EventBus());
        set("client", fake(Client.class));
        set("config", fake(RuneProfileConfig.class));
        set("scheduledExecutorService", fake(ScheduledExecutorService.class));
        set("clientThread", new ClientThread() {
            @Override
            public void invokeLater(Runnable runnable) {
                runnable.run();
            }
        });
        set("apiClient", newApiClient());
        accountHash = -1;
        service.startUp();
        scheduled.clear();
    }

    @Test
    public void checksOnceTheAccountIsKnownWithoutAnotherLogin() {
        accountHash = 0;
        login();
        runScheduled();
        assertEquals(0, checks);

        accountHash = 5L << 40;
        runScheduled();
        assertEquals(1, checks);
        assertTrue(scheduled.isEmpty());
    }

    @Test
    public void givesUpOnAPrivateServer() {
        accountHash = 0;
        login();
        int retries = 0;
        while (!scheduled.isEmpty() && retries < 100) {
            runScheduled();
            retries++;
        }
        assertEquals(12, retries);
        assertEquals(0, checks);
    }

    @Test
    public void doesNotRetryOnceThePluginIsOff() {
        accountHash = 0;
        login();
        service.shutDown();
        accountHash = 5L << 40;
        assertTrue(scheduled.isEmpty());
    }

    private void login() {
        GameStateChanged event = new GameStateChanged();
        event.setGameState(GameState.LOGGED_IN);
        service.onGameStateChanged(event);
    }

    private void runScheduled() {
        scheduled.pop().run();
    }

    private RuneProfileApiClient newApiClient() {
        return new RuneProfileApiClient() {
            @Override
            public CompletableFuture<AccountInfo> getAccountAsync(String accountId) {
                checks++;
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "autosyncProfile":
                    return true;
                case "getAccountHash":
                    return accountHash;
                case "getGameState":
                    return GameState.LOGGED_IN;
                case "getLocalPlayer":
                    return fake(Player.class);
                case "getName":
                    return "Player";
                case "getWorldType":
                    return EnumSet.noneOf(WorldType.class);
                case "schedule":
                    scheduled.add((Runnable) args[0]);
                    return fakeFuture((Runnable) args[0]);
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private ScheduledFuture<?> fakeFuture(Runnable task) {
        return (ScheduledFuture<?>) Proxy.newProxyInstance(ScheduledFuture.class.getClassLoader(),
                new Class<?>[]{ScheduledFuture.class}, (proxy, method, args) -> scheduled.remove(task));
    }

    private void set(String name, Object value) throws Exception {
        Field field = ProfileCreationService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }
}
