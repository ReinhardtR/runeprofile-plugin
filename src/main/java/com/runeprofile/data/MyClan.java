package com.runeprofile.data;

import lombok.Data;

import javax.annotation.Nullable;
import java.util.List;

@Data
public class MyClan {
    // Only for who may manage it
    @Nullable
    private final Clan clan;
    // When a competition of the player starts or ends
    @Nullable
    private final List<String> syncTimes;
    // Nobody manages the clan, and RuneProfile wants to know who is in it
    private final boolean isListAsked;

    @Data
    public static class Clan {
        private final String name;
        private final String role;
    }
}
