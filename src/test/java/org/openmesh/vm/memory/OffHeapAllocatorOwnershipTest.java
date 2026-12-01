package org.openmesh.vm.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class OffHeapAllocatorOwnershipTest {

    @Test
    void aForeignAllocatorCannotFreeTheBlock() {
        try (OffHeapAllocator first = new OffHeapAllocator(64, 256);
             OffHeapAllocator second = new OffHeapAllocator(64, 256)) {
            OffHeapBlock block = first.allocate();
            assertThrows(IllegalArgumentException.class, () -> second.free(block));
            assertEquals(1, first.allocatedBlocks());
            assertEquals(0, second.allocatedBlocks());
            assertNotSame(block, second.allocate());
        }
    }
}
