package com.runeprofile.data;

import com.google.gson.JsonObject;
import com.runeprofile.diagnostics.ShadowMode;
import net.runelite.http.api.RuneLiteAPI;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ShadowModePayloadTest {
    @Test
    public void shadowModeIsTheDefault() {
        assertTrue(ShadowMode.ACTIVE);
    }

    // In shadow mode the deltas are set to null, which must leave the field out
    // of the request so the payload matches the released plugin's
    @Test
    public void nullItemDeltasAreLeftOutOfThePayload() {
        PlayerData data = new PlayerData();
        data.setItemDeltas(null);

        JsonObject json = RuneLiteAPI.GSON.toJsonTree(data).getAsJsonObject();

        assertFalse(json.has("itemDeltas"));
        assertTrue(json.has("items"));
    }
}
