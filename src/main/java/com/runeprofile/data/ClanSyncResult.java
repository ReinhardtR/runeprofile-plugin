package com.runeprofile.data;

import lombok.Data;

import javax.annotation.Nullable;

@Data
public class ClanSyncResult {
    private final String result;
    private final int leavers;
    private final int rankChanges;
    @Nullable
    private final String url;

    public String describe() {
        switch (String.valueOf(result)) {
            case "applied":
                return "Your clan is synced: " + count(leavers, "member") + " left and "
                        + count(rankChanges, "rank") + " changed.";
            case "waiting":
                return leavers == 0
                        ? "Your clan's list is on RuneProfile. Confirm it there to finish."
                        : count(leavers, "player") + " on RuneProfile "
                        + (leavers == 1 ? "isn't" : "aren't") + " in the clan anymore. Confirm the list there to remove them.";
            case "too_soon":
                return "Your clan was synced a moment ago. Try again later.";
            default:
                return "Your clan is already up to date.";
        }
    }

    private static String count(int amount, String what) {
        return amount + " " + what + (amount == 1 ? "" : "s");
    }
}
