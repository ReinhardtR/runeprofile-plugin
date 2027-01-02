package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.ClanRoster;
import com.runeprofile.data.ClanSyncResult;
import com.runeprofile.data.MyClan;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanRank;
import net.runelite.api.clan.ClanSettings;
import net.runelite.client.eventbus.EventBus;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class ClanSyncServiceTest {
    private static final long HOUR = 60 * 60 * 1000;

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private final ClanSyncService service = new ClanSyncService();
    private final List<String> sent = new ArrayList<>();
    private final List<String> members = new ArrayList<>(Arrays.asList("Boss", "Bob"));
    private final List<String> checked = new ArrayList<>();
    private int asked;
    private long account = 1L << 40;
    private boolean isEnabled = true;
    private MyClan answer = new MyClan(new MyClan.Clan("Test Clan", "staff"), Collections.emptyList(), false);
    private CompletableFuture<MyClan> lateAnswer;
    private CompletableFuture<Void> checkAnswer = CompletableFuture.completedFuture(null);
    private CompletableFuture<ClanSyncResult> syncAnswer = CompletableFuture.completedFuture(new ClanSyncResult("applied", 1, 0, null));

    @Before
    public void setUp() throws Exception {
        set("scheduledExecutorService", executor);
        set("eventBus", new EventBus());
        set("config", fake(RuneProfileConfig.class, (proxy, method, args) -> isEnabled));
        set("client", fake(Client.class, this::inGame));
        set("apiClient", new RuneProfileApiClient() {
            @Override
            public CompletableFuture<MyClan> getMyClanAsync(String accountHash) {
                asked++;
                return lateAnswer == null ? CompletableFuture.completedFuture(answer) : lateAnswer;
            }

            @Override
            public CompletableFuture<Void> checkClanAsync(String accountHash, ClanRoster roster) {
                checked.add(roster.getMembers().size() + "");
                return checkAnswer;
            }

            @Override
            public CompletableFuture<ClanSyncResult> syncClanAsync(String accountHash, ClanRoster roster, boolean isAutomatic) {
                assertTrue(isAutomatic);
                sent.add(roster.getMembers().size() + "");
                return syncAnswer;
            }
        });
        set("lookFuture", executor.schedule(() -> {}, 1, TimeUnit.HOURS));
    }

    @After
    public void tearDown() {
        executor.shutdownNow();
    }

    @Test
    public void sendsTheListOnceUntilItChanges() throws Exception {
        look(3);
        assertEquals(Collections.singletonList("2"), sent);

        members.add("Alice");
        look(3);
        assertEquals("not within the hour", 1, sent.size());

        set("lastSentAt", System.currentTimeMillis() - HOUR);
        look(3);
        assertEquals(Arrays.asList("2", "3"), sent);

        set("lastSentAt", System.currentTimeMillis() - HOUR);
        look(3);
        assertEquals("nothing changed", 2, sent.size());
        assertEquals(1, asked);
    }

    @Test
    public void triesAgainAfterAnHourWhenItFailed() throws Exception {
        syncAnswer = new CompletableFuture<>();
        syncAnswer.completeExceptionally(new IllegalStateException("down"));
        look(3);
        assertEquals(1, sent.size());

        set("lastSentAt", System.currentTimeMillis() - HOUR);
        look(1);
        assertEquals(2, sent.size());
    }

    @Test
    public void sendsNothingForOthers() {
        answer = new MyClan(null, null, false);
        look(3);
        assertEquals(1, asked);

        answer = new MyClan(new MyClan.Clan("Another Clan", "staff"), null, false);
        account++;
        look(3);
        assertEquals(2, asked);

        isEnabled = false;
        account++;
        look(3);
        assertEquals(2, asked);
        assertEquals(Collections.emptyList(), sent);
    }

    @Test
    public void sendsTheListOnceWhenAskedForIt() throws Exception {
        answer = new MyClan(null, null, true);
        look(5);
        assertEquals(Collections.singletonList("2"), checked);
        assertEquals(Collections.emptyList(), sent);

        set("askedAt", 0L);
        look(5);
        assertEquals("asked again", 2, checked.size());

        answer = new MyClan(null, null, false);
        set("askedAt", 0L);
        look(5);
        assertEquals(2, checked.size());

        answer = new MyClan(null, null, true);
        isEnabled = false;
        account++;
        look(5);
        assertEquals("sharing is off", 2, checked.size());
    }

    @Test
    public void waitsForTheGameToLoadTheClan() {
        answer = new MyClan(null, null, true);
        List<String> loaded = new ArrayList<>(members);
        members.clear();
        look(3);
        assertEquals(Collections.emptyList(), checked);
        members.addAll(loaded);
        look(3);
        assertEquals(Collections.singletonList("2"), checked);
    }

    @Test
    public void sendsAListThatFailedWhenAskedAgain() throws Exception {
        answer = new MyClan(null, null, true);
        checkAnswer = new CompletableFuture<>();
        checkAnswer.completeExceptionally(new IllegalStateException("down"));
        look(5);
        assertEquals(1, checked.size());

        set("askedAt", 0L);
        look(5);
        assertEquals(2, checked.size());
    }

    @Test
    public void ignoresAnAnswerThatComesTooLate() {
        CompletableFuture<MyClan> forAnother = new CompletableFuture<>();
        lateAnswer = forAnother;
        look(1);
        account++;
        lateAnswer = new CompletableFuture<>();
        look(1);
        forAnother.complete(new MyClan(null, null, true));
        look(3);
        assertEquals("another account", Collections.emptyList(), checked);

        service.shutDown();
        lateAnswer.complete(new MyClan(null, null, true));
        look(3);
        assertEquals("turned off", Collections.emptyList(), checked);
    }

    @Test
    public void sendsNothingWhenTheAnswerDoesNotSayIt() {
        answer = new Gson().fromJson("{\"clan\":null,\"syncTimes\":[]}", MyClan.class);
        look(3);
        assertEquals(Collections.emptyList(), checked);

        answer = new Gson().fromJson("{\"clan\":null,\"isListAsked\":true,\"syncTimes\":[]}", MyClan.class);
        account++;
        look(3);
        assertEquals(1, checked.size());
    }

    @Test
    public void plansASyncForEachMomentOnce() throws Exception {
        String start = Instant.now().plusSeconds(600).toString();
        String end = Instant.now().plusSeconds(1200).toString();
        answer = new MyClan(null, Arrays.asList(start, end), false);
        look(1);
        Object first = planned().values().iterator().next();
        assertEquals(2, planned().size());

        set("askedAt", 0L);
        look(1);
        assertEquals(2, planned().size());
        assertTrue(planned().containsValue(first));

        answer = new MyClan(null, Collections.singletonList(end), false);
        set("askedAt", 0L);
        look(1);
        assertEquals(1, planned().size());

        account++;
        answer = new MyClan(null, null, false);
        look(1);
        assertEquals(0, planned().size());
    }

    private void look(int times) {
        for (int i = 0; i < times; i++) service.look();
    }

    private Object inGame(Object proxy, java.lang.reflect.Method method, Object[] args) {
        switch (method.getName()) {
            case "getGameState":
                return GameState.LOGGED_IN;
            case "getAccountHash":
                return account;
            case "getLocalPlayer":
                return fake(Player.class, (player, called, none) -> "Boss");
            case "getWorldType":
                return EnumSet.noneOf(net.runelite.api.WorldType.class);
            case "getClanSettings":
                return fake(ClanSettings.class, this::inClan);
            default:
                throw new AssertionError("unexpected call: " + method);
        }
    }

    private Object inClan(Object proxy, java.lang.reflect.Method method, Object[] args) {
        switch (method.getName()) {
            case "getName":
                return "Test Clan";
            case "titleForRank":
                return null;
            case "getMembers":
                List<ClanMember> all = new ArrayList<>();
                for (String name : members) {
                    all.add(fake(ClanMember.class, (member, called, none) -> {
                        switch (called.getName()) {
                            case "getName":
                                return name;
                            case "getRank":
                                return ClanRank.OWNER;
                            default:
                                return LocalDate.of(2024, 3, 9);
                        }
                    }));
                }
                return all;
            default:
                throw new AssertionError("unexpected call: " + method);
        }
    }

    private Map<?, ?> planned() throws Exception {
        Field field = ClanSyncService.class.getDeclaredField("profileSyncs");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(service);
    }

    private void set(String name, Object value) throws Exception {
        Field field = ClanSyncService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
