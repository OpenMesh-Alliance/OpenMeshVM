package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * One off-heap byte buffer handed out by {@link StoreAllocator}.
 *
 * <p>The buffer wraps a direct {@link ByteBuffer} (never a heap array) plus a {@code used}
 * length that tracks how many leading bytes hold live state. Reads are bounded by {@code used};
 * writes extend it. The allocator zeroes the full capacity on every allocation, so a block
 * recycled from a free list can never leak a previous owner's bytes.</p>
 *
 * <p>An instance is a handle on allocator memory. Once the allocator {@link
 * StoreAllocator#free(OffHeapBuffer) frees} it, the handle is dead and any access throws
 * {@link IllegalStateException}.</p>
 */
final class OffHeapBuffer {

    private final ByteBuffer buffer;
    private int used;
    private boolean freed;

    OffHeapBuffer(ByteBuffer buffer, int used) {
        this.buffer = requireDirect(buffer);
        if (used < 0 || used > buffer.capacity()) {
            throw new IllegalArgumentException("used out of range: " + used);
        }
        this.used = used;
        // Normalize position/limit so the absolute bulk get/put below are bounded by capacity.
        buffer.clear();
    }

    /** Returns the buffer capacity in bytes (the size class, a power of two at least 64). */
    int capacity() {
        checkLive();
        return buffer.capacity();
    }

    /** Returns the number of leading bytes that currently hold live state. */
    int used() {
        checkLive();
        return used;
    }

    /** Sets the used length. */
    void used(int used) {
        checkLive();
        if (used < 0 || used > buffer.capacity()) {
            throw new IllegalArgumentException("used out of range: " + used);
        }
        this.used = used;
    }

    /** Returns a copy of {@code length} bytes starting at {@code offset}. */
    byte[] read(int offset, int length) {
        checkLive();
        if (offset < 0 || length < 0 || (long) offset + length > used) {
            throw new IllegalArgumentException(
                    "read out of range: offset=" + offset + ", length=" + length
                            + ", used=" + used);
        }
        byte[] out = new byte[length];
        buffer.get(offset, out, 0, length);
        return out;
    }

    /** Writes {@code bytes} at {@code offset}, extending the used length if needed. */
    void write(int offset, byte[] bytes) {
        checkLive();
        Objects.requireNonNull(bytes, "bytes");
        if (offset < 0 || (long) offset + bytes.length > buffer.capacity()) {
            throw new IllegalArgumentException(
                    "write out of range: offset=" + offset + ", length=" + bytes.length
                            + ", capacity=" + buffer.capacity());
        }
        buffer.put(offset, bytes, 0, bytes.length);
        int end = offset + bytes.length;
        if (end > used) {
            used = end;
        }
    }

    /** Returns a copy of the live {@code used()} bytes. */
    byte[] toByteArray() {
        return read(0, used);
    }

    /**
     * Replaces the whole contents with {@code bytes}, which must fit within the capacity. The
     * used length becomes {@code bytes.length}; any previously used tail is zeroed.
     */
    void replaceWith(byte[] bytes) {
        checkLive();
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > buffer.capacity()) {
            throw new IllegalArgumentException(
                    "replacement length " + bytes.length + " exceeds capacity "
                            + buffer.capacity());
        }
        buffer.put(0, bytes, 0, bytes.length);
        for (int i = bytes.length; i < used; i++) {
            buffer.put(i, (byte) 0);
        }
        used = bytes.length;
    }

    /** Returns whether the state lives off-heap (always true for allocator buffers). */
    boolean isOffHeap() {
        return buffer.isDirect();
    }

    /** Returns the underlying buffer and marks this handle dead. Called by the allocator. */
    ByteBuffer release() {
        if (freed) {
            throw new IllegalStateException("buffer already freed");
        }
        freed = true;
        used = 0;
        return buffer;
    }

    private void checkLive() {
        if (freed) {
            throw new IllegalStateException("buffer has been freed");
        }
    }

    private static ByteBuffer requireDirect(ByteBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        if (!buffer.isDirect()) {
            throw new IllegalArgumentException("buffer must be direct");
        }
        return buffer;
    }
}
