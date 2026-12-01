package org.openmesh.vm.memory;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * A fixed-size, off-heap byte block managed by an {@link OffHeapAllocator}.
 *
 * <p>The block exposes bounds-checked primitive access and tracks its used length. It never
 * copies state into a Java array unless the caller explicitly asks for one: actor state is meant
 * to stay off-heap for its whole life.</p>
 */
public final class OffHeapBlock {

    private final ByteBuffer buffer;
    private final OffHeapAllocator owner;
    private int usedBytes;
    private boolean freed;

    OffHeapBlock(ByteBuffer buffer, OffHeapAllocator owner) {
        this.buffer = Objects.requireNonNull(buffer, "buffer");
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    public int capacity() {
        return buffer.capacity();
    }

    OffHeapAllocator owner() {
        return owner;
    }

    /** Number of bytes currently considered part of the state. */
    public int usedBytes() {
        return usedBytes;
    }

    public void usedBytes(int bytes) {
        assertUsable();
        if (bytes < 0 || bytes > buffer.capacity()) {
            throw new IllegalArgumentException(
                    "usedBytes must be in [0, " + buffer.capacity() + "], got " + bytes);
        }
        usedBytes = bytes;
    }

    /** True for direct buffers, i.e. memory outside the Java heap. */
    public boolean isOffHeap() {
        return buffer.isDirect();
    }

    public long readLong(int offset) {
        checkRange(offset, Long.BYTES);
        return buffer.getLong(offset);
    }

    public void writeLong(int offset, long value) {
        checkRange(offset, Long.BYTES);
        buffer.putLong(offset, value);
        growUsed(offset + Long.BYTES);
    }

    public int readInt(int offset) {
        checkRange(offset, Integer.BYTES);
        return buffer.getInt(offset);
    }

    public void writeInt(int offset, int value) {
        checkRange(offset, Integer.BYTES);
        buffer.putInt(offset, value);
        growUsed(offset + Integer.BYTES);
    }

    public byte readByte(int offset) {
        checkRange(offset, 1);
        return buffer.get(offset);
    }

    public void writeByte(int offset, byte value) {
        checkRange(offset, 1);
        buffer.put(offset, value);
        growUsed(offset + 1);
    }

    public byte[] readBytes(int offset, int length) {
        checkRange(offset, length);
        byte[] out = new byte[length];
        ByteBuffer duplicate = buffer.duplicate();
        duplicate.position(offset);
        duplicate.get(out);
        return out;
    }

    public void writeBytes(int offset, byte[] source) {
        Objects.requireNonNull(source, "source");
        checkRange(offset, source.length);
        ByteBuffer duplicate = buffer.duplicate();
        duplicate.position(offset);
        duplicate.put(source);
        growUsed(offset + source.length);
    }

    /** Copies the used region into a heap array. */
    public byte[] toByteArray() {
        assertUsable();
        return readBytes(0, usedBytes);
    }

    /** Replaces the used region with the given bytes. */
    public void replaceWith(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        assertUsable();
        if (bytes.length > buffer.capacity()) {
            throw new IllegalArgumentException(
                    "state of " + bytes.length + " bytes exceeds capacity " + buffer.capacity());
        }
        clear();
        writeBytes(0, bytes);
        usedBytes = bytes.length;
    }

    /** Zeroes the whole block and resets the used length. */
    public void clear() {
        assertUsable();
        zero();
        usedBytes = 0;
    }

    void markFreed() {
        freed = true;
    }

    void resetForReuse() {
        freed = false;
        zero();
        usedBytes = 0;
    }

    public boolean isFreed() {
        return freed;
    }

    /** Zeroes the backing memory. Reused blocks must never leak a previous actor's bytes. */
    private void zero() {
        ByteBuffer duplicate = buffer.duplicate();
        duplicate.clear();
        while (duplicate.hasRemaining()) {
            duplicate.put((byte) 0);
        }
    }

    private void growUsed(int bytes) {
        if (bytes > usedBytes) {
            usedBytes = bytes;
        }
    }

    private void checkRange(int offset, int length) {
        assertUsable();
        int capacity = buffer.capacity();
        // Subtract instead of adding: offset + length can overflow int and pass the check.
        if (offset < 0 || length < 0 || offset > capacity || length > capacity - offset) {
            throw new IndexOutOfBoundsException(
                    "range [" + offset + ", " + ((long) offset + length) + ") outside [0, "
                            + capacity + ")");
        }
    }

    private void assertUsable() {
        if (freed) {
            throw new IllegalStateException("block has been freed");
        }
    }
}
