package com.runeprofile.utils;

import net.runelite.api.Client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

public class AccountHash {
    /**
     * -1 is not logged in. 0 is what a private server gives all its players,
     * who would then share one profile.
     */
    public static boolean isAccount(long accountHash) {
        return accountHash != -1 && accountHash != 0;
    }

    public static String getHashed(Client client) {
        long accountHashLong = client.getAccountHash();

        if (!isAccount(accountHashLong)) {
            return null;
        }

        String accountHashString = String.valueOf(accountHashLong);

        MessageDigest digest;

        try {
            digest = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }

        byte[] hash = digest.digest(accountHashString.getBytes(StandardCharsets.UTF_8));

        return Base64.getEncoder().encodeToString(hash);
    }
}
