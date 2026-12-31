package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.Manifest;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemComposition;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/**
 * With another pet out, a pet lands in the backpack, where the Loot Tracker
 * sees it too. Uses the real subscribers for both.
 */
public class PetInBackpackTest {
    private static final int PHOENIX = 20693;
    private static final int BRUMA_TORCH = 20720;
    private static final String BACKPACK = "You feel something weird sneaking into your backpack.";
    private static final String NAMED = "New item added to your collection log: Phoenix";

    private final PlayerDataService playerData = new PlayerDataService();
    private final ClogQuantitySubscriber loot = new ClogQuantitySubscriber();
    private final PetDropSubscriber pets = new PetDropSubscriber();
    private final Client client = fake(Client.class);

    @Before
    public void setUp() throws Exception {
        Manifest manifest = new Gson().fromJson("{\"collectionLogItemIds\":[" + PHOENIX + "," + BRUMA_TORCH + "],"
                + "\"pets\":[{\"itemId\":" + PHOENIX + ",\"name\":\"Phoenix\",\"npcs\":[]}]}", Manifest.class);
        ManifestService manifestService = new ManifestService();
        set(manifestService, "cachedManifest", manifest);

        Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Object itemManager = ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(ItemManager.class);
        set(itemManager, "client", client);

        set(playerData, "client", client);
        set(loot, "itemManager", itemManager);
        for (Object subscriber : Arrays.asList(loot, pets)) {
            set(subscriber, "client", client);
            set(subscriber, "config", fake(RuneProfileConfig.class));
            set(subscriber, "manifestService", manifestService);
            set(subscriber, "playerDataService", playerData);
            set(subscriber, "autoSyncScheduler", new AutoSyncScheduler() {
                @Override
                public synchronized void scheduleDeltaSync() {
                }

                @Override
                public synchronized void startRapidSync(String eventSource) {
                }
            });
            set(subscriber, "diagnosticsLog", new DiagnosticsLog());
        }
    }

    @Test
    public void aFirstPetIsCountedOnce() {
        chat(BACKPACK);
        chat(NAMED);
        playerData.storeNewItem(PHOENIX, true);
        looted(PHOENIX, BRUMA_TORCH);
        ticks();

        CollectionLogItems.Payload payload = sync();
        assertEquals(Collections.singletonMap(PHOENIX, 1), payload.items);
        assertEquals(Collections.singletonMap(BRUMA_TORCH, 1), payload.deltas);
    }

    @Test
    public void aLostPetObtainedAgainIsCountedOnce() {
        chat(BACKPACK);
        looted(PHOENIX);
        ticks();

        CollectionLogItems.Payload payload = sync();
        assertEquals(new HashMap<>(), payload.items);
        assertEquals(Collections.singletonMap(PHOENIX, 1), payload.deltas);
    }

    private void chat(String message) {
        ChatMessage event = new ChatMessage();
        event.setType(ChatMessageType.GAMEMESSAGE);
        event.setMessage(message);
        pets.onChatMessage(event);
    }

    private void looted(Integer... itemIds) {
        List<ItemStack> items = new ArrayList<>();
        for (int itemId : itemIds) {
            items.add(new ItemStack(itemId, 1));
        }
        ServerLootReceived event = new ServerLootReceived(ServerLootReceived.SourceType.LOOT_TRACKER, -1, items);
        loot.onServerLootReceived(event);
        pets.onServerLootReceived(event);
    }

    private void ticks() {
        for (int tick = 0; tick <= PetDropDetector.MAX_WAIT_TICKS; tick++) {
            pets.onGameTick(new GameTick());
        }
    }

    private CollectionLogItems.Payload sync() {
        try {
            Field items = PlayerDataService.class.getDeclaredField("items");
            items.setAccessible(true);
            return ((CollectionLogItems) items.get(playerData)).buildPayload();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static <T> T fake(Class<T> type) {
        Map<String, Object> answers = new HashMap<>();
        answers.put("getTickCount", 1);
        answers.put("getGameState", GameState.LOGGED_IN);
        answers.put("getAccountHash", 1L << 40);
        answers.put("getName", "Player");
        answers.put("getWorldType", EnumSet.noneOf(WorldType.class));
        answers.put("autosyncProfile", true);
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getLocalPlayer":
                    return fake(Player.class);
                case "getItemDefinition":
                    return fakeItem((int) args[0]);
                default:
                    if (!answers.containsKey(method.getName())) {
                        throw new AssertionError("unexpected call: " + method);
                    }
                    return answers.get(method.getName());
            }
        }));
    }

    private static ItemComposition fakeItem(int itemId) {
        return (ItemComposition) Proxy.newProxyInstance(ItemComposition.class.getClassLoader(),
                new Class<?>[]{ItemComposition.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getId":
                            return itemId;
                        case "getNote":
                            return -1;
                        default:
                            throw new AssertionError("unexpected call: " + method);
                    }
                });
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
