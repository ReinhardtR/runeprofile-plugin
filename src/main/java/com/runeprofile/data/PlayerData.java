package com.runeprofile.data;

import lombok.Data;
import lombok.ToString;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

@Data
public class PlayerData {
    // Proves the profile is yours, so it must not end up in a shared log
    @ToString.Exclude
    private String id;
    private String username;
    private Integer accountType;

    @Nullable
    private PlayerClanData clan;

    @Nullable
    private String groupName;

    // gim_groupsize varbit, 0 outside Group Ironman
    private Integer gimGroupSize;

    // HC_MAIN varbit, 1 for a Hardcore Worlds character
    private Integer hardcoreMain;

    // skill name -> xp
    private Map<String, Integer> skills = new HashMap<>();

    // quest id -> quest state
    private Map<Integer, Integer> quests = new HashMap<>();

    // varp id -> raw 32-bit value, for those the manifest tracks. The server
    // reads achievement diaries, combat achievements and some kill counts from
    // these and the varbits.
    private Map<Integer, Integer> varps = new HashMap<>();

    // varbit id -> value
    private Map<Integer, Integer> varbits = new HashMap<>();

    // item id -> quantity
    private Map<Integer, Integer> items = new HashMap<>();

    // item id -> quantity obtained since the last sync, from the loot feed.
    // The server adds these to the stored quantity of items already obtained.
    private Map<Integer, Integer> itemDeltas = new HashMap<>();

    // Chat Commands boss key -> kill count
    private Map<String, Integer> killCounts = new HashMap<>();

    // Chat Commands boss key -> personal best in seconds
    private Map<String, Double> personalBests = new HashMap<>();
}
