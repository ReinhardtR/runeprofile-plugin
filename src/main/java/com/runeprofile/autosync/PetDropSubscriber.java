package com.runeprofile.autosync;

import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.Manifest;
import com.runeprofile.events.ServerLootReceived;
import com.runeprofile.utils.DiagnosticsLog;
import com.runeprofile.utils.PlayerState;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.NPCComposition;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemStack;
import net.runelite.client.util.Text;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.Collections;
import java.util.List;

/**
 * Counts pets the player already had. They are not in any loot source, and the
 * collection log only announces the first one.
 * <p>
 * The server turns the increase into the pet activity. First pets are left to
 * {@link CollectionLastItemSubscriber}. See docs/loot-tracking.md.
 */
@Singleton
public class PetDropSubscriber {
    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private ManifestService manifestService;

    @Inject
    private PlayerDataService playerDataService;

    @Inject
    private AutoSyncScheduler autoSyncScheduler;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    private final PetDropDetector detector = new PetDropDetector();

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
        detector.reset();
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState gameState = event.getGameState();
        if (gameState == GameState.LOGIN_SCREEN || gameState == GameState.HOPPING) {
            detector.reset();
        }
    }

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        List<Manifest.Pet> pets = getPets();
        if (pets.isEmpty()) {
            return;
        }

        String message = Text.removeTags(event.getMessage());
        switch (event.getType()) {
            case GAMEMESSAGE:
                detector.onGameMessage(message, pets);
                break;
            case CLAN_MESSAGE:
            case CLAN_GUEST_MESSAGE:
            case CLAN_GIM_MESSAGE:
                if (client.getLocalPlayer() != null && client.getLocalPlayer().getName() != null) {
                    detector.onClanBroadcast(message, client.getLocalPlayer().getName(), pets);
                }
                break;
            default:
                return;
        }

        if (diagnosticsLog.isEnabled() && (message.contains("funny feeling") || message.contains("something weird")
                || message.contains("something special") || message.startsWith("Untradeable drop"))) {
            diagnosticsLog.write("PET", event.getType() + ": " + message);
        }
    }

    @Subscribe
    public void onServerLootReceived(ServerLootReceived event) {
        for (ItemStack item : event.getItems()) {
            if (isPet(manifestService.getManifest(), item.getId())) {
                detector.onPetLooted(item.getId());
            }
        }

        if (event.getSourceType() != ServerLootReceived.SourceType.NPC) {
            return;
        }
        NPCComposition npc = client.getNpcDefinition(event.getSourceId());
        if (npc != null && npc.getName() != null) {
            detector.onNpcLoot(npc.getName(), getPets());
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        PetDropDetector.PetDrop drop = detector.onTick();
        if (drop == null || !config.autosyncProfile() || !PlayerState.isValidPlayerState(client)) {
            return;
        }

        if (drop.itemId == null) {
            diagnosticsLog.write("PET", "not counted: nothing named it, duplicate=" + drop.duplicate);
            if (drop.duplicate) {
                client.addChatMessage(ChatMessageType.CONSOLE, "RuneProfile",
                        "RuneProfile couldn't tell which pet you got. Turn on the game setting "
                                + "'Untradeable loot notifications' to have duplicate pets posted. "
                                + "Open your collection log to update the count.", "RuneProfile");
            }
            return;
        }

        // Without the duplicate message it is a first pet, or one that was lost
        // and obtained again, which the log counts but does not list as new
        if (!drop.duplicate && playerDataService.isJustListedAsNew(drop.itemId)) {
            diagnosticsLog.write("PET", "first pet " + drop.itemId + ", left to the last-obtained list");
            return;
        }

        int increase = playerDataService.addLoot(drop.itemId, 1, false);
        diagnosticsLog.write("PET", "counted " + drop.itemId + " duplicate=" + drop.duplicate
                + " increase=" + increase);
        if (increase > 0) {
            autoSyncScheduler.startRapidSync("pet-drop");
        }
    }

    /** Pets are counted here only, so loot that contains one must leave it out. */
    static boolean isPet(@Nullable Manifest manifest, int itemId) {
        return manifest != null && manifest.getPets() != null
                && manifest.getPets().stream().anyMatch(pet -> pet.getItemId() == itemId);
    }

    private List<Manifest.Pet> getPets() {
        Manifest manifest = manifestService.getManifest();
        // An older manifest has no pets, which leaves this off
        return manifest != null && manifest.getPets() != null ? manifest.getPets() : Collections.emptyList();
    }
}
