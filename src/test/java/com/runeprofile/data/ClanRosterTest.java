package com.runeprofile.data;

import com.google.gson.Gson;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanRank;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.clan.ClanTitle;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class ClanRosterTest {
    private static final ClanRank RECRUIT = new ClanRank(10);

    @Test
    public void isWhatTheApiExpects() {
        ClanRoster roster = ClanRoster.of(clan(member("Iron\u00a0Bob", RECRUIT, 2024), member("<img=2>Boss", ClanRank.OWNER, 2002)));

        assertEquals("{\"clanName\":\"Test Clan\",\"members\":["
                + "{\"name\":\"Boss\",\"rank\":126},"
                + "{\"name\":\"Iron Bob\",\"rank\":10,\"joinedOn\":\"2024-03-09\"}],"
                + "\"titles\":{\"10\":{\"icon\":7,\"title\":\"Title 10\"},\"126\":{\"icon\":7,\"title\":\"Title 126\"}}}", new Gson().toJson(roster));
    }

    @Test
    public void isTheSameInAnyOrder() {
        ClanMember bob = member("Bob", RECRUIT, 2024);
        ClanMember boss = member("Boss", ClanRank.OWNER, 2024);

        assertEquals(ClanRoster.of(clan(bob, boss)), ClanRoster.of(clan(boss, bob)));
        assertNotEquals(ClanRoster.of(clan(bob, boss)), ClanRoster.of(clan(boss)));
        assertNotEquals(ClanRoster.of(clan(bob)), ClanRoster.of(clan(member("Bob", ClanRank.OWNER, 2024))));
    }

    @Test
    public void isNothingWhenSomeoneIsNotLoaded() {
        ClanMember boss = member("Boss", ClanRank.OWNER, 2024);

        assertNull(ClanRoster.of(clan()));
        assertNull(ClanRoster.of(clan(boss, member(null, RECRUIT, 2024))));
        assertNull(ClanRoster.of(clan(boss, member("Bob", null, 2024))));
    }

    @Test
    public void keepsThatSomeoneLostTheirName() {
        ClanRoster roster = ClanRoster.of(clan(member("#Player12345678", RECRUIT, 2024)));

        assertEquals("#Player12345678", roster.getMembers().get(0).getName());
    }

    private static ClanMember member(String name, ClanRank rank, int year) {
        return fake(ClanMember.class, name, rank, LocalDate.of(year, 3, 9));
    }

    private static ClanSettings clan(ClanMember... members) {
        List<ClanMember> all = Arrays.asList(members);
        return (ClanSettings) Proxy.newProxyInstance(ClanSettings.class.getClassLoader(), new Class<?>[]{ClanSettings.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return "Test Clan";
                case "getMembers":
                    return all;
                case "titleForRank":
                    return new ClanTitle(7, "Title " + ((ClanRank) args[0]).getRank());
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        });
    }

    private static <T> T fake(Class<T> type, String name, ClanRank rank, LocalDate joined) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return name;
                case "getRank":
                    return rank;
                case "getJoinDate":
                    return joined;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }
}
