package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;

public class AutoSyncSchedulerTest {
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private final AutoSyncScheduler scheduler = new AutoSyncScheduler();

    @Before
    public void setUp() throws Exception {
        field("scheduledExecutorService").set(scheduler, executor);
        field("playerDataService").set(scheduler, new PlayerDataService());
        field("config").set(scheduler, Proxy.newProxyInstance(RuneProfileConfig.class.getClassLoader(),
                new Class<?>[]{RuneProfileConfig.class}, (proxy, method, args) -> true));
        enter(GameState.LOGGED_IN);
    }

    @After
    public void tearDown() {
        executor.shutdownNow();
    }

    @Test
    public void walkingIntoANewAreaKeepsAQuickSync() throws Exception {
        scheduler.startRapidSync("test");
        enter(GameState.LOADING);
        enter(GameState.LOGGED_IN);
        assertDueWithinSeconds();
    }

    @Test
    public void aQuickSyncRequestedWhileAnAreaLoadsIsKept() throws Exception {
        enter(GameState.LOADING);
        scheduler.startRapidSync("test");
        enter(GameState.LOGGED_IN);
        assertDueWithinSeconds();
    }

    private void assertDueWithinSeconds() throws Exception {
        long delay = ((ScheduledFuture<?>) field("autoSyncFuture").get(scheduler)).getDelay(TimeUnit.SECONDS);
        assertTrue("due in " + delay + " seconds", delay <= 3);
    }

    private void enter(GameState state) {
        GameStateChanged event = new GameStateChanged();
        event.setGameState(state);
        scheduler.onGameStateChanged(event);
    }

    private static Field field(String name) throws Exception {
        Field field = AutoSyncScheduler.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
