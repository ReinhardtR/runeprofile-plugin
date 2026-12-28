package com.runeprofile.data;

import lombok.Data;

import javax.annotation.Nullable;

@Data
public class PlayerClanData {
    private final String name;
    private final int rank;
    private final int icon;
    private final String title;
    // Lets RuneProfile check who may manage the clan
    @Nullable
    private final String owner;
}
