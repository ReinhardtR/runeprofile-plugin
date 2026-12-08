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
     */
    Set<Integer> collectionLogItemIds = Collections.emptySet();

    /**
     * Remote kill switch for reporting collection log quantity increases from
     * the loot feed. Defaults to false so a missing or older manifest leaves the
     * feature off.
     */
    boolean itemQuantityDeltasEnabled = false;

    /**
     * Remote switch for crediting new collection log items from the game's
     * "last obtained" varps. Defaults to false: until it is proven in a live
     * client the plugin only observes them.
     */
    boolean newItemVarpsEnabled = false;

    @Data
    public static class SpecialValuableDrop {
        int itemId = 0;
        int value = 0;
    }
}
