package org.openmesh.vm.api;

import java.util.Objects;
import org.openmesh.vm.memory.OffHeapBlock;

/**
 * Bounds-checked view over an actor's off-heap state.
 *
 * <p>This is the only way actor code may keep mutable state. A behavior is stateless; everything
 * it remembers between messages lives in these bytes. The layout is defined by the actor author,
 * which is what makes state transfer a plain byte copy.</p>
 */
public final class ActorState {

    private final OffHeapBlock block;

    public ActorState(OffHeapBlock block) {
        this.block = Objects.requireNonNull(block, "block");
    }

    public int capacity() {
        return block.capacity();
    }

    public int usedBytes() {
        return block.usedBytes();
    }

    public void usedBytes(int bytes) {
        block.usedBytes(bytes);
    }

    public long readLong(int offset) {
        return block.readLong(offset);
    }

    public void writeLong(int offset, long value) {
        block.writeLong(offset, value);
    }

    public int readInt(int offset) {
        return block.readInt(offset);
    }

    public void writeInt(int offset, int value) {
        block.writeInt(offset, value);
    }

    public byte readByte(int offset) {
        return block.readByte(offset);
    }

    public void writeByte(int offset, byte value) {
        block.writeByte(offset, value);
    }

    public byte[] readBytes(int offset, int length) {
        return block.readBytes(offset, length);
    }

    public void writeBytes(int offset, byte[] bytes) {
        block.writeBytes(offset, bytes);
    }

    /** Exact copy of the used region, ready for the wire or a replica. */
    public byte[] toByteArray() {
        return block.toByteArray();
    }

    /** Replaces the used region with {@code bytes}, e.g. after a state transfer. */
    public void replaceWith(byte[] bytes) {
        block.replaceWith(bytes);
    }

    /** Zeroes all bytes and resets the used length. */
    public void clear() {
        block.clear();
    }

    public boolean isOffHeap() {
        return block.isOffHeap();
    }
}
