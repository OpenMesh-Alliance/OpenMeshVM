package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CrdtCounterTest {

    @Test
    void addAccumulatesSignedDeltasPerOrigin() {
        PnCounter counter = PnCounter.empty()
                .add("a", 3)
                .add("a", -1)
                .add("b", 2);

        assertEquals(4L, counter.value());
    }

    @Test
    void addReturnsANewCounterAndZeroIsANoOp() {
        PnCounter empty = PnCounter.empty();
        PnCounter one = empty.add("a", 1);

        assertNotSame(empty, one);
        assertEquals(0L, empty.value());
        assertEquals(1L, one.value());
        assertSame(one, one.add("a", 0));
    }

    @Test
    void mergeTakesThePerComponentMaximum() {
        PnCounter left = PnCounter.empty().add("a", 5).add("b", -2);
        PnCounter right = PnCounter.empty().add("a", 3).add("b", -6);

        assertEquals(-1L, left.merge(right).value());
        assertEquals(-1L, right.merge(left).value());
        assertEquals(5L, PnCounter.empty().add("a", 5)
                .merge(PnCounter.empty().add("a", 3)).value());
        assertEquals(-4L, PnCounter.empty().add("a", -4)
                .merge(PnCounter.empty().add("a", -1)).value());
    }

    @Test
    void mergeCombinesOriginsSeenByOnlyOneSide() {
        PnCounter left = PnCounter.empty().add("a", 3);
        PnCounter right = PnCounter.empty().add("b", -5);

        assertEquals(-2L, left.merge(right).value());
    }

    @Test
    void mergeIsIdempotentCommutativeAndAssociative() {
        PnCounter a = PnCounter.empty().add("a", 3).add("b", -1);
        PnCounter b = PnCounter.empty().add("a", 1).add("c", 4);
        PnCounter c = PnCounter.empty().add("b", -5);

        assertEquals(a, a.merge(a));
        assertEquals(a.merge(b), b.merge(a));
        assertEquals(a.merge(b).merge(c), a.merge(b.merge(c)));
    }

    @Test
    void encodeDecodeRoundTrips() {
        PnCounter[] values = {
                PnCounter.empty(),
                PnCounter.empty().add("a", 1).add("b", -2),
                PnCounter.empty()
                        .add("node-\u00e4\u00f6\u00fc", Long.MAX_VALUE)
                        .add("z", -Long.MAX_VALUE),
        };

        for (PnCounter value : values) {
            assertEquals(value, PnCounter.decode(value.encode()));
        }
    }

    @Test
    void decodeRejectsMalformedInput() {
        byte[] encoded = PnCounter.empty().add("a", 1).encode();

        assertThrows(IllegalArgumentException.class, () -> PnCounter.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> PnCounter.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> PnCounter.decode(Arrays.copyOf(encoded, encoded.length + 1)));
    }

    @Test
    void addRejectsBlankOversizedAndOverflowingInput() {
        assertThrows(IllegalArgumentException.class, () -> PnCounter.empty().add("", 1));
        assertThrows(IllegalArgumentException.class, () -> PnCounter.empty().add("   ", 1));
        assertThrows(IllegalArgumentException.class, () -> PnCounter.empty()
                .add("o".repeat(VersionVector.MAX_ORIGIN_KEY_BYTES + 1), 1));
        assertThrows(ArithmeticException.class,
                () -> PnCounter.empty().add("a", Long.MAX_VALUE).add("a", 1));
        assertThrows(ArithmeticException.class, () -> PnCounter.empty().add("a", Long.MIN_VALUE));
    }
}
