package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Metadata entry for a collection: its CRDT type, the current generation, and optional head/tail
 * positions for the underlying list.
 *
 * <p>The type is restricted to {@link CrdtType#MAP} and {@link CrdtType#LIST}; a collection meta
 * entry never carries a scalar type. {@code head} and {@code tail} are positional hints and may be
 * {@code null} (unset) or empty; a {@code null} hint round-trips as {@code null} and an empty one
 * as empty, so the two are not conflated.</p>
 *
 * <p>Wire format: the type id as one byte, the generation as a big-endian {@code long}, then for
 * each of head and tail a presence byte ({@code 0} absent, {@code 1} present) followed, when
 * present, by an unsigned 16-bit length and the bytes.</p>
 */
final class CollectionMeta {

    private static final byte ABSENT = 0;
    private static final byte PRESENT = 1;

    private final CrdtType type;
    private final long generation;
    private final byte[] head;
    private final byte[] tail;

    CollectionMeta(CrdtType type, long generation, byte[] head, byte[] tail) {
        this.type = requireCollectionType(type);
        this.generation = generation;
        this.head = head == null ? null : head.clone();
        this.tail = tail == null ? null : tail.clone();
    }

    CrdtType type() {
        return type;
    }

    long generation() {
        return generation;
    }

    /** Returns a copy of the head position, or {@code null} when unset. */
    byte[] head() {
        return head == null ? null : head.clone();
    }

    /** Returns a copy of the tail position, or {@code null} when unset. */
    byte[] tail() {
        return tail == null ? null : tail.clone();
    }

    byte[] encode() {
        ByteBuffer buffer = ByteBuffer.allocate(encodedSize());
        buffer.put((byte) type.id());
        buffer.putLong(generation);
        putHint(buffer, head);
        putHint(buffer, tail);
        return buffer.array();
    }

    static CollectionMeta decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        ByteBuffer buffer = ByteBuffer.wrap(data);
        if (buffer.remaining() < 1) {
            throw new IllegalArgumentException("collection meta bytes are truncated");
        }
        CrdtType type = requireCollectionType(CrdtType.of(buffer.get() & 0xff));
        if (buffer.remaining() < Long.BYTES) {
            throw new IllegalArgumentException("collection meta bytes are truncated");
        }
        long generation = buffer.getLong();
        byte[] head = readHint(buffer, "head");
        byte[] tail = readHint(buffer, "tail");
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("collection meta has trailing bytes");
        }
        return new CollectionMeta(type, generation, head, tail);
    }

    private int encodedSize() {
        return 1 + Long.BYTES + hintSize(head) + hintSize(tail);
    }

    private static int hintSize(byte[] hint) {
        return hint == null ? 1 : 1 + 2 + hint.length;
    }

    private static void putHint(ByteBuffer buffer, byte[] hint) {
        if (hint == null) {
            buffer.put(ABSENT);
            return;
        }
        if (hint.length > 0xffff) {
            throw new IllegalArgumentException("meta hint exceeds 65535 bytes: " + hint.length);
        }
        buffer.put(PRESENT);
        buffer.putShort((short) hint.length);
        buffer.put(hint);
    }

    private static byte[] readHint(ByteBuffer buffer, String name) {
        if (buffer.remaining() < 1) {
            throw new IllegalArgumentException("collection meta " + name + " presence is truncated");
        }
        byte presence = buffer.get();
        if (presence == ABSENT) {
            return null;
        }
        if (presence != PRESENT) {
            throw new IllegalArgumentException(
                    "collection meta " + name + " presence is invalid: " + presence);
        }
        if (buffer.remaining() < 2) {
            throw new IllegalArgumentException("collection meta " + name + " length is truncated");
        }
        int length = Short.toUnsignedInt(buffer.getShort());
        if (length > buffer.remaining()) {
            throw new IllegalArgumentException(
                    "collection meta " + name + " length out of bounds: " + length);
        }
        byte[] hint = new byte[length];
        buffer.get(hint);
        return hint;
    }

    private static CrdtType requireCollectionType(CrdtType type) {
        Objects.requireNonNull(type, "type");
        if (type != CrdtType.MAP && type != CrdtType.LIST) {
            throw new IllegalArgumentException(
                    "collection meta type must be MAP or LIST: " + type);
        }
        return type;
    }
}
