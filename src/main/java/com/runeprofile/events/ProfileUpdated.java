package com.runeprofile.events;

import lombok.Value;

/**
 * Posted after the profile has been successfully synced to RuneProfile.
 */
@Value
public class ProfileUpdated {
    String accountId;
    // The name it was synced with
    String username;
}
