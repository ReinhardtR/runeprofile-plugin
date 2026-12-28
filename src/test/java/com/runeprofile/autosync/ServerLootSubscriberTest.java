package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;

public class ServerLootSubscriberTest {
    private final ServerLootSubscriber subscriber = new ServerLootSubscriber();
    private int tick;
    private int warnings;

    @Test
    public void warnsOncePerSessionThatTheLootSettingIsOff() throws Exception {
        set("client", fake(Client.class));
        set("config", fake(RuneProfileConfig.class));
        set("diagnosticsLog", new DiagnosticsLog());

        enter(GameState.LOGGED_IN);
        play();
        for (int area = 0; area < 3; area++) {
            enter(GameState.LOADING);
            enter(GameState.LOGGED_IN);
            play();
        }
        enter(GameState.HOPPING);
        enter(GameState.LOGGED_IN);
        play();
        assertEquals(1, warnings);

        enter(GameState.LOGIN_SCREEN);
        enter(GameState.LOGGED_IN);
        play();
        assertEquals(2, warnings);
    }

    private void enter(GameState state) {
        GameStateChanged event = new GameStateChanged();
        event.setGameState(state);
        subscriber.onGameStateChanged(event);
    }

    private void play() {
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
                case "getVarbitValue":
                    return 1;
                case "autosyncProfile":
                    return true;
                case "addChatMessage":
                    warnings++;
                    return null;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private void set(String name, Object value) throws Exception {
        Field field = ServerLootSubscriber.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(subscriber, value);
    }
}
