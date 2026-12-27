package com.runeprofile.data;

import lombok.Data;
import net.runelite.api.Client;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/** Raw values of the client variables the manifest tracks. */
@Data
public class ClientVariables {
    // varp id -> value
    private final Map<Integer, Integer> varps = new HashMap<>();

    // varbit id -> value
    private final Map<Integer, Integer> varbits = new HashMap<>();

    /** Client thread only. Empty without a manifest: only that knows which to read. */
    public static ClientVariables read(Client client, @Nullable Manifest manifest) {
        ClientVariables variables = new ClientVariables();
        if (manifest == null) {
            return variables;
        }

        for (int varp : manifest.getTrackedVarps()) {
            variables.varps.put(varp, client.getVarpValue(varp));
        }
        for (int varbit : manifest.getTrackedVarbits()) {
            variables.varbits.put(varbit, client.getVarbitValue(varbit));
        }
        return variables;
    }
}
