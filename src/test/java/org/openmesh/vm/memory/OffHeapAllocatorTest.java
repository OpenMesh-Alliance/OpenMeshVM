package org.openmesh.vm.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OffHeapAllocatorTest {

    @Test
    void allocatesOffHeapBlocks() {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            assertTrue(block.isOffHeap(), "state must live outside the Java heap");
            block.writeLong(0, 42L);
            assertEquals(42L, block.readLong(0));
            allocator.free(block);
        }
    }

    @Test
    void reusesFreedBlocksAndResetsThem() {
        try (OffHeapAllocator allocator = new OffHeapAllocator(64, 256)) {
            OffHeapBlock first = allocator.allocate();
            first.writeLong(0, 7L);
            allocator.free(first);

            OffHeapBlock second = allocator.allocate();
            assertSame(first, second, "the free list should hand the block back");
            assertEquals(0L, second.readLong(0), "reused state must start zeroed");
            assertEquals(1, allocator.allocatedBlocks());
        }
    }

    @Test
    void rejectsOutOfBoundsAccess() {
        try (OffHeapAllocator allocator = new OffHeapAllocator(32, 32)) {
            OffHeapBlock block = allocator.allocate();
            assertThrows(IndexOutOfBoundsException.class, () -> block.writeLong(28, 1L));
            assertThrows(IndexOutOfBoundsException.class, () -> block.readBytes(-1, 2));
        }
    }

    @Test
    void rejectsUseAfterFree() {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            allocator.free(block);
            assertTrue(block.isFreed());
            assertThrows(IllegalStateException.class, () -> block.readLong(0));
        }
    }

    @Test
    void rejectsDoubleFree() {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            allocator.free(block);
            assertThrows(IllegalStateException.class, () -> allocator.free(block));
        }
    }

    @Test
    void countsSlabsAndAllocations() {
        try (OffHeapAllocator allocator = new OffHeapAllocator(64, 256)) {
            for (int i = 0; i < 5; i++) {
                allocator.allocate();
            }
            assertEquals(2, allocator.slabCount());
            assertEquals(5, allocator.allocatedBlocks());
            assertFalse(allocator.isClosed());
        }
    }

    @Test
    void rejectsAllocationAfterClose() {
        OffHeapAllocator allocator = new OffHeapAllocator();
        allocator.close();
        assertTrue(allocator.isClosed());
        assertThrows(IllegalStateException.class, allocator::allocate);
    }
}
