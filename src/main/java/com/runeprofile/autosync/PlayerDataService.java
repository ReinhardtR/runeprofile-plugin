package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.*;
import com.runeprofile.events.ProfileDeleted;
import com.runeprofile.modelexporter.GlbExporter;
import com.runeprofile.utils.AccountHash;
import com.runeprofile.utils.DiagnosticsLog;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.clan.ClanID;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.RuneScapeProfileChanged;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Slf4j
@Singleton
public class PlayerDataService {
    // The game's clan tab shows "No current clan" for these when it has no clan data.
    // For other values it is connecting, fetching data or unavailable.
    private static final Set<Integer> NO_CLAN_STATUSES = Set.of(1, 3);

    @Inject
    private EventBus eventBus;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private Gson gson;

    @Inject
    private RuneProfileConfig config;

    @Inject
    private ManifestService manifestService;

    @Inject
    private BossRecordsService bossRecordsService;

    @Inject
    private DiagnosticsLog diagnosticsLog;

    // Clog items are not available through the client API, so they are kept as
    // the player sees them: transmits, new items and loot.
    private final CollectionLogItems items = new CollectionLogItems();

    private final LoginLoading loginLoading = new LoginLoading();

    // A sync waiting for a login to finish must not wait on after this
    private volatile boolean running;

    public void startUp() {
        running = true;
        eventBus.register(this);
    }

    public void shutDown() {
        running = false;
        eventBus.unregister(this);
        // Another account may be playing by the time the plugin is turned on again
        items.clear();
        loginLoading.reset();
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        loginLoading.onGameState(event.getGameState());
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        loginLoading.onGameTick();
    }

    @Subscribe
    public void onRuneScapeProfileChanged(RuneScapeProfileChanged event) {
        log.debug("RuneScape Profile changed to {}, resetting player data service", event.getNewProfile());
        items.clear();
    }

    @Subscribe
    public void onProfileDeleted(ProfileDeleted event) {
        items.clearSynced();
    }

    /** See {@link CollectionLogItems#onItemRead}. */
    public void onCollectionLogItemRead(int itemId, int quantity) {
        items.onItemRead(itemId, quantity, client.getTickCount());
    }

    /** See {@link CollectionLogItems#onReadAborted}. */
    public void onCollectionLogReadAborted() {
        items.onReadAborted();
    }

    /** A full transmit finished with these quantities. */
    public void onCollectionLogTransmitted(Map<Integer, Integer> transmitted) {
        items.onTransmitted(transmitted);
    }

    /** See {@link CollectionLogItems#creditNewItem}. */
    public void storeNewItem(int itemId, boolean lootMayFollow) {
        items.creditNewItem(itemId, lootMayFollow, System.currentTimeMillis());
    }

    /** See {@link CollectionLogItems#addLoot}. */
    public int addLoot(int itemId, int quantity, boolean fromChest) {
        return items.addLoot(itemId, quantity, fromChest, System.currentTimeMillis(), client.getTickCount());
    }

    /** See {@link CollectionLogItems#isJustListedAsNew}. */
    public boolean isJustListedAsNew(int itemId) {
        return items.isJustListedAsNew(itemId, System.currentTimeMillis());
    }

    /** See {@link CollectionLogItems#hasUnsentChanges}. */
    public boolean hasUnsentChanges() {
        return items.hasUnsentChanges();
    }

    public boolean hasUnsentNewItems() {
        return items.hasUnsentNewItems();
    }

    public boolean hasUnsyncedItems() {
        return items.hasUnsyncedItems();
    }

    public void clearItems() {
        items.clearTransmitted();
    }

    public Map<Integer, Integer> getPendingItemDeltas() {
        return items.pendingDeltas();
    }

    /** Diagnostics: what this session expects the log to hold. */
    public Map<Integer, Integer> getExpectedItems() {
        return items.expected();
    }

    public void onSyncSucceeded(@Nullable PlayerData sentData) {
        if (sentData != null) {
            items.onSyncSucceeded(new CollectionLogItems.Payload(sentData.getItems(), sentData.getItemDeltas()));
        }
    }

    /** See {@link CollectionLogItems#onSyncFailed}. */
    public void onSyncFailed(@Nullable PlayerData sentData, boolean mayHaveArrived) {
        if (sentData != null) {
            items.onSyncFailed(new CollectionLogItems.Payload(sentData.getItems(), sentData.getItemDeltas()), mayHaveArrived);
        }
    }

    public CompletableFuture<String> getAccountIdAsync() {
        CompletableFuture<String> accountIdFuture = new CompletableFuture<>();
        clientThread.invokeLater(() -> {
            String accountId = AccountHash.getHashed(client);
            accountIdFuture.complete(accountId);
        });
        return accountIdFuture;
    }

    /** Right after a login or world hop, waits until the game has sent the player's data. */
    public CompletableFuture<PlayerData> getPlayerDataAsync() {
        CompletableFuture<PlayerData> playerDataFuture = new CompletableFuture<>();
        clientThread.invokeLater(() -> {
            boolean isInGame = LoginLoading.isInGame(client.getGameState());
            if (isInGame && running && !loginLoading.isDone()) {
                return false; // runs again next frame
            }

            // The future must always complete: a caller holding the sync lock
            // would otherwise never release it (e.g. logging out mid-build)
            try {
                if (!isInGame || !running) {
                    throw new IllegalStateException("Player is not logged in, or the plugin was turned off");
                }
                playerDataFuture.complete(buildPlayerData());
            } catch (Exception e) {
                playerDataFuture.completeExceptionally(e);
            }
            return true;
        });
        return playerDataFuture;
    }

    private PlayerData buildPlayerData() {
        Manifest manifest = manifestService.getManifest();
        PlayerData playerData = new PlayerData();

        Player player = client.getLocalPlayer();

        playerData.setId(AccountHash.getHashed(client));
        playerData.setUsername(player.getName());
        playerData.setAccountType(client.getVarbitValue(VarbitID.IRONMAN));
        playerData.setClan(getPlayerClanData(player));
        playerData.setGroupName(getPlayerGroupName());
        playerData.setGimGroupSize(client.getVarbitValue(VarbitID.GIM_GROUPSIZE));
        playerData.setHardcoreMain(client.getVarbitValue(VarbitID.HC_MAIN));

        collectSkills(playerData);
        collectQuests(playerData, manifest);

        ClientVariables variables = ClientVariables.read(client, manifest);
        playerData.setVarps(variables.getVarps());
        playerData.setVarbits(variables.getVarbits());

        BossRecords bossRecords = bossRecordsService.collect();
        playerData.setKillCounts(bossRecords.getKillCounts());
        playerData.setPersonalBests(bossRecords.getPersonalBests());

        // Unlike the rest, clog items are accumulated as the player sees them
        // rather than read from the client here.
        collectItems(playerData);

        log.debug("Player Data: {}", playerData);
        return playerData;
    }

    private void collectItems(PlayerData playerData) {
        CollectionLogItems.Payload payload = items.buildPayload();
        playerData.setItems(payload.items);
        playerData.setItemDeltas(payload.deltas);

        if (diagnosticsLog.isEnabled()) {
            diagnosticsLog.write("PAYLOAD", "items=" + payload.items.size()
                    + (payload.items.size() <= 40 ? " " + payload.items : "")
                    + " deltas=" + payload.deltas);
        }
    }

    private void collectSkills(PlayerData playerData) {
        for (Skill skill : Skill.values()) {
            playerData.getSkills().put(skill.getName(), client.getSkillExperience(skill));
        }
    }

    /**
     * Records the state of every quest the manifest lists, falling back to RuneLite's Quest enum.
     */
    private void collectQuests(PlayerData playerData, @Nullable Manifest manifest) {
        int[] questIds = manifest != null && manifest.getQuestIds().length > 0
                ? manifest.getQuestIds()
                : Arrays.stream(Quest.values()).mapToInt(Quest::getId).toArray();

        for (int questId : questIds) {
            try {
                // What Quest#getState does internally: the script leaves the status on the int stack.
                client.runScript(ScriptID.QUEST_STATUS_GET, questId);
                playerData.getQuests().put(questId, fromQuestStatus(client.getIntStack()[0]));
            } catch (Exception e) {
                log.debug("Unable to read state of quest {}: {}", questId, e.toString());
            }
        }
    }

    /** Maps a QUEST_STATUS_GET result to RuneProfile's state encoding. */
    private static int fromQuestStatus(int status) {
        // Same mapping Quest#getState applies: 1 is not started, 2 is finished, and
        // every other value means the quest is underway.
        if (status == 1) return 0;
        if (status == 2) return 2;
        return 1;
    }

    // Null means "unknown", which leaves the clan on the profile as it is.
    public @Nullable PlayerClanData getPlayerClanData(Player player) {
        if (!config.includeClanData()) return PlayerClanData.NONE;

        ClanSettings clanSettings = client.getClanSettings();
        if (clanSettings == null) {
            int status = client.getVarbitValue(VarbitID.CLAN_AFFINITYSTATUS);
            return NO_CLAN_STATUSES.contains(status) ? PlayerClanData.NONE : null;
        }

        return PlayerClanData.of(clanSettings, player.getName());
    }

    public @Nullable String getPlayerGroupName() {
        ClanSettings clanSettings = client.getClanSettings(ClanID.GROUP_IRONMAN);
        if (clanSettings == null) return null;
        return clanSettings.getName();
    }

    public CompletableFuture<PlayerModelData> getPlayerModelDataAsync() {
        CompletableFuture<PlayerModelData> dataFuture = new CompletableFuture<>();
        clientThread.invokeLater(() -> {
            String accountHash = AccountHash.getHashed(client);

            Player player = client.getLocalPlayer();
            Model model = player != null ? player.getModel() : null;
            if (model == null) {
                dataFuture.completeExceptionally(new IllegalStateException("Player model is not available yet"));
                return;
            }

            byte[] modelBytes = null;
            try {
                modelBytes = GlbExporter.toBytes(gson, client, model, "player");
            } catch (IOException e) {
                dataFuture.completeExceptionally(e);
                return;
            }

            NPC pet = client.getFollower();
            Model petModel = pet != null ? pet.getModel() : null;

            byte[] petModelBytes = null;
            if (petModel != null) {
                try {
                    petModelBytes = GlbExporter.toBytes(gson, client, petModel, "pet");
                } catch (IOException e) {
                    dataFuture.completeExceptionally(e);
                    return;
                }
            }

            dataFuture.complete(new PlayerModelData(accountHash, modelBytes, petModelBytes));
        });
        return dataFuture;
    }
}
