package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ScriptEvent;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** What can happen between the items of a log read and it being applied. */
public class LogReadInterruptedTest {
    private static final int COLLECTION_DELAYED_TRANSMIT = 4100;
    private static final int WHIP = 4151;

    private final CollectionLogWidgetSubscriber subscriber = new CollectionLogWidgetSubscriber();
    private int tick = 1;
    private int viewingAnother;
    private Map<Integer, Integer> applied = new HashMap<>();

    @Before
    public void readAnItem() throws Exception {
        set("client", fake(Client.class));
        set("config", fake(RuneProfileConfig.class));
        set("diagnosticsLog", new DiagnosticsLog());
        set("manifestService", new ManifestService());
        set("playerDataService", new PlayerDataService() {
            @Override
            public void onCollectionLogItemRead(int itemId, int quantity) {
            }

            @Override
            public void onCollectionLogTransmitted(Map<Integer, Integer> transmitted) {
                applied = transmitted;
            }
        });

        ScriptPreFired item = new ScriptPreFired(COLLECTION_DELAYED_TRANSMIT);
        item.setScriptEvent(fake(ScriptEvent.class));
        subscriber.onScriptPreFired(item);
    }

    // They may be that player's
    @Test
    public void openingAnotherPlayersLogDropsTheItems() {
        viewingAnother = 1;
        VarbitChanged changed = new VarbitChanged();
        changed.setVarbitId(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN);
        subscriber.onVarbitChanged(changed);

        ticks();
        assertEquals(new HashMap<>(), applied);
    }

    @Test
    public void walkingIntoANewAreaKeepsThem() {
        enter(GameState.LOADING);
        enter(GameState.LOGGED_IN);

        ticks();
        assertEquals(Collections.singletonMap(WHIP, 7), applied);
    }

    // A hop can lead to a seasonal world, with another log
    @Test
    public void hoppingDropsThem() {
        enter(GameState.HOPPING);
        enter(GameState.LOADING);
        enter(GameState.LOGGED_IN);

        ticks();
        assertEquals(new HashMap<>(), applied);
    }

    private void enter(GameState state) {
        GameStateChanged event = new GameStateChanged();
        event.setGameState(state);
        subscriber.onGameStateChanged(event);
    }

    private void ticks() {
        for (int i = 0; i < 5; i++) {
            tick++;
            subscriber.onGameTick(new GameTick());
        }
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getTickCount":
                    return tick;
                case "getVarbitValue":
                    return viewingAnother;
                case "autosyncProfile":
                    return false;
                case "getVarpValue":
                    return 0;
                case "getArguments":
                    return new Object[]{COLLECTION_DELAYED_TRANSMIT, WHIP, 7};
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private void set(String name, Object value) throws Exception {
        Field field = CollectionLogWidgetSubscriber.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(subscriber, value);
    }
}
