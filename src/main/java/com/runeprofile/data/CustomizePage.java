package com.runeprofile.data;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum CustomizePage {
    PROFILE("profile", "Customize Profile"),
    CLAN("clan", "Customize Clan");

    private final String key;
    private final String title;
}
