package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ByteKeyTest {

    @Test
    void equalBytesAreEqualKeysWithEqualHashCodes() {
        ByteKey left = new ByteKey(new byte[] {1, 2, 3});
        ByteKey right = new ByteKey(new byte[] {1, 2, 3});

        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
        assertNotEquals(left, new ByteKey(new byte[] {1, 2, 4}));
        assertNotEquals(left, new ByteKey(new byte[] {1, 2}));
    }

    @Test
    void mutatingTheSourceArrayDoesNotChangeTheKey() {
        byte[] source = {1, 2, 3};
        ByteKey key = new ByteKey(source);
        int hash = key.hashCode();

        source[0] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, key.bytes());
        assertEquals(new ByteKey(new byte[] {1, 2, 3}), key);
        assertEquals(hash, key.hashCode());
    }

    @Test
    void bytesReturnsADefensiveCopy() {
        ByteKey key = new ByteKey(new byte[] {1, 2, 3});

        byte[] copy = key.bytes();
        copy[1] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, key.bytes());
    }

    @Test
    void keysOrderByUnsignedBytes() {
        ByteKey high = new ByteKey(new byte[] {(byte) 0x80});
        ByteKey low = new ByteKey(new byte[] {(byte) 0x7f});

        assertTrue(low.compareTo(high) < 0);
        assertTrue(high.compareTo(low) > 0);
        assertEquals(0, low.compareTo(new ByteKey(new byte[] {(byte) 0x7f})));
        assertTrue(new ByteKey(new byte[] {1}).compareTo(new ByteKey(new byte[] {1, 0})) < 0);
    }

    @Test
    void nullIsRejected() {
        assertThrows(NullPointerException.class, () -> new ByteKey(null));
    }
}
