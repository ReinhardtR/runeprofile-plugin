package com.runeprofile.autosync;

import net.runelite.api.GameState;
import org.junit.Test;

import static org.junit.Assert.*;

public class LoginLoadingTest {
    private final LoginLoading loading = new LoginLoading();

    @Test
    public void isDoneAFewTicksAfterLogin() {
        loading.onGameState(GameState.LOGGED_IN);
        tick(4);
        assertFalse(loading.isDone());
        tick(1);
        assertTrue(loading.isDone());
    }

    @Test
    public void startsOverAfterAWorldHop() {
        tick(5);
        loading.onGameState(GameState.HOPPING);
        loading.onGameState(GameState.LOADING);
        loading.onGameState(GameState.LOGGED_IN);
        assertFalse(loading.isDone());
        tick(5);
        assertTrue(loading.isDone());
    }

    @Test
    public void staysDoneWhenWalkingIntoANewArea() {
        tick(5);
        loading.onGameState(GameState.LOADING);
        loading.onGameState(GameState.LOGGED_IN);
        assertTrue(loading.isDone());
    }

    private void tick(int times) {
        for (int i = 0; i < times; i++) {
            loading.onGameTick();
        }
    }
}
