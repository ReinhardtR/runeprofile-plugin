package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.PlayerClanData;
import net.runelite.api.Client;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import static org.junit.Assert.*;

/** What a sync says about the clan while the game has no clan data. */
public class PlayerClanLoadingTest {
    private int status;
    private boolean includeClan = true;

    @Test
    public void isUnknownWhileTheGameIsStillLoadingIt() throws Exception {
        // 0 is what the game reports in the first seconds after a login or world hop
        for (int loading : new int[]{0, 2, 4}) {
            status = loading;
            assertNull("status " + loading, readClan());
        }
    }

    @Test
    public void isNoneWhenTheGameSaysThereIsNoClan() throws Exception {
        for (int noClan : new int[]{1, 3}) {
            status = noClan;
            assertEquals("status " + noClan, PlayerClanData.NONE, readClan());
        }
    }

    @Test
    public void isNoneWhenThePlayerDoesNotShareIt() throws Exception {
        includeClan = false;
        assertEquals(PlayerClanData.NONE, readClan());
    }

    private PlayerClanData readClan() throws Exception {
        PlayerDataService service = new PlayerDataService();
        set(service, "config", fake(RuneProfileConfig.class));
        set(service, "client", fake(Client.class));
        return service.getPlayerClanData(null);
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "includeClanData":
                    return includeClan;
                case "getClanSettings":
                    return null;
                case "getVarbitValue":
                    assertEquals(VarbitID.CLAN_AFFINITYSTATUS, args[0]);
                    return status;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private static void set(PlayerDataService service, String name, Object value) throws Exception {
        Field field = PlayerDataService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }
}
