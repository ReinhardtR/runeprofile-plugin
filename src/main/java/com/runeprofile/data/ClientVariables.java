package com.runeprofile.data;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Raw values of the client variables the manifest tracks. */
@Slf4j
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
            read(variables.varps, varp, client::getVarpValue);
        }
        for (int varbit : manifest.getTrackedVarbits()) {
            read(variables.varbits, varbit, client::getVarbitValue);
        }
        return variables;
    }

    /** The client throws for an id it does not know, which must not fail the whole sync. */
    private static void read(Map<Integer, Integer> values, int id, IntUnaryOperator reader) {
        try {
            values.put(id, reader.applyAsInt(id));
        } catch (Exception e) {
            log.debug("Unable to read client variable {}: {}", id, e.toString());
        }
    }
}
