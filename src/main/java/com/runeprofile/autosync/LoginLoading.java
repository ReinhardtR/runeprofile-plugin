package com.runeprofile.autosync;

import net.runelite.api.GameState;

/**
 * Whether the game has sent the player's data after a login or world hop. Until
 * then variables read as 0 and the group and clan as missing, which a sync would
 * save over the real values.
 */
class LoginLoading {
    // Variables arrive before the first tick, the clan was seen to take about four
    private static final int TICKS = 8;

    private int ticks;

    void onGameState(GameState state) {
        if (!isInGame(state)) {
            reset();
        }
    }

    void reset() {
        ticks = 0;
    }

    void onGameTick() {
        if (ticks < TICKS) {
            ticks++;
        }
    }

    boolean isDone() {
        return ticks >= TICKS;
    }

    /** LOADING is also the state when walking into a new area. */
    static boolean isInGame(GameState state) {
        return state == GameState.LOGGED_IN || state == GameState.LOADING;
    }
}
