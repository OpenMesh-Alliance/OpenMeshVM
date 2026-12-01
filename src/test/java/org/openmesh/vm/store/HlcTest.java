package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class HlcTest {

    @Test
    void tickInTheSameMillisecondAdvancesTheLogicalPart() {
        Hlc first = Hlc.tick(null, 1_000L, "node-a");
        Hlc second = Hlc.tick(first, 1_000L, "node-a");

        assertEquals(1_000L, first.physicalMillis());
        assertEquals(0, first.logical());
        assertEquals(1_000L, second.physicalMillis());
        assertEquals(1, second.logical());
        assertTrue(second.compareTo(first) > 0);
    }

    @Test
    void tickAfterTheWallClockMovesBackwardsStillReturnsAGreaterHlc() {
        Hlc previous = new Hlc(2_000L, 5, "node-a");
        Hlc next = Hlc.tick(previous, 1_000L, "node-a");

        assertEquals(2_000L, next.physicalMillis());
        assertEquals(6, next.logical());
        assertTrue(next.compareTo(previous) > 0);
    }

    @Test
    void tickWhenTheWallClockAdvancesStartsANewLogicalSequence() {
        Hlc previous = new Hlc(1_000L, 7, "node-a");
        Hlc next = Hlc.tick(previous, 1_001L, "node-a");

        assertEquals(1_001L, next.physicalMillis());
        assertEquals(0, next.logical());
        assertTrue(next.compareTo(previous) > 0);
    }

    @Test
    void mergeReturnsTheMaximum() {
        Hlc lower = new Hlc(1_000L, 3, "node-a");
        Hlc higher = new Hlc(1_000L, 4, "node-a");

        assertEquals(higher, lower.merge(higher));
        assertEquals(higher, higher.merge(lower));
        assertEquals(higher, higher.merge(higher));
    }

    @Test
    void encodeDecodeRoundTrips() {
        Hlc[] values = {
                new Hlc(0L, 0, "a"),
                new Hlc(1_700_000_000_000L, 42, "node-a"),
                new Hlc(Long.MAX_VALUE, Integer.MAX_VALUE, "node-with-unicode-\u00e4\u00f6\u00fc"),
                new Hlc(Long.MIN_VALUE, Integer.MIN_VALUE, "z"),
        };

        for (Hlc value : values) {
            assertEquals(value, Hlc.decode(value.encode()));
        }
    }

    @Test
    void decodeRejectsTruncatedInput() {
        byte[] encoded = new Hlc(1L, 2, "node-a").encode();
        assertThrows(IllegalArgumentException.class, () -> Hlc.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> Hlc.decode(Arrays.copyOf(encoded, encoded.length - 1)));
    }

    @Test
    void differentNodeIdsBreakTiesDeterministically() {
        Hlc first = new Hlc(1_000L, 2, "node-a");
        Hlc second = new Hlc(1_000L, 2, "node-b");

        assertTrue(first.compareTo(second) < 0);
        assertTrue(second.compareTo(first) > 0);
        assertEquals(second, first.merge(second));
        assertEquals(second, second.merge(first));
    }

    @Test
    void nodeIdsAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> new Hlc(0L, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new Hlc(0L, 0, "   "));
        assertThrows(IllegalArgumentException.class,
                () -> new Hlc(0L, 0, "n".repeat(Hlc.MAX_NODE_ID_BYTES + 1)));
    }
}
