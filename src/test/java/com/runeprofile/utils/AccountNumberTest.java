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

    // Every player of a private server has 0, and would share one profile
    @Test
    public void zeroIsNoAccount() {
        assertNull(AccountHash.getHashed(clientWith(0)));
        assertEquals(false, PlayerState.isValidPlayerState(clientWith(0)));
    }

    @Test
    public void anythingElseIsAnAccount() {
        for (long accountHash : new long[]{1, -2, 123456789L, Long.MIN_VALUE}) {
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
