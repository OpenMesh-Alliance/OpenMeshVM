package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class StoreAllocatorTest {

    @Test
    void sizeClassesArePowersOfTwoStartingAtSixtyFour() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);

        assertEquals(64, allocator.allocate(1).capacity());
        assertEquals(64, allocator.allocate(63).capacity());
        assertEquals(64, allocator.allocate(64).capacity());
        assertEquals(128, allocator.allocate(65).capacity());
        assertEquals(128, allocator.allocate(128).capacity());
        assertEquals(256, allocator.allocate(129).capacity());
    }

    @Test
    void allocateReturnsTheRequestedUsedLength() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);

        OffHeapBuffer buffer = allocator.allocate(100);

        assertEquals(128, buffer.capacity());
        assertEquals(100, buffer.used());
        assertTrue(buffer.isOffHeap());
    }

    @Test
    void reusedBlocksAreZeroed() {
        StoreAllocator allocator = new StoreAllocator(64);

        byte[] filler = new byte[64];
        Arrays.fill(filler, (byte) 0x7f);

        OffHeapBuffer first = allocator.allocate(64);
        first.write(0, filler);
        assertArrayEquals(filler, first.toByteArray());

        allocator.free(first);
        assertEquals(0, allocator.usedBytes());
        assertEquals(0, allocator.allocatedBuffers());

        // The freed 64-byte block is the only way to satisfy this under a 64-byte budget,
        // so a successful allocation proves the block was reused, and the zero fill proves
        // no previous bytes leaked.
        OffHeapBuffer second = allocator.allocate(64);
        assertArrayEquals(new byte[64], second.toByteArray());
        assertEquals(64, allocator.usedBytes());
    }

    @Test
    void allocateBeyondTheBudgetThrowsIllegalStateException() {
        StoreAllocator allocator = new StoreAllocator(128);

        allocator.allocate(64);
        allocator.allocate(64);

        assertThrows(IllegalStateException.class, () -> allocator.allocate(64));
        assertEquals(128, allocator.usedBytes());
    }

    @Test
    void budgetBytesIsExposed() {
        StoreAllocator allocator = new StoreAllocator(4096);

        assertEquals(4096, allocator.budgetBytes());
    }

    @Test
    void closeRejectsAllocateAndFree() {
        StoreAllocator allocator = new StoreAllocator(64);
        OffHeapBuffer buffer = allocator.allocate(64);
        allocator.close();

        assertEquals(0, allocator.usedBytes());
        assertEquals(0, allocator.allocatedBuffers());
        assertThrows(IllegalStateException.class, () -> allocator.allocate(64));
        assertThrows(IllegalStateException.class, () -> allocator.free(buffer));
    }

    @Test
    void allocateRejectsNonPositiveSizes() {
        StoreAllocator allocator = new StoreAllocator(64);

        assertThrows(IllegalArgumentException.class, () -> allocator.allocate(0));
        assertThrows(IllegalArgumentException.class, () -> allocator.allocate(-1));
    }
}
