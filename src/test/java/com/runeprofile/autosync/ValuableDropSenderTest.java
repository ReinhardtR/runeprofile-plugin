package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfileConfig;
import com.runeprofile.data.activities.ValuableDropActivity;
import com.runeprofile.utils.DiagnosticsLog;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.callback.ClientThread;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class ValuableDropSenderTest {
    private static final int LOST = -1;

    private final ValuableDropSender sender = new ValuableDropSender();
    private final Gson gson = new Gson();
    // What the server answers, the last one from then on
    private final Deque<Integer> answers = new ArrayDeque<>();
    private final BlockingQueue<JsonObject> requests = new LinkedBlockingQueue<>();
    private final BlockingQueue<Long> delays = new LinkedBlockingQueue<>();
    private final BlockingQueue<Runnable> scheduled = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private boolean trackDrops = true;
    private OkHttpClient http;

    @Before
    public void setUp() throws Exception {
        sender.startUp();
        http = new OkHttpClient.Builder().addInterceptor(chain -> {
            Buffer body = new Buffer();
            chain.request().body().writeTo(body);
            requests.add(gson.fromJson(body.readUtf8(), JsonObject.class));
            int status = answers.size() > 1 ? answers.pop() : answers.peek();
            if (status == LOST) {
                throw new IOException("unexpected end of stream");
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("")
                    .body(ResponseBody.create(MediaType.parse("application/json"), "{\"code\":\"X\",\"message\":\"answer " + status + "\"}"))
                    .build();
        }).build();

        RuneProfileApiClient api = new RuneProfileApiClient();
        set(RuneProfileApiClient.class, api, "okHttpClient", http);
        set(RuneProfileApiClient.class, api, "gson", gson);
        set(ValuableDropSender.class, sender, "runeProfileApiClient", api);
        set(ValuableDropSender.class, sender, "client", fake(Client.class));
        set(ValuableDropSender.class, sender, "scheduledExecutorService", fake(ScheduledExecutorService.class));
        set(ValuableDropSender.class, sender, "config", fake(RuneProfileConfig.class));
        set(ValuableDropSender.class, sender, "diagnosticsLog", new DiagnosticsLog());
        set(ValuableDropSender.class, sender, "clientThread", new ClientThread() {
            @Override
            public void invokeLater(Runnable task) {
                task.run();
            }
        });
    }

    @After
    public void tearDown() {
        http.dispatcher().executorService().shutdown();
    }

    @Test
    public void aDropWhoseAnswerIsLostIsSentAgainAsTheSameRequest() throws Exception {
        answers.addAll(List.of(LOST, 503, 200));
        send();

        JsonObject first = next(requests);
        assertEquals(2, first.getAsJsonArray("activities").size());
        assertEquals("account", first.get("id").getAsString());
        assertNotNull(first.get("requestId"));
        next(scheduled).run();
        assertEquals(first, next(requests));
        next(scheduled).run();
        assertEquals(first, next(requests));

        assertNothingFollows();
        assertEquals(0, messages.size());
    }

    @Test
    public void theNextDropIsAnotherRequest() throws Exception {
        answers.add(200);
        send();
        send();
        assertNotEquals(next(requests).get("requestId"), next(requests).get("requestId"));
    }

    @Test
    public void aDropTheServerTurnsDownIsNotSentAgain() throws Exception {
        answers.add(403);
        send();
        assertEquals("answer 403", next(messages));
        assertEquals(1, requests.size());
        assertNothingFollows();
    }

    @Test
    public void givesUpAfterTheLastDelay() throws Exception {
        answers.add(LOST);
        send();
        List<Long> waited = new ArrayList<>();
        for (int ignored : ValuableDropSender.RETRY_DELAYS_SECONDS) {
            next(scheduled).run();
            waited.add(next(delays));
        }
        assertEquals("Failed to add a valuable drop.", next(messages));
        assertEquals(List.of(5L, 30L, 120L, 600L, 1800L), waited);
        assertEquals(6, requests.size());
        assertNothingFollows();
    }

    @Test
    public void nothingIsSentAgainOnceTrackingOrThePluginIsOff() throws Exception {
        answers.add(LOST);
        send();
        send();
        next(requests);
        next(requests);
        trackDrops = false;
        next(scheduled).run();
        trackDrops = true;
        sender.shutDown();
        next(scheduled).run();
        assertNull(requests.poll(300, TimeUnit.MILLISECONDS));
    }

    private void send() {
        ValuableDropActivity drop = new ValuableDropActivity(new ValuableDropActivity.Data(24777, 5_000_000));
        sender.send("account", List.of(drop, drop));
    }

    private static <T> T next(BlockingQueue<T> queue) throws InterruptedException {
        T next = queue.poll(10, TimeUnit.SECONDS);
        assertNotNull("nothing came", next);
        return next;
    }

    private void assertNothingFollows() throws InterruptedException {
        assertNull(scheduled.poll(300, TimeUnit.MILLISECONDS));
    }

    private <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "schedule":
                    delays.add(((TimeUnit) args[2]).toSeconds((Long) args[1]));
                    scheduled.add((Runnable) args[0]);
                    return null;
                case "autosyncProfile":
                    return true;
                case "trackValuableDrops":
                    return trackDrops;
                case "getGameState":
                    return GameState.LOGGED_IN;
                case "addChatMessage":
                    messages.add((String) args[2]);
                    return null;
                default:
                    throw new AssertionError("unexpected call: " + method);
            }
        }));
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
