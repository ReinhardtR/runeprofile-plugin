package com.runeprofile;

import com.google.gson.Gson;
import com.runeprofile.data.PlayerData;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * OkHttp sends a request again by itself when the connection breaks before the
 * answer. The server may have added the increases in it already.
 */
public class SyncResendTest {
    private final AtomicInteger received = new AtomicInteger();
    private final AtomicReference<String> answer = new AtomicReference<>();
    private ServerSocket server;
    private OkHttpClient http;

    @Before
    public void setUp() throws IOException {
        server = new ServerSocket(0);
        Thread thread = new Thread(this::serve);
        thread.setDaemon(true);
        thread.start();

        // Two addresses, as the API has: OkHttp tries the next one
        InetAddress first = InetAddress.getByAddress("first", new byte[]{127, 0, 0, 1});
        InetAddress second = InetAddress.getByName("::1");
        http = new OkHttpClient.Builder()
                .dns(host -> List.of(first, second))
                .addInterceptor(chain -> chain.proceed(chain.request().newBuilder()
                        .url(new HttpUrl.Builder().scheme("http").host("api.test").port(server.getLocalPort()).build())
                        .build()))
                .build();
    }

    @After
    public void tearDown() throws IOException {
        server.close();
        http.dispatcher().executorService().shutdown();
    }

    @Test
    public void aSyncIsNotSentTwiceWhenItsAnswerIsLost() throws Exception {
        try {
            api().updateProfileAsync(new PlayerData(), "test").get(10, TimeUnit.SECONDS);
            fail("the answer was lost");
        } catch (ExecutionException e) {
            assertTrue(RuneProfileApiClient.mayHaveArrived(e));
        }
        assertEquals(1, received.get());
    }

    @Test
    public void aSyncThatIsAnsweredSucceeds() throws Exception {
        answer.set("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}");

        assertNotNull(api().updateProfileAsync(new PlayerData(), "test").get(10, TimeUnit.SECONDS));
        assertEquals(1, received.get());
    }

    private RuneProfileApiClient api() throws ReflectiveOperationException {
        RuneProfileApiClient api = new RuneProfileApiClient();
        set(api, "okHttpClient", http);
        set(api, "gson", new Gson());
        return api;
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                InputStream in = socket.getInputStream();
                StringBuilder request = new StringBuilder();
                int next;
                while (!request.toString().endsWith("\"eventSource\":\"test\"}") && (next = in.read()) >= 0) {
                    request.append((char) next);
                }
                if (request.length() > 0) {
                    received.incrementAndGet();
                    if (answer.get() != null) {
                        socket.getOutputStream().write(answer.get().getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
