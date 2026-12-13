package com.runeprofile.diagnostics;

/**
 * While this is on, the plugin behaves exactly like the released version: it
 * sends the same payloads at the same moments. The loot feed, the collection
 * log quantity tracking and the last-obtained item tracking still run, but
 * only observe and write to the diagnostics log.
 * <p>
 * Start the client with {@code -Druneprofile.newSystemsLive=true} to let the
 * new systems act instead.
 */
public final class ShadowMode {
    public static final boolean ACTIVE = !Boolean.getBoolean("runeprofile.newSystemsLive");

    private ShadowMode() {
    }
}
