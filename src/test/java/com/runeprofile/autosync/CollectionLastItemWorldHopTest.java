package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.events.RuneScapeProfileChanged;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** Seasonal worlds have their own last-obtained list and their own baseline. */
public class CollectionLastItemWorldHopTest {
    private static final int FIRST_VARP = VarPlayerID.COLLECTION_OVERVIEW_LAST_ITEM0;
    private static final int[] SEASONAL_LIST = {50, 51, 52};
    private static final int NEW_ITEM = 99;

    private final Map<Boolean, Map<Integer, Integer>> baselines = new HashMap<>();
    private final Map<Integer, Integer> varps = new HashMap<>();
    private final List<String> credited = new ArrayList<>();
    private boolean seasonal;
    private int tick = 1;
    private GameState gameState = GameState.LOGIN_SCREEN;

    private final CollectionLastItemSubscriber subscriber = new CollectionLastItemSubscriber() {
        @Override
        Map<Integer, Integer> loadBaseline() {
            return baselines.get(seasonal);
        }

        @Override
        void storeBaseline(Map<Integer, Integer> list) {
            baselines.put(seasonal, new LinkedHashMap<>(list));
        }
    };

    @Before
    public void setUp() throws Exception {
        set("client", fake(Client.class));
        set("config", fake(RuneProfileConfig.class));
        set("diagnosticsLog", new DiagnosticsLog() {
            @Override
            public boolean isEnabled() {
                return false;
            }
        });
        set("playerDataService", new PlayerDataService() {
            @Override
            public void storeNewItem(int itemId, boolean lootMayFollow) {
                credited.add(itemId + (lootMayFollow ? " live" : " while away"));
            }

            @Override
            public boolean hasUnsentNewItems() {
                return false;
            }
        });
        set("autoSyncScheduler", new AutoSyncScheduler() {
            @Override
            public synchronized void startRapidSync(String eventSource) {
            }
        });
    }

    @Test
    public void anItemObtainedWhileAwayIsFoundAfterASeasonalWorld() {
        rememberMain(1, 2, 3);
        seasonal = true;
        setList(SEASONAL_LIST);
        enter(GameState.LOGGED_IN);
        ticks();

        hop(false, NEW_ITEM, 1, 2, 3);
        assertEquals(Collections.singletonList(NEW_ITEM + " while away"), credited);
    }

    @Test
    public void aNewItemAfterASeasonalWorldIsNoticed() {
        rememberMain(1, 2);
        setList(1, 2);
        enter(GameState.LOGGED_IN);
        ticks();
        hop(true, SEASONAL_LIST);
        hop(false, 1, 2);

        setList(NEW_ITEM, 1, 2);
        ticks();
        assertEquals(Collections.singletonList(NEW_ITEM + " live"), credited);
    }

    private void rememberMain(int... itemIds) {
        Map<Integer, Integer> list = new LinkedHashMap<>();
        for (int itemId : itemIds) {
            list.put(itemId, 9000);
        }
        baselines.put(false, list);
    }

    private void hop(boolean toSeasonal, int... list) {
        enter(GameState.HOPPING);
        setList();
        enter(GameState.LOADING);
        seasonal = toSeasonal;
        subscriber.onRuneScapeProfileChanged(new RuneScapeProfileChanged(null, null));
        setList(list);
        enter(GameState.LOGGED_IN);
        ticks();
    }

    private void setList(int... itemIds) {
        varps.clear();
        for (int slot = 0; slot < itemIds.length; slot++) {
            varps.put(FIRST_VARP + slot * 2, itemIds[slot]);
            varps.put(FIRST_VARP + slot * 2 + 1, 9000);
        }
        VarbitChanged event = new VarbitChanged();
        event.setVarbitId(-1);
        event.setVarpId(FIRST_VARP);
        subscriber.onVarbitChanged(event);
    }

    private void enter(GameState state) {
        gameState = state;
        GameStateChanged event = new GameStateChanged();
        event.setGameState(state);
        subscriber.onGameStateChanged(event);
    }

    private void ticks() {
        for (int i = 0; i < 10; i++) {
            tick++;
            subscriber.onGameTick(new GameTick());
        }
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getTickCount":
                    return tick;
                case "getVarpValue":
                    return varps.getOrDefault((Integer) args[0], 0);
                case "getVarbitValue":
                    return 0;
                case "getGameState":
                    return gameState;
                case "getAccountHash":
                    return 1L << 40;
                case "getLocalPlayer":
                    return fake(Player.class);
                case "getName":
                    return "Player";
                case "getWorldType":
                    return seasonal ? EnumSet.of(WorldType.SEASONAL) : EnumSet.noneOf(WorldType.class);
                case "autosyncProfile":
                    return true;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private void set(String name, Object value) throws Exception {
        Field field = CollectionLastItemSubscriber.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(subscriber, value);
    }
}
