package com.runeprofile.diagnostics;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The collection log's items and the pages each one is on, bundled so the
 * diagnostics can tell a log item from ordinary loot without the backend's
 * manifest. Generated from the website's collection log data; it is only read
 * by diagnostics code.
 */
public final class ClogItems {
    private static final Map<Integer, String> PAGES = load();

    private ClogItems() {
    }

    public static boolean isLogItem(int itemId) {
        return PAGES.containsKey(itemId);
    }

    /** The pages an item is on, "; " separated, or null when it is not a log item. */
    public static String pages(int itemId) {
        return PAGES.get(itemId);
    }

    public static Set<Integer> ids() {
        return PAGES.keySet();
    }

    private static Map<Integer, String> load() {
        Map<Integer, String> pages = new HashMap<>();
        try (InputStream stream = ClogItems.class.getResourceAsStream("/clog-items.tsv")) {
            if (stream == null) {
                return Collections.emptyMap();
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                if (parts.length >= 3) {
                    pages.put(Integer.parseInt(parts[0]), parts[2]);
                }
            }
        } catch (Exception e) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(pages);
    }
}
