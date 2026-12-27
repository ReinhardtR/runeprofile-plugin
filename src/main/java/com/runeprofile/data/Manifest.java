package com.runeprofile.data;

import lombok.Data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
public class Manifest {
    // Fields must not be final: a final primitive with a constant initializer is a
    // constant variable (JLS 4.12.4), so its getter compiles to the constant and
    // ignores the values Gson writes into the field.
    int version = -1;
    Map<String, List<String>> pages = new HashMap<>();
    int[] combatAchievementVarps = new int[0];

    /**
     * Quest ids to poll for state, regenerated from the game cache by the backend.
     * Lets new quests be tracked the day they release instead of waiting for them
     * to appear in RuneLite's Quest enum. Empty means "fall back to the enum".
     */
    int[] questIds = new int[0];

    /**
     * Minimum gp value for a drop to be recorded as valuable. Defaults to 0 so a
     * missing/old manifest never causes the plugin to record everything; callers
     * fall back to their own constant when this is unset.
     */
    int valuableDropThreshold = 0;

    /**
     * Items with a fixed value used instead of their GE price. Lets the backend
     * add tracked drops (vestiges, Araxxor pieces, ...) without a plugin update.
     */
    List<SpecialValuableDrop> specialValuableDrops = new ArrayList<>();

    /**
     * Every item id tracked by the collection log, used to filter looted items
     * down to the ones worth reporting a quantity change for. A set rather than
     * an array because every use is a membership test, one per looted item.
     * Empty in an older manifest, which turns quantity increases off.
     */
    Set<Integer> collectionLogItemIds = Collections.emptySet();

    /**
     * Pets, to name the ones the game does not. Empty in an older manifest,
     * which turns duplicate pets off.
     */
    List<Pet> pets = new ArrayList<>();

    @Data
    public static class Pet {
        int itemId = 0;
        String name = "";
        /** Npcs whose kill can only have given this pet. */
        List<String> npcs = new ArrayList<>();
    }

    /**
     * Kill counts to read from the client instead of from Chat Commands. Empty
     * in an older manifest, which reads none.
     */
    List<KillCountSource> killCountSources = new ArrayList<>();

    /** A varp or a varbit, and the key to report its value as. The unused id is -1. */
    @Data
    public static class KillCountSource {
        String key = "";
        int varp = -1;
        int varbit = -1;
    }

    @Data
    public static class SpecialValuableDrop {
        int itemId = 0;
        int value = 0;
    }
}
