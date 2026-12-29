package com.runeprofile.data;

import lombok.Data;

import java.util.HashMap;
import java.util.Map;

@Data
public class BossRecords {
    // Chat Commands boss key -> kill count
    private Map<String, Integer> killCounts = new HashMap<>();

    // Chat Commands boss key -> personal best in seconds
    private Map<String, Double> personalBests = new HashMap<>();

    // The server reads kill counts from these too, see PlayerData
    private Map<Integer, Integer> varps = new HashMap<>();
    private Map<Integer, Integer> varbits = new HashMap<>();

    public boolean isEmpty() {
        return killCounts.isEmpty() && personalBests.isEmpty() && varps.isEmpty() && varbits.isEmpty();
    }
}
