package org.openmesh.vm.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.memory.OffHeapAllocator;

class ActorStateTest {

    private OffHeapAllocator allocator;
    private ActorState state;

    @BeforeEach
    void setUp() {
        allocator = new OffHeapAllocator(256, 256);
        state = new ActorState(allocator.allocate());
    }

    @AfterEach
    void tearDown() {
        allocator.close();
    }

    @Test
    void isOffHeap() {
        assertTrue(state.isOffHeap());
    }

    @Test
    void roundTripsPrimitives() {
        state.writeLong(0, Long.MIN_VALUE);
        state.writeInt(8, 123456);
        state.writeByte(12, (byte) 0x7f);
        state.writeBytes(13, new byte[] {1, 2, 3});

        assertEquals(Long.MIN_VALUE, state.readLong(0));
        assertEquals(123456, state.readInt(8));
        assertEquals((byte) 0x7f, state.readByte(12));
        assertArrayEquals(new byte[] {1, 2, 3}, state.readBytes(13, 3));
        assertEquals(16, state.usedBytes());
    }

    @Test
    void exportsExactlyTheUsedRegion() {
        byte[] payload = {9, 8, 7, 6};
        state.writeBytes(4, payload);
        state.usedBytes(8);

        byte[] exported = state.toByteArray();

        assertArrayEquals(new byte[] {0, 0, 0, 0, 9, 8, 7, 6}, exported);
    }

    @Test
    void replaceWithPreservesBytesExactly() {
        byte[] snapshot = new byte[64];
        snapshot[0] = 1;
        snapshot[63] = 2;
        state.replaceWith(snapshot);

        assertArrayEquals(snapshot, state.toByteArray());
        assertEquals(64, state.usedBytes());
    }

    @Test
    void rejectsStatesLargerThanCapacity() {
        byte[] tooLarge = new byte[257];
        assertThrows(IllegalArgumentException.class, () -> state.replaceWith(tooLarge));
    }

    @Test
    void rejectsRangesThatWouldOverflowInt() {
        assertThrows(IndexOutOfBoundsException.class,
                () -> state.readBytes(1, Integer.MAX_VALUE));
        assertThrows(IndexOutOfBoundsException.class,
                () -> state.readBytes(Integer.MAX_VALUE, 1));
    }

    @Test
    void clearZeroesEverything() {
        state.writeLong(0, 99);
        state.clear();
        assertEquals(0, state.usedBytes());
        assertEquals(0L, state.readLong(0));
    }
}
