package com.runeprofile.diagnostics;

import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Names for the ids the diagnostics log prints, read off RuneLite's gameval
 * constants by reflection so every var, inventory and interface is named
 * without a list to maintain. Only ever loaded in a development client.
 */
public final class GameValNames {
    private static final Map<Integer, String> VARBITS = namesOf(VarbitID.class);
    private static final Map<Integer, String> VARPS = namesOf(VarPlayerID.class);
    private static final Map<Integer, String> INVENTORIES = namesOf(InventoryID.class);
    private static final Map<Integer, String> INTERFACES = namesOf(InterfaceID.class);

    private GameValNames() {
    }

    public static String varbit(int id) {
        return name(VARBITS, id);
    }

    public static String varp(int id) {
        return name(VARPS, id);
    }

    public static String inventory(int id) {
        return name(INVENTORIES, id);
    }

    public static String interfaceGroup(int id) {
        return name(INTERFACES, id);
    }

    public static Map<Integer, String> varbits() {
        return VARBITS;
    }

    public static Map<Integer, String> varps() {
        return VARPS;
    }

    private static String name(Map<Integer, String> names, int id) {
        String name = names.get(id);
        return name != null ? name : "?";
    }

    /** Only the class's own int constants: nested classes hold component ids. */
    private static Map<Integer, String> namesOf(Class<?> type) {
        Map<Integer, String> names = new HashMap<>();
        try {
            for (Field field : type.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (!Modifier.isStatic(modifiers) || !Modifier.isPublic(modifiers) || field.getType() != int.class) {
                    continue;
                }
                names.putIfAbsent(field.getInt(null), field.getName());
            }
        } catch (Exception | LinkageError e) {
            // A missing name is only a cosmetic loss in the log
        }
        return Collections.unmodifiableMap(names);
    }
}
