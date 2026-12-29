package com.runeprofile.data;

import com.google.gson.Gson;
import net.runelite.api.Client;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class ClientVariablesTest {
    private static ClientVariables read(Manifest manifest, Map<String, Integer> values) {
        Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class[]{Client.class},
                (proxy, method, args) -> values.getOrDefault(method.getName() + args[0], 0));
        return ClientVariables.read(client, manifest);
    }

    private static Manifest manifest(String json) {
        return new Gson().fromJson(json, Manifest.class);
    }

    @Test
    public void readsWhatTheManifestTracks() {
        ClientVariables variables = read(manifest("{\"trackedVarps\":[4480,3116],\"trackedVarbits\":[11961]}"),
                Map.of("getVarpValue4480", 941, "getVarbitValue11961", 32, "getVarpValue1", 5));

        // 0 is sent too: what it means is up to the server
        assertEquals(Map.of(4480, 941, 3116, 0), variables.getVarps());
        assertEquals(Map.of(11961, 32), variables.getVarbits());
    }

    @Test
    public void readsNothingWithoutAList() {
        assertEquals(new ClientVariables(), read(null, Map.of()));
        assertEquals(new ClientVariables(), read(manifest("{\"version\":5}"), Map.of()));
    }

    // As the client does for an id its cache does not have
    @Test
    public void skipsWhatTheClientDoesNotKnow() {
        Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class[]{Client.class},
                (proxy, method, args) -> {
                    if ((int) args[0] == 99999) {
                        throw new IndexOutOfBoundsException("unknown");
                    }
                    return 7;
                });
        ClientVariables variables = ClientVariables.read(client,
                manifest("{\"trackedVarps\":[99999,4480],\"trackedVarbits\":[99999,11961]}"));

        assertEquals(Map.of(4480, 7), variables.getVarps());
        assertEquals(Map.of(11961, 7), variables.getVarbits());
    }
}
