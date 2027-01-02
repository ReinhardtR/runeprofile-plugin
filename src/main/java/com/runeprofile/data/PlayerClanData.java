package com.runeprofile.data;

import lombok.Data;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanRank;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.clan.ClanTitle;
import net.runelite.client.util.Text;

import javax.annotation.Nullable;
import java.time.LocalDate;
import java.util.Locale;

@Data
public class PlayerClanData {
    public static final PlayerClanData NONE = new PlayerClanData("", -1, -1, "", null, null);

    // RuneLite counts from 2002, so a missing join date comes out as a day in that year
    private static final LocalDate CLANS_RELEASED = LocalDate.of(2021, 5, 1);

    private final String name;
    private final int rank;
    private final int icon;
    private final String title;
    // Stays the same when the clan is renamed
    @Nullable
    private final String joinedOn;
    // Lets RuneProfile check who may manage the clan
    @Nullable
    private final String owner;

    public static @Nullable PlayerClanData of(ClanSettings clan, @Nullable String playerName) {
        ClanMember player = findMember(clan, playerName);
        if (player == null || player.getRank() == null) return null;

        ClanRank rank = player.getRank();
        ClanTitle title = clan.titleForRank(rank);

        return new PlayerClanData(
                clan.getName(),
                rank.getRank(),
                title == null ? -1 : title.getId(),
                title == null ? defaultTitle(rank) : title.getName(),
                joinedOn(player),
                findOwner(clan));
    }

    // ClanSettings.findMember only matches one kind of space, and no icon tags in the name
    private static @Nullable ClanMember findMember(ClanSettings clan, @Nullable String playerName) {
        if (playerName == null) return null;

        String key = nameKey(playerName);
        return clan.getMembers().stream()
                .filter(member -> member.getName() != null && nameKey(member.getName()).equals(key))
                .findFirst()
                .orElse(null);
    }

    private static @Nullable String findOwner(ClanSettings clan) {
        return clan.getMembers().stream()
                .filter(member -> member.getName() != null && ClanRank.OWNER.equals(member.getRank()))
                .map(member -> cleanName(member.getName()))
                .findFirst()
                .orElse(null);
    }

    // Someone who lost their name has one like "#Player1234", which nobody else can have
    static String cleanName(String name) {
        return Text.removeTags(name).replaceAll("[^A-Za-z0-9#_-]", " ").trim();
    }

    // Names hold letters, digits and separators, and the game treats every separator as the same
    private static String nameKey(String name) {
        return Text.removeTags(name).replaceAll("[^A-Za-z0-9]", " ").trim().toLowerCase(Locale.ROOT);
    }

    static @Nullable String joinedOn(ClanMember player) {
        LocalDate date = player.getJoinDate();
        return date == null || date.isBefore(CLANS_RELEASED) ? null : date.toString();
    }

    static String defaultTitle(ClanRank rank) {
        return ClanRank.OWNER.equals(rank) ? "Owner" : "Member";
    }
}
