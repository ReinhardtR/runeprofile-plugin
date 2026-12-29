package com.runeprofile.autosync;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.runeprofile.autosync.CollectionLastItemSubscriber.isShift;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CollectionLastItemShiftTest {
    private static Map<Integer, Integer> list(int... ids) {
        Map<Integer, Integer> list = new LinkedHashMap<>();
        for (int id : ids) {
            list.put(id, 9000);
        }
        return list;
    }

    private static final Map<Integer, Integer> FULL = list(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);

    @Test
    public void newItemPushesTheOldestOff() {
        assertTrue(isShift(FULL, list(99, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), Collections.singletonList(99)));
    }

    @Test
    public void unchangedListIsAShiftOfNothing() {
        assertTrue(isShift(FULL, FULL, Collections.<Integer>emptyList()));
    }

    @Test
    public void shortListGrows() {
        assertTrue(isShift(list(1, 2), list(98, 99, 1, 2), Arrays.asList(98, 99)));
    }

    @Test
    public void partialListAfterAHopIsNot() {
        Map<Integer, Integer> partial = list(1, 2, 3);
        assertFalse(isShift(FULL, partial, Collections.<Integer>emptyList()));
        // The rest arriving must not look new
        List<Integer> rest = Arrays.asList(4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertFalse(isShift(partial, FULL, rest));
    }

    @Test
    public void emptiedListIsNot() {
        assertFalse(isShift(FULL, list(), Collections.<Integer>emptyList()));
    }

    @Test
    public void reorderedListIsNot() {
        assertFalse(isShift(FULL, list(2, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), Collections.<Integer>emptyList()));
    }
}
