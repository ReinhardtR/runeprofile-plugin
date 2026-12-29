package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.data.Manifest;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PetDropDetectorTest {
    private static final Integer VORKI = 21992;
    private static final Integer REX = 12645;
    private static final String DUPLICATE = "You have a funny feeling like you would have been followed...";
    private static final String FOLLOWED = "You have a funny feeling like you're being followed.";
    private static final String BACKPACK = "You feel something weird sneaking into your backpack.";

    // Parsed as the plugin does it, so the field names are covered too
    private static final List<Manifest.Pet> PETS = new Gson().fromJson("{\"pets\":["
            + "{\"itemId\":21992,\"name\":\"Vorki\",\"npcs\":[\"Vorkath\"]},"
            + "{\"itemId\":12645,\"name\":\"Pet Dagannoth Rex\",\"npcs\":[\"Dagannoth Rex\"]},"
            + "{\"itemId\":12644,\"name\":\"Pet Dagannoth Prime\",\"npcs\":[\"Dagannoth Prime\"]},"
            + "{\"itemId\":13322,\"name\":\"Beaver\",\"npcs\":[]}]}", Manifest.class).getPets();

    private final PetDropDetector detector = new PetDropDetector();

    private PetDropDetector.PetDrop waitForDrop() {
        for (int i = 0; i <= PetDropDetector.MAX_WAIT_TICKS; i++) {
            PetDropDetector.PetDrop drop = detector.onTick();
            if (drop != null) {
                return drop;
            }
        }
        return null;
    }

    @Test
    public void untradeableDropNamesTheDuplicate() {
        detector.onGameMessage(DUPLICATE, PETS);
        detector.onGameMessage("Untradeable drop: Vorki", PETS);

        PetDropDetector.PetDrop drop = detector.onTick();

        assertEquals(VORKI, drop.itemId);
        assertTrue(drop.duplicate);
        assertNull(waitForDrop());
    }

    @Test
    public void aPetInTheBackpackNamesItself() {
        detector.onPetLooted(VORKI);
        detector.onGameMessage(BACKPACK, PETS);

        PetDropDetector.PetDrop drop = detector.onTick();
        assertEquals(VORKI, drop.itemId);
        assertFalse(drop.duplicate);
        assertNull(waitForDrop());
    }

    @Test
    public void aPetInTheBackpackWithoutTheMessageIsNotADrop() {
        detector.onPetLooted(VORKI);
        assertNull(waitForDrop());
    }

    @Test
    public void theNameMayComeFirst() {
        detector.onGameMessage("Untradeable drop: Vorki", PETS);
        assertNull(detector.onTick());
        detector.onGameMessage(DUPLICATE, PETS);
        assertEquals(VORKI, detector.onTick().itemId);
    }

    @Test
    public void ownClanBroadcastNamesIt() {
        detector.onGameMessage(DUPLICATE, PETS);
        assertNull(detector.onTick());
        detector.onClanBroadcast(
                "[Test Clan] Iron-Man 1 has a funny feeling like he would have been followed: Vorki at 1,050 killcount.",
                "Iron-Man\u00A01", PETS);
        assertEquals(VORKI, detector.onTick().itemId);
    }

    @Test
    public void broadcastWithoutKillcountNamesIt() {
        detector.onGameMessage(DUPLICATE, PETS);
        detector.onClanBroadcast("pgn feels like she's acquired something special: Vorki", "pgn", PETS);
        assertEquals(VORKI, detector.onTick().itemId);
    }

    @Test
    public void aClanmatesPetIsNotOurs() {
        String broadcast = "Someone has a funny feeling like he would have been followed: Vorki at 50 killcount.";
        detector.onClanBroadcast(broadcast, "pgn", PETS);
        assertNull(waitForDrop());

        detector.onGameMessage(DUPLICATE, PETS);
        detector.onClanBroadcast(broadcast, "pgn", PETS);
        assertNull(waitForDrop().itemId);
    }

    @Test
    public void aPetThatFollowsOrGoesToTheBackpackIsNotCalledADuplicate() {
        for (String message : new String[]{FOLLOWED, BACKPACK}) {
            detector.onGameMessage(message, PETS);
            detector.onGameMessage("New item added to your collection log: Vorki", PETS);
            PetDropDetector.PetDrop drop = detector.onTick();
            assertEquals(VORKI, drop.itemId);
            assertFalse(drop.duplicate);
        }
    }

    @Test
    public void theBossJustKilledIsTheLastResort() {
        detector.onNpcLoot("Vorkath", PETS);
        detector.onGameMessage(DUPLICATE, PETS);
        assertEquals(VORKI, waitForDrop().itemId);

        // Loot can also arrive after the message
        detector.onGameMessage(DUPLICATE, PETS);
        detector.onNpcLoot("Vorkath", PETS);
        assertEquals(VORKI, waitForDrop().itemId);
    }

    @Test
    public void aNameOutranksTheBoss() {
        detector.onNpcLoot("Vorkath", PETS);
        detector.onGameMessage(DUPLICATE, PETS);
        detector.onGameMessage("Untradeable drop: Pet Dagannoth Rex", PETS);
        assertEquals(REX, detector.onTick().itemId);
    }

    @Test
    public void twoPossibleBossesAreNotGuessedBetween() {
        detector.onNpcLoot("Dagannoth Rex", PETS);
        detector.onNpcLoot("Dagannoth Prime", PETS);
        detector.onGameMessage(DUPLICATE, PETS);

        PetDropDetector.PetDrop drop = waitForDrop();

        assertNotNull(drop);
        assertNull(drop.itemId);
    }

    @Test
    public void anOlderOrLaterKillIsIgnored() {
        detector.onNpcLoot("Vorkath", PETS);
        for (int i = 0; i <= PetDropDetector.MAX_KILL_AGE_TICKS; i++) {
            detector.onTick();
        }
        detector.onGameMessage(DUPLICATE, PETS);
        for (int i = 0; i <= PetDropDetector.MAX_KILL_AGE_TICKS; i++) {
            detector.onTick();
        }
        detector.onNpcLoot("Vorkath", PETS);
        assertNull(waitForDrop().itemId);
    }

    @Test
    public void otherMessagesAreNotPets() {
        detector.onGameMessage("Untradeable drop: Dragon warhammer", PETS);
        detector.onGameMessage("You feel something is wrong.", PETS);
        detector.onNpcLoot("Vorkath", PETS);
        assertNull(waitForDrop());
    }
}
