package com.runeprofile.autosync;

import com.runeprofile.data.BossRecords;
import com.runeprofile.data.Manifest;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.client.config.ConfigManager;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the kill counts and personal bests RuneLite's Chat Commands plugin
 * stores per profile, and the kill counts the manifest says the client holds.
 */
@Slf4j
@Singleton
public class BossRecordsService {
    private static final String KILL_COUNT_GROUP = "killcount";
    private static final String PERSONAL_BEST_GROUP = "personalbest";

    @Inject
    private ConfigManager configManager;

    @Inject
    private Client client;

    @Inject
    private ManifestService manifestService;

    /** Client thread only. */
    public BossRecords collect() {
        BossRecords records = new BossRecords();

        String profile = configManager.getRSProfileKey();
        if (profile == null) {
            return records;
        }

        for (String key : configManager.getRSProfileConfigurationKeys(KILL_COUNT_GROUP, profile, "")) {
            Integer killCount = read(KILL_COUNT_GROUP, profile, key, Integer.class);
            if (killCount != null && killCount > 0) {
                records.getKillCounts().put(key, killCount);
            }
        }

        for (String key : configManager.getRSProfileConfigurationKeys(PERSONAL_BEST_GROUP, profile, "")) {
            Double seconds = read(PERSONAL_BEST_GROUP, profile, key, Double.class);
            if (seconds != null && seconds > 0) {
                records.getPersonalBests().put(key, seconds);
            }
        }

        // Last, as the client's own count is never behind
        Manifest manifest = manifestService.getManifest();
        if (manifest != null) {
            records.getKillCounts().putAll(readFromClient(manifest.getKillCountSources(), client));
        }

        return records;
    }

    static Map<String, Integer> readFromClient(List<Manifest.KillCountSource> sources, Client client) {
        Map<String, Integer> killCounts = new HashMap<>();
        for (Manifest.KillCountSource source : sources) {
            int killCount = 0;
            if (source.getVarp() >= 0) {
                killCount = client.getVarpValue(source.getVarp());
            } else if (source.getVarbit() >= 0) {
                killCount = client.getVarbitValue(source.getVarbit());
            }
            // 0 can also mean the client has not received it yet
            if (killCount > 0) {
                killCounts.put(source.getKey(), killCount);
            }
        }
        return killCounts;
    }

    private <T> T read(String group, String profile, String key, Class<T> type) {
        try {
            return configManager.getConfiguration(group, profile, key, type);
        } catch (Exception e) {
            log.debug("Skipping unreadable {} entry {}", group, key, e);
            return null;
        }
    }
}
