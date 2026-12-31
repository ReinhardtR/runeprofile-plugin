package com.runeprofile;

import com.google.gson.Gson;
import com.runeprofile.data.PlayerData;
import okhttp3.OkHttpClient;
import org.junit.Test;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PluginVersionTest {
    @Test
    public void isTheReleasedVersion() throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("runelite-plugin.properties"))) {
            properties.load(reader);
        }

        assertEquals(properties.getProperty("version"), RuneProfileApiClient.PLUGIN_VERSION);
        assertTrue(Files.readString(Path.of("build.gradle"))
                .contains("\nversion = '" + RuneProfileApiClient.PLUGIN_VERSION + "'"));
    }

    @Test
    public void isSentWithEachRequest() throws Exception {
        AtomicReference<String> userAgent = new AtomicReference<>();
        OkHttpClient http = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    userAgent.set(chain.request().header("User-Agent"));
                    throw new IOException("not sent");
                })
                .build();
        RuneProfileApiClient api = new RuneProfileApiClient();
        set(api, "okHttpClient", http);
        set(api, "gson", new Gson());

        api.updateProfileAsync(new PlayerData(), "test").handle((result, ex) -> null).get(10, TimeUnit.SECONDS);
        http.dispatcher().executorService().shutdown();

        assertTrue(userAgent.get(), userAgent.get().endsWith(",Client:2.0.0,Plugin:" + RuneProfileApiClient.PLUGIN_VERSION));
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
