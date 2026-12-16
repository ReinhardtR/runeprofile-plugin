package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.*;
import com.runeprofile.diagnostics.ShadowMode;
import com.runeprofile.events.ProfileDeleted;
import com.runeprofile.modelexporter.GlbExporter;
import com.runeprofile.utils.AccountHash;
import com.runeprofile.utils.DiagnosticsLog;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.clan.*;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.RuneScapeProfileChanged;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Singleton
public class PlayerDataService {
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

    // Clog items are not available through the client API, so we store them manually on clog open or item collection.
    // See: CollectionLogWidgetSubscriber and CollectionNotificationSubscriber
    private final Map<Integer, Integer> clogItems = new ConcurrentHashMap<>();

    // Items the collection log announced as newly obtained, kept apart from the
    // quantities above because a pending delta for one of these is the amount
    // obtained rather than an increase on top of an earlier count.
    // See: CollectionNotificationSubscriber
    private final Set<Integer> newItemIds = ConcurrentHashMap.newKeySet();

    // Quantity increases seen since the last successful sync, keyed by item id.
    // See: ClogQuantitySubscriber
    private final Map<Integer, Integer> pendingItemDeltas = new ConcurrentHashMap<>();

    // Diagnostics only: the quantities the last full collection log transmit
    // reported, which loot seen since is measured against.
    private final Map<Integer, Integer> lastTransmitItems = new ConcurrentHashMap<>();

    // items sent by this session's syncs
    private final Map<Integer, Integer> syncedItems = new ConcurrentHashMap<>();

    public void startUp() {
        eventBus.register(this);
    }

    public void shutDown() {
        eventBus.unregister(this);
    }

    public void reset() {
        clearItems();
        if (!ShadowMode.ACTIVE) {
            pendingItemDeltas.clear();
        }
    }

    @Subscribe
    public void onRuneScapeProfileChanged(RuneScapeProfileChanged event) {
        log.debug("RuneScape Profile changed to {}, resetting player data service", event.getNewProfile());
        reset();
        syncedItems.clear();
        pendingItemDeltas.clear();
        lastTransmitItems.clear();
    }

    @Subscribe
    public void onProfileDeleted(ProfileDeleted event) {
        syncedItems.clear();
    }

    /** Records an authoritative quantity, as read from a collection log transmit. */
    public void storeItem(int itemId, int quantity) {
        if (quantity <= 0) return;
        clogItems.put(itemId, quantity);
    }

    /**
     * Records that the collection log announced an item as newly obtained. How
     * many were obtained comes from the loot feed if it saw the drop, so the
     * quantity is resolved when the payload is built.
     */
    public void storeNewItem(int itemId) {
        newItemIds.add(itemId);
    }

    public boolean hasUnsyncedItems() {
        for (Map.Entry<Integer, Integer> item : clogItems.entrySet()) {
            if (!item.getValue().equals(syncedItems.get(item.getKey()))) {
                return true;
            }
        }
        return false;
    }

    public void markItemsSynced(Map<Integer, Integer> items) {
        syncedItems.putAll(items);
    }

    /**
     * The server added these to its stored quantities, so the quantities this
     * session believes it holds move with them. Otherwise the next collection
     * log open would see a difference and sync numbers the server already has.
     */
    public void markItemDeltasSynced(Map<Integer, Integer> deltas) {
        for (Map.Entry<Integer, Integer> delta : deltas.entrySet()) {
            syncedItems.computeIfPresent(delta.getKey(), (id, quantity) -> quantity + delta.getValue());
        }
    }

    /** The quantities read from collection log transmits and not yet synced. */
    public Map<Integer, Integer> getStoredItems() {
        return new HashMap<>(clogItems);
    }

    /**
     * What this session expects the collection log to hold for each item it has
     * synced: the synced quantity plus increases still waiting to be sent.
     */
    public Map<Integer, Integer> getExpectedItems() {
        Map<Integer, Integer> expected = new HashMap<>(syncedItems);
        for (Map.Entry<Integer, Integer> delta : pendingItemDeltas.entrySet()) {
            expected.computeIfPresent(delta.getKey(), (id, quantity) -> quantity + delta.getValue());
        }
        return expected;
    }

    /** The quantities the previous full transmit reported; empty before the first one. */
    public Map<Integer, Integer> getLastTransmitItems() {
        return new HashMap<>(lastTransmitItems);
    }

    /** Diagnostics only: the baseline the next transmit is compared against. */
    public void setLastTransmitItems(Map<Integer, Integer> items) {
        lastTransmitItems.clear();
        lastTransmitItems.putAll(items);
    }

    public Map<Integer, Integer> getPendingItemDeltas() {
        return new HashMap<>(pendingItemDeltas);
    }

    public void clearItems() {
        clogItems.clear();
        newItemIds.clear();
    }

    /**
     * Called once a full collection log transmit has been stored. It reports an
     * authoritative quantity for every item, so anything pending is either
     * already included in it or would double count on top of it.
     */
    public void onCollectionLogTransmitted() {
        newItemIds.clear();
        pendingItemDeltas.clear();
    }

    /**
     * Records that {@code quantity} more of an item was obtained. Deltas are
     * relative, so they are summed until a sync consumes them.
     */
    public void addItemDelta(int itemId, int quantity) {
        if (quantity <= 0) return;
        pendingItemDeltas.merge(itemId, quantity, Integer::sum);
    }

    public int getPendingItemDeltaCount() {
        return pendingItemDeltas.size();
    }

    /**
     * Moves the pending deltas into the payload being built. They leave the
     * pending map immediately, so a sync starting while this one is in flight
     * cannot send them a second time — deltas are relative, so sending them
     * twice would double the count.
     */
    private Map<Integer, Integer> drainItemDeltas() {
        Map<Integer, Integer> drained = new HashMap<>();
        for (Integer itemId : new ArrayList<>(pendingItemDeltas.keySet())) {
            Integer quantity = pendingItemDeltas.remove(itemId);
            if (quantity != null) {
                drained.put(itemId, quantity);
            }
        }
        return drained;
    }

    /**
     * Returns deltas to the pending map after a failed sync, so the next one
     * carries them. Summed rather than replaced, in case more of the same item
     * was obtained while the request was in flight.
     */
    public void restoreItemDeltas(@Nullable PlayerData sentData) {
        if (sentData == null) {
            return;
        }

        for (Map.Entry<Integer, Integer> delta : sentData.getItemDeltas().entrySet()) {
            pendingItemDeltas.merge(delta.getKey(), delta.getValue(), Integer::sum);
        }
    }

    /**
     * Drops the stored clog items a successful sync consumed, leaving anything
     * recorded while that sync was in flight. Clearing outright would lose items
     * obtained during the request.
     */
    public void clearSentData(@Nullable PlayerData sentData) {
        if (sentData == null) {
            return;
        }

        for (Map.Entry<Integer, Integer> item : sentData.getItems().entrySet()) {
            // Leaves the entry alone if a newer quantity arrived meanwhile
            clogItems.remove(item.getKey(), item.getValue());
            newItemIds.remove(item.getKey());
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

    public CompletableFuture<PlayerData> getPlayerDataAsync() {
        CompletableFuture<PlayerData> playerDataFuture = new CompletableFuture<>();
        clientThread.invokeLater(() -> {
            // The future must always complete: a caller holding the sync lock
            // would otherwise never release it (e.g. logging out mid-build)
            if (ShadowMode.ACTIVE) {
                // As released: nothing is caught here
                playerDataFuture.complete(buildPlayerData());
                return;
            }

            try {
                playerDataFuture.complete(buildPlayerData());
            } catch (Exception e) {
                playerDataFuture.completeExceptionally(e);
            }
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
        collectCombatAchievementVarps(playerData, manifest);
        collectAchievementDiaryTiers(playerData);

        BossRecords bossRecords = bossRecordsService.collect();
        playerData.setKillCounts(bossRecords.getKillCounts());
        playerData.setPersonalBests(bossRecords.getPersonalBests());

        // Unlike the rest, clog items are accumulated as the player sees them
        // rather than read from the client here.
        collectItems(playerData);

        log.debug("Player Data: {}", playerData);
        return playerData;
    }

    /**
     * Resolves what is known about collection log items into the payload: a
     * pending delta means something different depending on where the stored
     * count came from, so it is never sent alongside one.
     * <p>
     * See docs/loot-tracking.md.
     */
    private void collectItems(PlayerData playerData) {
        if (ShadowMode.ACTIVE) {
            // Exactly what the released plugin sends: the stored quantities and
            // no deltas field at all (null is left out of the JSON)
            Map<Integer, Integer> released = new HashMap<>(clogItems);
            playerData.setItems(released);
            playerData.setItemDeltas(null);

            if (diagnosticsLog.isEnabled()) {
                diagnosticsLog.write("PAYLOAD", "as released: items=" + released.size()
                        + (released.size() <= 40 ? " items_sent=" + released : "")
                        + " | not sent, loot seen since the last transmit=" + pendingItemDeltas);
            }
            return;
        }

        Map<Integer, Integer> items = new HashMap<>(clogItems);
        Map<Integer, Integer> deltas = drainItemDeltas();
        StringBuilder resolved = diagnosticsLog.isEnabled() ? new StringBuilder() : null;
        int storedCount = items.size();
        int drainedCount = deltas.size();

        for (Integer newItemId : newItemIds) {
            if (items.containsKey(newItemId)) {
                // A transmit reported a real count for it, which outranks this
                continue;
            }

            Integer delta = deltas.remove(newItemId);
            int quantity = delta != null ? Math.max(1, delta) : 1;
            if (resolved != null) {
                resolved.append(" new:").append(newItemId).append('=').append(quantity)
                        .append(delta != null ? "(looted)" : "(no loot seen)");
            }
            items.put(newItemId, quantity);
            clogItems.put(newItemId, quantity);
        }

        for (Iterator<Map.Entry<Integer, Integer>> it = deltas.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Integer> delta = it.next();
            Integer known = items.get(delta.getKey());
            if (known == null) {
                continue;
            }

            int combined = known + delta.getValue();
            if (resolved != null) {
                resolved.append(" folded:").append(delta.getKey()).append('=').append(known)
                        .append('+').append(delta.getValue());
            }
            items.put(delta.getKey(), combined);
            // Stored as well, so a failed sync keeps the knowledge and a later
            // one does not fold the same delta onto a stale count
            clogItems.put(delta.getKey(), combined);
            it.remove();
        }

        playerData.setItems(items);
        playerData.setItemDeltas(deltas);

        if (resolved != null) {
            diagnosticsLog.write("PAYLOAD", "items=" + items.size() + " (stored=" + storedCount
                    + " new=" + newItemIds.size() + ") deltas_drained=" + drainedCount
                    + " deltas_sent=" + deltas + resolved
                    + (items.size() <= 40 ? " items_sent=" + items : ""));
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

    /** No-op without a manifest: the varps to read are only known from it. */
    private void collectCombatAchievementVarps(PlayerData playerData, @Nullable Manifest manifest) {
        if (manifest == null) return;

        for (int varpId : manifest.getCombatAchievementVarps()) {
            playerData.getCombatAchievementVarps().put(varpId, client.getVarpValue(varpId));
        }
    }

    private void collectAchievementDiaryTiers(PlayerData playerData) {
        for (AchievementDiary diary : AchievementDiary.values()) {
            int areaId = diary.getId();
            int[] completedCounts = diary.getTiersCompletedCount(client);
            for (int tierIndex = 0; tierIndex < completedCounts.length; tierIndex++) {
                playerData.getAchievementDiaryTiers()
                        .add(new AchievementDiaryTierData(areaId, tierIndex, completedCounts[tierIndex]));
            }
        }
    }

    public @Nullable PlayerClanData getPlayerClanData(Player player) {
        if (!config.includeClanData()) return new PlayerClanData("", -1, -1, "");

        ClanSettings clanSettings = client.getClanSettings();
        if (clanSettings == null) return new PlayerClanData("", -1, -1, ""); // not in a clan

        ClanMember member = clanSettings.findMember(player.getName());
        if (member == null) return null;

        ClanRank rank = member.getRank();
        if (rank == null) return null;

        ClanTitle title = clanSettings.titleForRank(rank);
        if (title == null) return null;

        return new PlayerClanData(clanSettings.getName(), rank.getRank(), title.getId(), title.getName());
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
