package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.events.ProfileUpdated;
import com.runeprofile.utils.AccountHash;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.callback.ClientThread;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RsnChangeSubscriberTest {
    private static final long MAIN = 1L << 40;
    private static final long ALT = 2L << 40;

    // By account, as RuneLite keeps them
    private final Map<Long, String> syncedNames = new HashMap<>();
    private int syncs;
    private long account = MAIN;
    private String name = "Old name";
    private boolean seasonal;
    private boolean autoSync = true;
    private GameState gameState = GameState.LOGIN_SCREEN;

    private final RsnChangeSubscriber subscriber = new RsnChangeSubscriber() {
        @Override
        String loadSyncedName() {
            return syncedNames.get(account);
        }

        @Override
        void storeSyncedName(String name) {
            syncedNames.put(account, name);
        }
    };

    @Before
    public void setUp() throws Exception {
        set("client", fake(Client.class));
        set("config", fake(RuneProfileConfig.class));
        set("diagnosticsLog", new DiagnosticsLog() {
            @Override
            public void write(String category, String message) {
            }
        });
        set("clientThread", new ClientThread() {
            @Override
            public void invokeLater(Runnable runnable) {
                runnable.run();
            }
        });
        set("autoSyncScheduler", new AutoSyncScheduler() {
            @Override
            public synchronized void startRapidSync(String eventSource) {
                syncs++;
            }
        });
    }

    @Test
    public void theFirstLoginOnlyRemembersTheName() {
        login();
        assertEquals(0, syncs);
        assertEquals("Old name", syncedNames.get(MAIN));
    }

    @Test
    public void aNewNameAtLoginSyncsOnce() {
        login();
        logout();
        name = "New name";
        login();
        assertEquals(1, syncs);

        syncSucceeds(MAIN, "New name");
        hop();
        logout();
        login();
        assertEquals(1, syncs);
    }

    @Test
    public void aNewNameWhilePlayingSyncsOnce() {
        login();
        name = "New name";
        ticks();
        assertEquals(1, syncs);
    }

    @Test
    public void twoChangesInARowBothSync() {
        login();
        name = "Between";
        ticks();
        syncSucceeds(MAIN, "Between");
        name = "New name";
        ticks();
        syncSucceeds(MAIN, "New name");
        ticks();
        assertEquals(2, syncs);
        assertEquals("New name", syncedNames.get(MAIN));
    }

    @Test
    public void changingBackWhileTheFirstChangeSyncsIsNoticed() {
        login();
        name = "Between";
        ticks();
        name = "Old name";
        ticks();
        syncSucceeds(MAIN, "Between");
        ticks();
        assertEquals(2, syncs);
    }

    @Test
    public void aNameThatKeepsChangingStopsSyncing() {
        login();
        for (int i = 0; i < 100; i++) {
            name = "Name " + i;
            ticks();
            syncSucceeds(MAIN, name);
        }
        assertEquals(3, syncs);
    }

    @Test
    public void aFailedSyncIsTriedAgainAfterAHopNotBefore() {
        login();
        name = "New name";
        ticks();
        ticks();
        enter(GameState.LOADING);
        enter(GameState.LOGGED_IN);
        ticks();
        assertEquals(1, syncs);

        hop();
        assertEquals(2, syncs);
    }

    @Test
    public void anotherAccountIsNotANewName() {
        login();
        logout();
        account = ALT;
        name = "Alt";
        login();
        // The main's last sync is only answered now
        syncSucceeds(MAIN, "Old name");
        logout();
        login();
        assertEquals(0, syncs);
        assertEquals("Alt", syncedNames.get(ALT));
    }

    @Test
    public void nothingIsComparedWithoutAutoSyncOrOnASeasonalWorld() {
        login();
        name = "New name";
        autoSync = false;
        ticks();
        autoSync = true;
        seasonal = true;
        ticks();
        assertEquals(0, syncs);

        seasonal = false;
        ticks();
        assertEquals(1, syncs);
    }

    @Test
    public void anUnknownAccountIsComparedOnceItIsKnown() {
        syncedNames.put(MAIN, "Older name");
        account = 0;
        login();
        assertEquals(0, syncs);
        assertTrue(syncedNames.containsKey(MAIN) && syncedNames.size() == 1);

        account = MAIN;
        ticks();
        assertEquals(1, syncs);
    }

    private void login() {
        enter(GameState.LOADING);
        enter(GameState.LOGGED_IN);
        ticks();
    }

    private void logout() {
        enter(GameState.LOGIN_SCREEN);
    }

    private void hop() {
        enter(GameState.HOPPING);
        login();
    }

    private void syncSucceeds(long syncedAccount, String syncedName) {
        long playing = account;
        account = syncedAccount;
        String accountId = AccountHash.getHashed(fake(Client.class));
        account = playing;
        subscriber.onProfileUpdated(new ProfileUpdated(accountId, syncedName));
    }

    private void enter(GameState state) {
        gameState = state;
        GameStateChanged event = new GameStateChanged();
        event.setGameState(state);
        subscriber.onGameStateChanged(event);
    }

    private void ticks() {
        for (int i = 0; i < 10; i++) {
            subscriber.onGameTick(new GameTick());
        }
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getGameState":
                    return gameState;
                case "getAccountHash":
                    return account;
                case "getLocalPlayer":
                    return fake(Player.class);
                case "getName":
                    return name;
                case "getWorldType":
                    return seasonal ? EnumSet.of(WorldType.SEASONAL) : EnumSet.noneOf(WorldType.class);
                case "autosyncProfile":
                    return autoSync;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private void set(String field, Object value) throws Exception {
        Field target = RsnChangeSubscriber.class.getDeclaredField(field);
        target.setAccessible(true);
        target.set(subscriber, value);
    }
}
