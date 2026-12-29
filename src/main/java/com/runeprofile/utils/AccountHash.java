package com.runeprofile.utils;

import net.runelite.api.Client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

public class AccountHash {
    /**
     * Account numbers of the real game are random and use all 64 bits, so one
     * this small doesn't happen. Private servers count up from 1, or give all
     * their players 0, who would then share one profile.
     */
    private static final long SMALLEST_REAL = 1L << 32;

    /** Also not when nobody is logged in, which is -1. */
    public static boolean isAccount(long accountHash) {
        return accountHash >= SMALLEST_REAL || accountHash <= -SMALLEST_REAL;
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
