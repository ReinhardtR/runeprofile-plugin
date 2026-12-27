package com.runeprofile.panels;

/**
 * Keeps track of loading data for the account that is played. Only the latest
 * fetch counts: an older one can be for the account played before this one.
 */
class FetchState {
    private int latest = 0;
    private boolean inFlight = false;
    private boolean loaded = false;

    /**
     * Returns the number of the new fetch, or 0 when none is needed.
     */
    synchronized int start(boolean force) {
        if (!force && (loaded || inFlight)) return 0;
        inFlight = true;
        return ++latest;
    }

    /**
     * Returns false for a fetch that is too old to do anything with.
     */
    synchronized boolean finish(int fetch, boolean isLoaded) {
        if (fetch != latest) return false;
        inFlight = false;
        loaded |= isLoaded;
        return true;
    }

    synchronized boolean isLoaded() {
        return loaded;
    }

    synchronized boolean isLatest(int fetch) {
        return fetch == latest;
    }

    /**
     * Loads again on the next start, and still takes the fetch that is running.
     */
    synchronized void markStale() {
        loaded = false;
    }

    /**
     * For another account: nothing that is loaded or loading counts anymore.
     */
    synchronized void reset() {
        latest++;
        inFlight = false;
        loaded = false;
    }
}
