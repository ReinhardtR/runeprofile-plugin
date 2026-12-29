package com.runeprofile.autosync;

import com.runeprofile.data.Manifest;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out which pet the player just received. The game's pet message never
 * names it, so the name comes from whatever else the same drop prints or, when
 * nothing does, from the boss that was just killed.
 * <p>
 * Messages must have their tags removed. See docs/loot-tracking.md.
 */
class PetDropDetector {
    /** How long the messages and loot of one drop may be apart. */
    static final int MAX_WAIT_TICKS = 5;
    /** Loot lands with the pet message, so an older kill says nothing about it. */
    static final int MAX_KILL_AGE_TICKS = 1;

    private static final Pattern PET_MESSAGE = Pattern.compile(
            "You (?:have a funny feeling like you|feel something weird sneaking).*");
    private static final Pattern NAMED_DROP = Pattern.compile(
            "(?:Untradeable drop|New item added to your collection log): (.+)");
    private static final Pattern CLAN_BROADCAST = Pattern.compile(
            "(?:\\[[^]]*] ?)?(.+?) (?:has a funny feeling like .+ followed"
                    + "|feels something weird sneaking into .+ backpack"
                    + "|feels like .+ acquired something special): (.+?)(?: at .+)?\\.?");

    static final class PetDrop {
        /** Null when nothing gave the pet away. */
        @Nullable
        final Integer itemId;
        /** The game said it is a pet the player already has. */
        final boolean duplicate;

        PetDrop(@Nullable Integer itemId, boolean duplicate) {
            this.itemId = itemId;
            this.duplicate = duplicate;
        }
    }

    private boolean messageSeen;
    private boolean duplicate;
    private int ticksSinceMessage;

    private Integer namedPet;
    private int ticksSinceNamed;

    private final Set<Integer> killPets = new HashSet<>();
    private int ticksSinceKill;

    void onGameMessage(String message, List<Manifest.Pet> pets) {
        if (PET_MESSAGE.matcher(message).matches()) {
            messageSeen = true;
            duplicate = message.contains("would have been");
            ticksSinceMessage = 0;
            return;
        }

        Matcher named = NAMED_DROP.matcher(message);
        if (named.matches()) {
            setNamedPet(named.group(1), pets);
        }
    }

    /** Clanmates' pets are broadcast the same way, so the name has to match. */
    void onClanBroadcast(String message, String playerName, List<Manifest.Pet> pets) {
        Matcher broadcast = CLAN_BROADCAST.matcher(message);
        if (broadcast.matches() && normalizeName(broadcast.group(1)).equals(normalizeName(playerName))) {
            setNamedPet(broadcast.group(2), pets);
        }
    }

    void onNpcLoot(String npcName, List<Manifest.Pet> pets) {
        if (!messageSeen && ticksSinceKill > 0) {
            killPets.clear();
        }
        for (Manifest.Pet pet : pets) {
            if (pet.getNpcs().contains(npcName) && (!messageSeen || ticksSinceMessage <= MAX_KILL_AGE_TICKS)) {
                killPets.add(pet.getItemId());
                ticksSinceKill = 0;
            }
        }
    }

    /** The pet itself was seen, as when it lands in the backpack. */
    void onPetLooted(int itemId) {
        namedPet = itemId;
        ticksSinceNamed = 0;
    }

    /** @return the drop once it is clear which pet it is, or that nothing will tell */
    @Nullable
    PetDrop onTick() {
        if (messageSeen && (namedPet != null || ticksSinceMessage >= MAX_WAIT_TICKS)) {
            Integer itemId = namedPet;
            if (itemId == null && killPets.size() == 1) {
                itemId = killPets.iterator().next();
            }
            PetDrop drop = new PetDrop(itemId, duplicate);
            reset();
            return drop;
        }

        if (messageSeen) {
            ticksSinceMessage++;
            return null;
        }
        if (namedPet != null && ++ticksSinceNamed > MAX_WAIT_TICKS) {
            namedPet = null;
        }
        if (!killPets.isEmpty() && ++ticksSinceKill > MAX_KILL_AGE_TICKS) {
            killPets.clear();
        }
        return null;
    }

    void reset() {
        messageSeen = false;
        duplicate = false;
        ticksSinceMessage = 0;
        namedPet = null;
        ticksSinceNamed = 0;
        killPets.clear();
        ticksSinceKill = 0;
    }

    private void setNamedPet(String name, List<Manifest.Pet> pets) {
        for (Manifest.Pet pet : pets) {
            if (pet.getName().equalsIgnoreCase(name.trim())) {
                namedPet = pet.getItemId();
                ticksSinceNamed = 0;
                return;
            }
        }
    }

    private static String normalizeName(String name) {
        return name.replace('\u00A0', ' ').trim().toLowerCase();
    }
}
