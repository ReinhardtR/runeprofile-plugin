package com.runeprofile.autosync;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Plays random orders of drops, log reads and syncs against a stand-in for the
 * server, which applies a payload the way the API does. Whatever the order, the
 * server never has more of an item than the player.
 */
public class CollectionLogItemsRandomTest {
    private static final int ITEMS = 4;
    private static final int RUNS = 20_000;
    private static final int STEPS = 60;

    /** Without lost answers, viewed logs or loot in a read's own tick, nothing is missed either. */
    @Test
    public void everyDropIsCountedOnce() {
        for (int seed = 0; seed < RUNS; seed++) {
            new Run(seed, false).play();
        }
    }

    @Test
    public void nothingIsCountedTwiceWhateverGoesWrong() {
        for (int seed = 0; seed < RUNS; seed++) {
            new Run(seed, true).play();
        }
    }

    private static final class Run {
        private final Random random;
        private final int seed;
        private final boolean trouble;
        // A payload counts as a full log at 20 items; only those may lower a count
        private final boolean fullLog;

        private final CollectionLogItems items = new CollectionLogItems();
        private final Map<Integer, Integer> owned = new HashMap<>();
        private final Map<Integer, Integer> server = new HashMap<>();
        private final Map<Integer, Integer> transmitted = new HashMap<>();
        private CollectionLogItems.Payload inFlight;
        private long now = 1_000_000;
        private int tick = 1;

        Run(int seed, boolean trouble) {
            this.seed = seed;
            this.random = new Random(seed);
            this.trouble = trouble;
            this.fullLog = random.nextBoolean();
            for (int item = 0; item < ITEMS; item++) {
                owned.put(item, random.nextInt(3));
                if (owned.get(item) > 0) {
                    server.put(item, owned.get(item));
                }
            }
        }

        void play() {
            for (int step = 0; step < STEPS; step++) {
                step();
                server.forEach((item, quantity) -> assertTrue("seed " + seed + ": server has " + quantity
                        + " of item " + item + ", player has " + owned.get(item), quantity <= owned.get(item)));
            }

            if (!trouble) {
                finishRead();
                for (int sync = 0; sync < 3; sync++) {
                    finishSync(0);
                    inFlight = items.buildPayload();
                }
                finishSync(0);
                assertEquals("seed " + seed, false, items.hasUnsentChanges());
                owned.values().removeIf(quantity -> quantity == 0);
                assertEquals("seed " + seed, owned, server);
            }
        }

        private void step() {
            int item = random.nextInt(ITEMS);
            switch (random.nextInt(trouble ? 9 : 7)) {
                case 0:
                case 1:
                    drop(item);
                    break;
                case 2:
                    read(item);
                    break;
                case 3:
                    finishRead();
                    break;
                case 4:
                case 5:
                    if (inFlight == null) {
                        inFlight = items.buildPayload();
                    }
                    break;
                case 6:
                    finishSync(random.nextInt(trouble ? 3 : 2));
                    break;
                case 7:
                    items.clearTransmitted();
                    break;
                default:
                    items.onReadAborted();
                    transmitted.clear();
            }
            // Well past the time in which loot belongs to a newly listed item
            now += CollectionLogItems.NEW_ITEM_CHEST_WINDOW_MILLIS + 1;
            if (!trouble || random.nextInt(3) > 0) {
                tick++;
            }
        }

        private void drop(int item) {
            int quantity = 1 + random.nextInt(3);
            boolean isNew = owned.get(item) == 0;
            owned.merge(item, quantity, Integer::sum);
            boolean lootFirst = random.nextBoolean();
            if (isNew && !lootFirst) {
                items.creditNewItem(item, true, now);
            }
            items.addLoot(item, quantity, false, now, tick);
            if (isNew && lootFirst) {
                items.creditNewItem(item, true, now);
            }
        }

        private void read(int item) {
            transmitted.put(item, owned.get(item));
            items.onItemRead(item, owned.get(item), tick);
        }

        private void finishRead() {
            items.onTransmitted(new HashMap<>(transmitted));
            transmitted.clear();
        }

        /** @param outcome 0 saved, 1 refused, 2 saved or not but the answer was lost */
        private void finishSync(int outcome) {
            if (inFlight == null) {
                return;
            }
            if (outcome == 0 || (outcome == 2 && random.nextBoolean())) {
                save(inFlight);
            }
            if (outcome == 0) {
                items.onSyncSucceeded(inFlight);
            } else {
                items.onSyncFailed(inFlight, outcome == 2);
            }
            inFlight = null;
        }

        private void save(CollectionLogItems.Payload payload) {
            payload.items.forEach((item, quantity) ->
                    server.merge(item, quantity, (old, sent) -> fullLog ? sent : Math.max(old, sent)));
            payload.deltas.forEach((item, increase) -> {
                if (!payload.items.containsKey(item)) {
                    server.computeIfPresent(item, (id, old) -> old + increase);
                }
            });
        }
    }
}
