package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PositionTest {

    private static final Comparator<byte[][]> BY_POSITION_THEN_ID = (a, b) -> {
        int byPosition = LseqPosition.compare(a[0], b[0]);
        return byPosition != 0 ? byPosition : Arrays.compareUnsigned(a[1], b[1]);
    };

    private static byte[] id(int i) {
        return new byte[] {(byte) (i >>> 24), (byte) (i >>> 16), (byte) (i >>> 8), (byte) i};
    }

    @Test
    void initialIsAValidSingleDigitPosition() {
        byte[] initial = LseqPosition.initial();
        assertEquals(1, initial.length);
        assertEquals((byte) 0x80, initial[0]);
        assertEquals(0, LseqPosition.compare(initial, initial));
    }

    @Test
    void successiveAppendsIncrease() {
        byte[] position = LseqPosition.initial();
        for (int i = 0; i < 100; i++) {
            byte[] next = LseqPosition.between(position, null);
            assertTrue(LseqPosition.compare(position, next) < 0,
                    "append " + i + " did not increase");
            position = next;
        }
    }

    @Test
    void betweenTwoPositionsSortsStrictlyBetween() {
        byte[] left = {100};
        byte[] right = {(byte) 200};
        byte[] mid = LseqPosition.between(left, right);
        assertTrue(LseqPosition.compare(left, mid) < 0);
        assertTrue(LseqPosition.compare(mid, right) < 0);

        byte[] left2 = {1, 0, 5};
        byte[] right2 = {1, 0, 9};
        byte[] mid2 = LseqPosition.between(left2, right2);
        assertTrue(LseqPosition.compare(left2, mid2) < 0);
        assertTrue(LseqPosition.compare(mid2, right2) < 0);
    }

    @Test
    void prependSortsBeforeTheFirst() {
        byte[] first = LseqPosition.initial();
        byte[] before = LseqPosition.between(null, first);
        assertTrue(LseqPosition.compare(before, first) < 0);

        byte[] before2 = LseqPosition.between(null, before);
        assertTrue(LseqPosition.compare(before2, before) < 0);
    }

    @Test
    void concurrentInsertsAtTheSameGapYieldDistinctIdentitiesInDeterministicOrder() {
        byte[] left = LseqPosition.initial();
        byte[] right = LseqPosition.between(left, null);

        List<byte[][]> identities = new ArrayList<>();
        Set<String> distinct = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            byte[] position = LseqPosition.between(left, right);
            byte[] elementId = id(i);
            identities.add(new byte[][] {position, elementId});
            distinct.add(HexFormat.of().formatHex(CollectionKeys.encodeMember(position, elementId)));
        }

        // the position is genuinely inside the gap
        assertTrue(LseqPosition.compare(left, identities.get(0)[0]) < 0);
        assertTrue(LseqPosition.compare(identities.get(0)[0], right) < 0);

        // 100 distinct element identities
        assertEquals(100, distinct.size(), "concurrent inserts must be distinct");

        // deterministic order: sorting twice yields the same strictly-increasing sequence
        List<byte[][]> sortedA = new ArrayList<>(identities);
        List<byte[][]> sortedB = new ArrayList<>(identities);
        sortedA.sort(BY_POSITION_THEN_ID);
        sortedB.sort(BY_POSITION_THEN_ID);

        for (int i = 0; i < 100; i++) {
            assertArrayEquals(sortedA.get(i)[0], sortedB.get(i)[0]);
            assertArrayEquals(sortedA.get(i)[1], sortedB.get(i)[1]);
        }
        for (int i = 1; i < 100; i++) {
            assertTrue(BY_POSITION_THEN_ID.compare(sortedA.get(i - 1), sortedA.get(i)) < 0,
                    "identities at " + (i - 1) + " and " + i + " are not strictly ordered");
        }
    }

    @Test
    void equalPositionsBreakTiesById() {
        byte[] position = LseqPosition.between(LseqPosition.initial(), null);
        byte[] idA = {0};
        byte[] idB = {1};

        assertTrue(BY_POSITION_THEN_ID.compare(
                new byte[][] {position, idA}, new byte[][] {position, idB}) < 0);
        assertTrue(BY_POSITION_THEN_ID.compare(
                new byte[][] {position, idB}, new byte[][] {position, idA}) > 0);
    }

    @Test
    void compareIsUnsignedLexicographic() {
        assertTrue(LseqPosition.compare(new byte[] {0}, new byte[] {(byte) 0x7f}) < 0);
        assertTrue(LseqPosition.compare(new byte[] {(byte) 0x80}, new byte[] {0x7f}) > 0);
        assertTrue(LseqPosition.compare(new byte[] {1}, new byte[] {1, 0}) < 0);
        assertEquals(0, LseqPosition.compare(new byte[0], new byte[0]));
        assertTrue(LseqPosition.compare(new byte[0], new byte[] {0}) < 0);
        assertTrue(LseqPosition.compare(new byte[] {0}, new byte[0]) > 0);
    }

    @Test
    void emptyAndMalformedInputsAreHandled() {
        byte[] mid = LseqPosition.between(new byte[0], new byte[] {(byte) 0x80});
        assertTrue(LseqPosition.compare(new byte[0], mid) < 0);
        assertTrue(LseqPosition.compare(mid, new byte[] {(byte) 0x80}) < 0);

        assertThrows(IllegalArgumentException.class,
                () -> LseqPosition.between(new byte[] {5}, new byte[] {5}));
        assertThrows(IllegalArgumentException.class,
                () -> LseqPosition.between(new byte[] {6}, new byte[] {5}));
        assertThrows(IllegalArgumentException.class,
                () -> LseqPosition.between(new byte[] {5}, new byte[0]));

        assertThrows(NullPointerException.class, () -> LseqPosition.compare(null, new byte[] {1}));
        assertThrows(NullPointerException.class, () -> LseqPosition.compare(new byte[] {1}, null));

        assertArrayEquals(LseqPosition.initial(), LseqPosition.between(null, null));
    }

    @Test
    void generatedPositionLeavesRoomOnBothSides() {
        byte[] left = LseqPosition.initial();
        byte[] right = LseqPosition.between(left, null);
        byte[] mid = LseqPosition.between(left, right);

        byte[] lower = LseqPosition.between(left, mid);
        byte[] upper = LseqPosition.between(mid, right);

        assertTrue(LseqPosition.compare(left, lower) < 0);
        assertTrue(LseqPosition.compare(lower, mid) < 0);
        assertTrue(LseqPosition.compare(mid, upper) < 0);
        assertTrue(LseqPosition.compare(upper, right) < 0);
    }

    @Test
    void prependIsUnbounded() {
        byte[] sentinel = new byte[] {0x00};
        byte[] position = LseqPosition.initial();
        for (int i = 0; i < 1000; i++) {
            byte[] before = LseqPosition.between(null, position);
            assertTrue(LseqPosition.compare(before, position) < 0,
                    "prepend " + i + " did not decrease");
            assertTrue(LseqPosition.compare(sentinel, before) < 0,
                    "prepend " + i + " did not stay above the head sentinel");
            position = before;
        }
    }

    @Test
    void prependThenAppendAndMiddleStillOrder() {
        byte[] position = LseqPosition.initial();
        for (int i = 0; i < 50; i++) {
            byte[] before = LseqPosition.between(null, position);
            assertTrue(LseqPosition.compare(before, position) < 0);
            position = before;
        }

        byte[] appended = LseqPosition.between(position, null);
        assertTrue(LseqPosition.compare(position, appended) < 0);

        byte[] middle = LseqPosition.between(position, appended);
        assertTrue(LseqPosition.compare(position, middle) < 0);
        assertTrue(LseqPosition.compare(middle, appended) < 0);

        byte[] appended2 = LseqPosition.between(appended, null);
        assertTrue(LseqPosition.compare(appended, appended2) < 0);
    }
}
