package com.runeprofile.autosync;

import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;

public class ClueCompletionTest {
    private static final String MESSAGE = "You have completed 28 medium Treasure Trails.";

    @Test
    public void readsTheGamesOwnMessage() throws Exception {
        assertEquals(true, expectsReward(ChatMessageType.GAMEMESSAGE, MESSAGE));
        assertEquals(true, expectsReward(ChatMessageType.GAMEMESSAGE,
                "<col=3300ff>You have completed <col=ff0000>28</col> medium Treasure Trails</col>."));
    }

    @Test
    public void ignoresPlayersTypingIt() throws Exception {
        assertEquals(false, expectsReward(ChatMessageType.PUBLICCHAT, MESSAGE));
        assertEquals(false, expectsReward(ChatMessageType.CLAN_CHAT, MESSAGE));
    }

    private static boolean expectsReward(ChatMessageType type, String message) throws Exception {
        RewardContainerSubscriber subscriber = new RewardContainerSubscriber();
        Object client = Proxy.newProxyInstance(Client.class.getClassLoader(), new Class[]{Client.class},
                (proxy, method, args) -> 100);
        field("client").set(subscriber, client);
        field("diagnosticsLog").set(subscriber, new DiagnosticsLog());

        ChatMessage event = new ChatMessage();
        event.setType(type);
        event.setMessage(message);
        subscriber.onChatMessage(event);
        return field("expectingClueRewardUntilTick").getInt(subscriber) > 100;
    }

    private static Field field(String name) throws Exception {
        Field field = RewardContainerSubscriber.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
