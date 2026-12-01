package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class VersionVectorTest {

    @Test
    void advanceAndContainsTrackPerOriginSequences() {
        VersionVector empty = VersionVector.empty();
        assertFalse(empty.contains("node-a", 1));
        assertEquals(0L, empty.seq("node-a"));

        VersionVector advanced = empty.advance("node-a", 1);

        assertEquals(1L, advanced.seq("node-a"));
        assertTrue(advanced.contains("node-a", 0));
        assertTrue(advanced.contains("node-a", 1));
        assertFalse(advanced.contains("node-a", 2));
        assertFalse(advanced.contains("node-b", 1));
    }

    @Test
    void advanceReturnsANewVectorAndNeverMovesBackwards() {
        VersionVector first = VersionVector.empty().advance("node-a", 1);
        VersionVector second = first.advance("node-a", 5);

        assertNotSame(first, second);
        assertEquals(1L, first.seq("node-a"));
        assertEquals(5L, second.seq("node-a"));
        assertEquals(5L, second.advance("node-a", 3).seq("node-a"));
    }

    @Test
    void mergeTakesThePerOriginMaximum() {
        VersionVector left = VersionVector.empty()
                .advance("node-a", 3)
                .advance("node-b", 1);
        VersionVector right = VersionVector.empty()
                .advance("node-a", 1)
                .advance("node-c", 4);

        VersionVector merged = left.merge(right);

        assertEquals(3L, merged.seq("node-a"));
        assertEquals(1L, merged.seq("node-b"));
        assertEquals(4L, merged.seq("node-c"));
        assertEquals(merged, right.merge(left));
    }

    @Test
    void dominatesRequiresEveryRemoteSequenceToBeCovered() {
        VersionVector local = VersionVector.empty()
                .advance("node-a", 3)
                .advance("node-b", 1);
        VersionVector older = VersionVector.empty()
                .advance("node-a", 2)
                .advance("node-b", 1);
        VersionVector newer = VersionVector.empty()
                .advance("node-a", 3)
                .advance("node-b", 2);

        assertTrue(local.dominates(older));
        assertTrue(local.dominates(local));
        assertFalse(local.dominates(newer));
        assertFalse(older.dominates(local));
    }

    @Test
    void anEmptyVectorDominatesNothingButItself() {
        VersionVector empty = VersionVector.empty();
        VersionVector some = VersionVector.empty().advance("node-a", 1);

        assertTrue(empty.dominates(empty));
        assertFalse(empty.dominates(some));
        assertTrue(some.dominates(empty));
    }

    @Test
    void encodeDecodeRoundTrips() {
        VersionVector[] values = {
                VersionVector.empty(),
                VersionVector.empty().advance("node-a", 1),
                VersionVector.empty()
                        .advance("node-a", Long.MAX_VALUE)
                        .advance("node-b-with-unicode-\u00e4\u00f6\u00fc", 42),
        };

        for (VersionVector value : values) {
            assertEquals(value, VersionVector.decode(value.encode()));
        }
    }

    @Test
    void decodeRejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> VersionVector.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> VersionVector.decode(new byte[3]));

        byte[] encoded = VersionVector.empty().advance("node-a", 1).encode();
        assertThrows(IllegalArgumentException.class,
                () -> VersionVector.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> VersionVector.decode(Arrays.copyOf(encoded, encoded.length + 1)));
    }

    @Test
    void entriesAreSortedByOrigin() {
        VersionVector vector = VersionVector.empty()
                .advance("node-c", 3)
                .advance("node-a", 1)
                .advance("node-b", 2);

        assertEquals(List.of("node-a", "node-b", "node-c"),
                List.copyOf(vector.entries().keySet()));
    }
}
