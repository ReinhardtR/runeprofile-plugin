package com.runeprofile.data;

import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanRank;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.clan.ClanTitle;
import org.junit.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PlayerClanDataTest {
    private static final ClanRank RECRUIT = new ClanRank(10);
    private static final LocalDate JOINED = LocalDate.of(2024, 3, 9);

    @Test
    public void readsTheClanOfThePlayer() {
        ClanSettings clan = clan(new ClanTitle(7, "Recruit"), member("Iron_Bob", RECRUIT), member("Big\u00a0Boss", ClanRank.OWNER));

        assertEquals(new PlayerClanData("Test Clan", 10, 7, "Recruit", "2024-03-09", "Big Boss"), PlayerClanData.of(clan, "Iron_Bob"));
    }

    @Test
    public void matchesNamesWhateverSpaceTheyUse() {
        for (String stored : new String[]{"Iron Bob", "Iron\u00a0Bob", "Iron_Bob", "Iron-Bob", "Iron\u2007Bob", "iron bob"}) {
            ClanSettings clan = clan(new ClanTitle(7, "Recruit"), member("Bob", RECRUIT), member(stored, ClanRank.OWNER));

            for (String name : new String[]{"Iron Bob", "Iron\u00a0Bob", "<img=22>Iron Bob"}) {
                PlayerClanData data = PlayerClanData.of(clan, name);
                assertNotNull(stored + " / " + name, data);
                assertEquals(ClanRank.OWNER.getRank(), data.getRank());
            }
        }
    }

    @Test
    public void keepsTheClanWhenTheRankHasNoTitle() {
        ClanSettings clan = clan(null, member("Bob", RECRUIT), member("Boss", ClanRank.OWNER));

        assertEquals(new PlayerClanData("Test Clan", 10, -1, "Member", "2024-03-09", "Boss"), PlayerClanData.of(clan, "Bob"));
        assertEquals("Owner", PlayerClanData.of(clan, "Boss").getTitle());
    }

    @Test
    public void isUnknownWhenThePlayerIsNotListed() {
        ClanSettings clan = clan(null, member(null, RECRUIT), member("Iron Bobby", RECRUIT));

        assertNull(PlayerClanData.of(clan, "Iron Bob"));
        assertNull(PlayerClanData.of(clan, null));
    }

    @Test
    public void leavesOutAMissingJoinDate() {
        ClanSettings clan = clan(null, member("Bob", RECRUIT, LocalDate.of(2002, 2, 27)));

        assertNull(PlayerClanData.of(clan, "Bob").getJoinedOn());
    }

    private static ClanMember member(String name, ClanRank rank) {
        return member(name, rank, JOINED);
    }

    private static ClanMember member(String name, ClanRank rank, LocalDate joined) {
        return new ClanMember() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public ClanRank getRank() {
                return rank;
            }

            @Override
            public LocalDate getJoinDate() {
                return joined;
            }
        };
    }

    private static ClanSettings clan(ClanTitle title, ClanMember... members) {
        return new ClanSettings() {
            @Override
            public String getName() {
                return "Test Clan";
            }

            @Override
            public List<ClanMember> getMembers() {
                return Arrays.asList(members);
            }

            @Override
            public ClanMember findMember(String name) {
                throw new AssertionError("only matches one kind of space");
            }

            @Override
            public ClanTitle titleForRank(ClanRank rank) {
                return title;
            }
        };
    }
}
