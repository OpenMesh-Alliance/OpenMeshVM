package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CrdtRegisterTest {

    @Test
    void higherHlcWinsInBothDirections() {
        LwwRegister.Value older =
                new LwwRegister.Value(new byte[] {1}, new Hlc(1_000L, 0, "node-a"), false);
        LwwRegister.Value newer =
                new LwwRegister.Value(new byte[] {2}, new Hlc(1_001L, 0, "node-a"), false);

        assertEquals(newer, LwwRegister.merge(older, newer));
        assertEquals(newer, LwwRegister.merge(newer, older));
    }

    @Test
    void theLogicalPartAndNodeIdBreakTiesThroughTheHlc() {
        LwwRegister.Value first =
                new LwwRegister.Value(new byte[] {1}, new Hlc(1_000L, 1, "node-a"), false);
        LwwRegister.Value laterLogical =
                new LwwRegister.Value(new byte[] {2}, new Hlc(1_000L, 2, "node-a"), false);
        LwwRegister.Value laterNode =
                new LwwRegister.Value(new byte[] {3}, new Hlc(1_000L, 2, "node-b"), false);

        assertEquals(laterLogical, LwwRegister.merge(first, laterLogical));
        assertEquals(laterNode, LwwRegister.merge(laterLogical, laterNode));
    }

    @Test
    void aTombstoneWithAHigherHlcWins() {
        LwwRegister.Value live =
                new LwwRegister.Value(new byte[] {1}, new Hlc(1_000L, 0, "node-a"), false);
        LwwRegister.Value tombstone =
                new LwwRegister.Value(new byte[0], new Hlc(1_001L, 0, "node-a"), true);

        assertTrue(LwwRegister.merge(live, tombstone).tombstone());
        assertTrue(LwwRegister.merge(tombstone, live).tombstone());
        assertEquals(tombstone, LwwRegister.merge(tombstone, live));
    }

    @Test
    void anOlderTombstoneLosesToALiveValue() {
        LwwRegister.Value tombstone =
                new LwwRegister.Value(new byte[0], new Hlc(1_000L, 0, "node-a"), true);
        LwwRegister.Value live =
                new LwwRegister.Value(new byte[] {1}, new Hlc(1_001L, 0, "node-a"), false);

        assertFalse(LwwRegister.merge(tombstone, live).tombstone());
        assertEquals(live, LwwRegister.merge(live, tombstone));
    }

    @Test
    void equalHlcMergeIsIdempotent() {
        LwwRegister.Value value =
                new LwwRegister.Value(new byte[] {1, 2}, new Hlc(5L, 1, "node-a"), false);
        LwwRegister.Value same =
                new LwwRegister.Value(new byte[] {1, 2}, new Hlc(5L, 1, "node-a"), false);

        assertSame(value, LwwRegister.merge(value, value));
        assertEquals(value, LwwRegister.merge(value, same));
        assertEquals(value, LwwRegister.merge(same, value));
    }

    @Test
    void theValueCopiesItsBytesOnTheWayInAndOut() {
        byte[] source = {1, 2, 3};
        LwwRegister.Value value = new LwwRegister.Value(source, new Hlc(1L, 0, "node-a"), false);

        source[0] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, value.bytes());

        byte[] copy = value.bytes();
        copy[1] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, value.bytes());
    }

    @Test
    void encodeDecodeRoundTrips() {
        LwwRegister.Value[] values = {
                new LwwRegister.Value(new byte[0], new Hlc(0L, 0, "a"), true),
                new LwwRegister.Value(new byte[] {0, 1, -1},
                        new Hlc(1_700_000_000_000L, 42, "node-a"), false),
                new LwwRegister.Value("h\u00e4llo".getBytes(StandardCharsets.UTF_8),
                        new Hlc(Long.MAX_VALUE, Integer.MAX_VALUE, "node-\u00e4\u00f6\u00fc"),
                        true),
        };

        for (LwwRegister.Value value : values) {
            assertEquals(value, LwwRegister.decode(LwwRegister.encode(value)));
        }
    }

    @Test
    void decodeRejectsMalformedInput() {
        byte[] encoded = LwwRegister.encode(
                new LwwRegister.Value(new byte[] {1}, new Hlc(1L, 2, "node-a"), false));

        assertThrows(IllegalArgumentException.class, () -> LwwRegister.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> LwwRegister.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> LwwRegister.decode(Arrays.copyOf(encoded, encoded.length + 1)));

        byte[] badFlag = encoded.clone();
        badFlag[badFlag.length - 1] = 2;
        assertThrows(IllegalArgumentException.class, () -> LwwRegister.decode(badFlag));
    }

    @Test
    void nullComponentsAreRejected() {
        Hlc hlc = new Hlc(1L, 0, "node-a");
        LwwRegister.Value value = new LwwRegister.Value(new byte[0], hlc, false);

        assertThrows(NullPointerException.class,
                () -> new LwwRegister.Value(null, hlc, false));
        assertThrows(NullPointerException.class,
                () -> new LwwRegister.Value(new byte[0], null, false));
        assertThrows(NullPointerException.class, () -> LwwRegister.merge(null, value));
        assertThrows(NullPointerException.class, () -> LwwRegister.merge(value, null));
    }
}
