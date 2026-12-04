package org.openmesh.vm.api;

import java.util.Objects;
import org.openmesh.vm.memory.OffHeapBlock;

/**
 * Bounds-checked view over an actor's off-heap state.
 *
 * <p>This is the only way actor code may keep mutable state. A behavior is stateless; everything
 * it remembers between messages lives in these bytes. The layout is defined by the actor author,
 * which is what makes state transfer a plain byte copy.</p>
 *
 * <p>All offsets are zero-based and all reads and writes are big-endian, matching
 * {@link java.nio.ByteBuffer}. A write extends {@link #usedBytes()} to cover the bytes written;
 * bytes beyond the used region are not transferred or replicated.</p>
 */
public final class ActorState {

    private final OffHeapBlock block;

    /**
     * @apiNote Runtime-internal. The runtime constructs the view; actor code receives it through
     *     {@link ActorContext#state()}.
     */
    public ActorState(OffHeapBlock block) {
        this.block = Objects.requireNonNull(block, "block");
    }

    /** Total bytes reserved for this actor, including currently unused space. */
    public int capacity() {
        return block.capacity();
    }

    /** Logical length of the used region: what a snapshot, replica, or migration copies. */
    public int usedBytes() {
        return block.usedBytes();
    }

    /**
     * Sets the logical length of the used region.
     *
     * @throws IllegalArgumentException when {@code bytes} is outside {@code [0, capacity()]}
     */
    public void usedBytes(int bytes) {
        block.usedBytes(bytes);
    }

    /** Reads eight bytes. @throws IndexOutOfBoundsException outside {@code [0, capacity()-8]} */
    public long readLong(int offset) {
        return block.readLong(offset);
    }

    /** Writes eight bytes and extends the used region. @throws IndexOutOfBoundsException */
    public void writeLong(int offset, long value) {
        block.writeLong(offset, value);
    }

    /** Reads four bytes. @throws IndexOutOfBoundsException outside {@code [0, capacity()-4]} */
    public int readInt(int offset) {
        return block.readInt(offset);
    }

    /** Writes four bytes and extends the used region. @throws IndexOutOfBoundsException */
    public void writeInt(int offset, int value) {
        block.writeInt(offset, value);
    }

    /** Reads one byte. @throws IndexOutOfBoundsException outside {@code [0, capacity())} */
    public byte readByte(int offset) {
        return block.readByte(offset);
    }

    /** Writes one byte and extends the used region. @throws IndexOutOfBoundsException */
    public void writeByte(int offset, byte value) {
        block.writeByte(offset, value);
    }

    /** Copies {@code length} bytes out. @throws IndexOutOfBoundsException when the range escapes */
    public byte[] readBytes(int offset, int length) {
        return block.readBytes(offset, length);
    }

    /** Copies {@code bytes} in and extends the used region. @throws IndexOutOfBoundsException */
    public void writeBytes(int offset, byte[] bytes) {
        block.writeBytes(offset, bytes);
    }

    /** Exact copy of the used region, ready for the wire or a replica. */
    public byte[] toByteArray() {
        return block.toByteArray();
    }

    /**
     * Replaces the used region with {@code bytes}, e.g. after a state transfer.
     *
     * @throws IllegalArgumentException when the input exceeds {@link #capacity()}
     */
    public void replaceWith(byte[] bytes) {
        block.replaceWith(bytes);
    }

    /** Zeroes all bytes and resets the used length. */
    public void clear() {
        block.clear();
    }

    /** Whether the backing memory is off-heap (always true in the runtime; false in some tests). */
    public boolean isOffHeap() {
        return block.isOffHeap();
    }
}
