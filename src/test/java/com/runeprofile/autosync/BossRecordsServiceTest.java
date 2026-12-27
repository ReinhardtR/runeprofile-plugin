package com.runeprofile.autosync;

import com.google.gson.Gson;
import com.runeprofile.data.Manifest;
import net.runelite.api.Client;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class BossRecordsServiceTest {
    private static Manifest manifest(String json) {
        return new Gson().fromJson(json, Manifest.class);
    }

    private static Client client(Map<String, Integer> values) {
        return (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class[]{Client.class},
                (proxy, method, args) -> values.getOrDefault(method.getName() + args[0], 0));
    }

    @Test
    public void readsTheCountsTheManifestLists() {
        Manifest manifest = manifest("{\"killCountSources\":["
                + "{\"key\":\"mastering mixology\",\"varp\":4480},"
                + "{\"key\":\"gnome restaurant hard deliveries\",\"varbit\":11961},"
                + "{\"key\":\"not received yet\",\"varp\":1}]}");
        Client client = client(Map.of("getVarpValue4480", 941, "getVarbitValue11961", 32));

        assertEquals(Map.of("mastering mixology", 941, "gnome restaurant hard deliveries", 32),
                BossRecordsService.readFromClient(manifest.getKillCountSources(), client));
    }

    @Test
    public void anOlderManifestReadsNone() {
        assertTrue(manifest("{\"version\":5}").getKillCountSources().isEmpty());
    }
}
