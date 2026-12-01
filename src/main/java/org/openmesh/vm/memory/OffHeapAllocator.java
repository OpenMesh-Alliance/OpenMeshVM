package org.openmesh.vm.memory;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * A small slab allocator for fixed-size off-heap blocks.
 *
 * <p>Memory comes from direct {@link ByteBuffer}s: it lives outside the Java heap and is never
 * touched by the garbage collector. The project deliberately avoids {@code java.lang.foreign.Arena}
 * and {@code sun.misc.Unsafe}; a slab of direct buffers plus an explicit free list is enough for
 * v0 and keeps every byte under this class's control.</p>
 *
 * <p>Allocator operations are synchronized and safe to call from multiple threads. The returned
 * {@link OffHeapBlock}s are not thread-safe; their owning actor serializes access.</p>
 */
public final class OffHeapAllocator implements AutoCloseable {

    public static final int DEFAULT_BLOCK_SIZE = 1024;
    public static final int DEFAULT_SLAB_SIZE = 64 * 1024;

    private final int blockSize;
    private final int blocksPerSlab;
    private final ArrayDeque<OffHeapBlock> free = new ArrayDeque<>();
    private final List<ByteBuffer> slabs = new ArrayList<>();
    private boolean closed;
    private int allocated;

    public OffHeapAllocator() {
        this(DEFAULT_BLOCK_SIZE, DEFAULT_SLAB_SIZE);
    }

    public OffHeapAllocator(int blockSize, int slabSize) {
        if (blockSize <= 0) {
            throw new IllegalArgumentException("blockSize must be positive");
        }
        if (slabSize < blockSize) {
            throw new IllegalArgumentException("slabSize must be >= blockSize");
        }
        this.blockSize = blockSize;
        this.blocksPerSlab = slabSize / blockSize;
    }

    public int blockSize() {
        return blockSize;
    }

    public synchronized OffHeapBlock allocate() {
        assertOpen();
        OffHeapBlock block = free.pollFirst();
        if (block == null) {
            carveSlab();
            block = free.pollFirst();
        }
        block.resetForReuse();
        allocated++;
        return block;
    }

    public synchronized void free(OffHeapBlock block) {
        if (block == null) {
            return;
        }
        if (block.isFreed()) {
            throw new IllegalStateException("block was already freed");
        }
        if (block.capacity() != blockSize || block.owner() != this) {
            throw new IllegalArgumentException("block does not belong to this allocator");
        }
        block.markFreed();
        allocated--;
        if (!closed) {
            free.addFirst(block);
        }
    }

    /** Number of blocks currently handed out. */
    public synchronized int allocatedBlocks() {
        return allocated;
    }

    public synchronized int slabCount() {
        return slabs.size();
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        free.clear();
        slabs.clear();
    }

    private void carveSlab() {
        ByteBuffer slab = ByteBuffer.allocateDirect(blocksPerSlab * blockSize);
        slabs.add(slab);
        for (int i = 0; i < blocksPerSlab; i++) {
            ByteBuffer slice = slab.slice(i * blockSize, blockSize);
            free.addLast(new OffHeapBlock(slice, this));
        }
    }

    private void assertOpen() {
        if (closed) {
            throw new IllegalStateException("allocator is closed");
        }
    }
}
