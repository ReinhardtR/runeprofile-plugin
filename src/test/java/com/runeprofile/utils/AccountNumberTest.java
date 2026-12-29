package com.runeprofile.utils;

import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.EnumSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class AccountNumberTest {
    @Test
    public void notLoggedInIsNoAccount() {
        assertNull(AccountHash.getHashed(clientWith(-1)));
        assertEquals(false, PlayerState.isValidPlayerState(clientWith(-1)));
    }

    // Private servers count up from 1, or give everyone 0
    @Test
    public void smallNumbersAreNoAccount() {
        for (long accountHash : new long[]{0, 1, -2, 20694528, (1L << 32) - 1}) {
            assertNull(AccountHash.getHashed(clientWith(accountHash)));
            assertEquals(false, PlayerState.isValidPlayerState(clientWith(accountHash)));
        }
    }

    @Test
    public void anythingElseIsAnAccount() {
        for (long accountHash : new long[]{1L << 32, -(1L << 32), Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertNotNull(AccountHash.getHashed(clientWith(accountHash)));
            assertEquals(true, PlayerState.isValidPlayerState(clientWith(accountHash)));
        }
    }

    private static Client clientWith(long accountHash) {
        return fake(Client.class, accountHash);
    }

    private static <T> T fake(Class<T> type, long accountHash) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getAccountHash":
                    return accountHash;
                case "getGameState":
                    return GameState.LOGGED_IN;
                case "getLocalPlayer":
                    return fake(Player.class, accountHash);
                case "getName":
                    return "Player";
                case "getWorldType":
                    return EnumSet.noneOf(WorldType.class);
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }
}
