package com.runeprofile.data;

import lombok.Data;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanRank;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.clan.ClanTitle;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Everyone in the clan, as the game shows it in the clan settings.
 */
@Data
public class ClanRoster {
    private final String clanName;
    private final List<Member> members;
    private final Map<Integer, Title> titles;

    @Data
    public static class Member {
        private final String name;
        private final int rank;
        @Nullable
        private final String joinedOn;
    }

    @Data
    public static class Title {
        private final int icon;
        private final String title;
    }

    /** Null while the game is still loading the members. */
    public static @Nullable ClanRoster of(ClanSettings clan) {
        List<Member> members = new ArrayList<>();
        Map<Integer, Title> titles = new TreeMap<>();

        for (ClanMember member : clan.getMembers()) {
            ClanRank rank = member.getRank();
            // Without one of them this would say that they left
            if (member.getName() == null || rank == null) return null;

            members.add(new Member(PlayerClanData.cleanName(member.getName()), rank.getRank(), PlayerClanData.joinedOn(member)));
            titles.computeIfAbsent(rank.getRank(), (key) -> {
                ClanTitle title = clan.titleForRank(rank);
                return title == null
                        ? new Title(-1, PlayerClanData.defaultTitle(rank))
                        : new Title(title.getId(), title.getName());
            });
        }
        if (members.isEmpty() || clan.getName() == null) return null;

        // The same clan is always the same list
        members.sort(Comparator.comparing(Member::getName));
        return new ClanRoster(clan.getName(), members, titles);
    }
}
