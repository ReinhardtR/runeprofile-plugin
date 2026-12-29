package com.runeprofile.autosync;

import net.runelite.api.Client;
import net.runelite.api.ScriptEvent;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** Items read just before another player's log turns out to be open are never kept. */
public class OtherPlayersLogTest {
    private static final int COLLECTION_DELAYED_TRANSMIT = 4100;

    private final CollectionLogWidgetSubscriber subscriber = new CollectionLogWidgetSubscriber();
    private int tick = 1;
    private int viewingAnother;
    private Map<Integer, Integer> applied = new HashMap<>();

    @Test
    public void aReadInProgressIsDropped() throws Exception {
        set("client", fake(Client.class));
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

        viewingAnother = 1;
        VarbitChanged changed = new VarbitChanged();
        changed.setVarbitId(VarbitID.COLLECTION_POH_HOST_BOOK_OPEN);
        subscriber.onVarbitChanged(changed);

        for (int i = 0; i < 5; i++) {
            tick++;
            subscriber.onGameTick(new GameTick());
        }
        assertEquals(new HashMap<>(), applied);
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getTickCount":
                    return tick;
                case "getVarbitValue":
                    return viewingAnother;
                case "getArguments":
                    return new Object[]{COLLECTION_DELAYED_TRANSMIT, 4151, 7};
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
