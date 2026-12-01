package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Bounded off-heap allocator for entry state.
 *
 * <p>Memory is carved into power-of-two size classes starting at 64 bytes. Each class has its
 * own free list of direct {@link ByteBuffer}s. A freed buffer returns to its class's free list
 * and is zeroed on the next allocation, so recycled blocks never leak a previous entry's bytes.
 * The master budget bounds the total direct memory carved; a request that would exceed it throws
 * {@link IllegalStateException} (the public {@code StoreFullException} is introduced later).</p>
 *
 * <p>{@link #usedBytes()} reports the bytes currently on loan to live buffers, not the bytes
 * carved; carved memory is never returned to the operating system while the allocator is open,
 * only reused. All mutating methods are synchronized so a shared allocator stays consistent.</p>
 */
final class StoreAllocator {

    /** Smallest size class; also the index base (64 == 1 &lt;&lt; 6). */
    private static final int MIN_SIZE_CLASS = 64;
    private static final int MIN_SHIFT = 6;
    /** Largest power-of-two size class that fits in a positive {@code int}: 1 GiB. */
    private static final int MAX_SHIFT = 30;
    private static final int CLASS_COUNT = MAX_SHIFT - MIN_SHIFT + 1;

    private final long budgetBytes;
    private final List<ArrayDeque<ByteBuffer>> freeLists;

    private long carvedBytes;
    private long usedBytes;
    private int allocatedBuffers;
    private boolean closed;

    StoreAllocator(long budgetBytes) {
        if (budgetBytes <= 0) {
            throw new IllegalArgumentException("budgetBytes must be positive");
        }
        this.budgetBytes = budgetBytes;
        List<ArrayDeque<ByteBuffer>> lists = new ArrayList<>(CLASS_COUNT);
        for (int i = 0; i < CLASS_COUNT; i++) {
            lists.add(new ArrayDeque<>());
        }
        this.freeLists = lists;
    }

    /**
     * Allocates a zeroed buffer of at least {@code requestedBytes} bytes, rounded up to a size
     * class. The returned buffer has {@code used() == requestedBytes}.
     */
    synchronized OffHeapBuffer allocate(int requestedBytes) {
        if (requestedBytes <= 0) {
            throw new IllegalArgumentException("requestedBytes must be positive");
        }
        ensureOpen();
        int sizeClass = sizeClassFor(requestedBytes);
        ArrayDeque<ByteBuffer> freeList = freeLists.get(indexFor(sizeClass));
        ByteBuffer block = freeList.pollFirst();
        if (block == null) {
            if (carvedBytes + sizeClass > budgetBytes) {
                throw new IllegalStateException(
                        "budget exhausted: need " + sizeClass + " of " + budgetBytes + " bytes");
            }
            block = ByteBuffer.allocateDirect(sizeClass);
            carvedBytes += sizeClass;
        }
        block.clear();
        zero(block);
        usedBytes += sizeClass;
        allocatedBuffers++;
        return new OffHeapBuffer(block, requestedBytes);
    }

    /** Returns {@code buffer}'s block to its size class's free list for reuse. */
    synchronized void free(OffHeapBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        ensureOpen();
        ByteBuffer block = buffer.release();
        int sizeClass = block.capacity();
        if (sizeClass < MIN_SIZE_CLASS || sizeClass > (1 << MAX_SHIFT)
                || Integer.bitCount(sizeClass) != 1) {
            throw new IllegalArgumentException("not an allocator size class: " + sizeClass);
        }
        freeLists.get(indexFor(sizeClass)).addLast(block);
        usedBytes -= sizeClass;
        allocatedBuffers--;
    }

    /** Returns the bytes currently on loan to live buffers. */
    synchronized long usedBytes() {
        return usedBytes;
    }

    /** Returns the hard budget in bytes. */
    long budgetBytes() {
        return budgetBytes;
    }

    /** Returns the number of buffers currently on loan. */
    synchronized int allocatedBuffers() {
        return allocatedBuffers;
    }

    /** Closes the allocator; further {@link #allocate} or {@link #free} calls throw. */
    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (ArrayDeque<ByteBuffer> freeList : freeLists) {
            freeList.clear();
        }
        carvedBytes = 0L;
        usedBytes = 0L;
        allocatedBuffers = 0;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("allocator is closed");
        }
    }

    private static int sizeClassFor(int requestedBytes) {
        int sizeClass = MIN_SIZE_CLASS;
        while (sizeClass < requestedBytes) {
            if (sizeClass == (1 << MAX_SHIFT)) {
                throw new IllegalArgumentException(
                        "requestedBytes exceeds maximum size class: " + requestedBytes);
            }
            sizeClass <<= 1;
        }
        return sizeClass;
    }

    private static int indexFor(int sizeClass) {
        return Integer.numberOfTrailingZeros(sizeClass) - MIN_SHIFT;
    }

    private static void zero(ByteBuffer block) {
        for (int i = 0; i < block.capacity(); i++) {
            block.put(i, (byte) 0);
        }
    }
}
