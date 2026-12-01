package org.openmesh.vm.store;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Encodes the internal keys and member identities of the store's collections.
 *
 * <p>Every internal key starts with a namespace byte so a plain store key can never collide with
 * a collection entry or index bucket:</p>
 *
 * <ul>
 *   <li>{@code 0x01} plain store key</li>
 *   <li>{@code 0x02} map entry</li>
 *   <li>{@code 0x03} list element</li>
 *   <li>{@code 0x04} collection metadata</li>
 *   <li>{@code 0x05} collection index bucket</li>
 * </ul>
 *
 * <p>A plain key is {@code 0x01 + userKey}. A collection entry embeds the collection key, the
 * generation, and the field/position identity. Multi-component keys length-prefix each variable
 * component with an unsigned 16-bit length; a 64-bit generation is big-endian. Internal keys are
 * capped at {@link #MAX_KEY_BYTES}; a key that would exceed the cap throws
 * {@link IllegalArgumentException}.</p>
 *
 * <p>A list element's member identity (what the index stores) encodes {@code (position, id)} with
 * two length-prefixed components, so {@link #decodeMember} recovers both.</p>
 */
final class CollectionKeys {

    /** Namespace byte for a plain store key. */
    static final byte NAMESPACE_PLAIN = 0x01;
    /** Namespace byte for a map entry key. */
    static final byte NAMESPACE_MAP_ENTRY = 0x02;
    /** Namespace byte for a list element key. */
    static final byte NAMESPACE_LIST_ELEMENT = 0x03;
    /** Namespace byte for a collection metadata key. */
    static final byte NAMESPACE_META = 0x04;
    /** Namespace byte for a collection index bucket key. */
    static final byte NAMESPACE_INDEX_BUCKET = 0x05;

    /** Longest internal key accepted, in bytes. */
    static final int MAX_KEY_BYTES = 1024;

    private CollectionKeys() {
    }

    /** Returns the internal key for a plain store key: {@code 0x01 + userKey}. */
    static byte[] plain(byte[] userKey) {
        requireBytes(userKey, "userKey");
        byte[] key = new byte[1 + userKey.length];
        key[0] = NAMESPACE_PLAIN;
        System.arraycopy(userKey, 0, key, 1, userKey.length);
        return cap(key);
    }

    /** Returns the internal key for a map entry: {@code 0x02 + collection + generation + field}. */
    static byte[] mapEntry(byte[] collection, long generation, byte[] field) {
        requireBytes(collection, "collection");
        requireBytes(field, "field");
        ByteArrayOutputStream out = new ByteArrayOutputStream(
                1 + 2 + collection.length + Long.BYTES + 2 + field.length);
        out.write(NAMESPACE_MAP_ENTRY);
        writeComponent(out, collection);
        writeLong(out, generation);
        writeComponent(out, field);
        return cap(out.toByteArray());
    }

    /**
     * Returns the internal key for a list element:
     * {@code 0x03 + collection + generation + position + id}.
     */
    static byte[] listElement(byte[] collection, long generation, byte[] position, byte[] id) {
        requireBytes(collection, "collection");
        requireBytes(position, "position");
        requireBytes(id, "id");
        ByteArrayOutputStream out = new ByteArrayOutputStream(
                1 + 2 + collection.length + Long.BYTES + 2 + position.length + 2 + id.length);
        out.write(NAMESPACE_LIST_ELEMENT);
        writeComponent(out, collection);
        writeLong(out, generation);
        writeComponent(out, position);
        writeComponent(out, id);
        return cap(out.toByteArray());
    }

    /** Returns the internal key for an index bucket: {@code 0x05 + collection + generation + bucket}. */
    static byte[] indexBucket(byte[] collection, long generation, int bucket) {
        requireBytes(collection, "collection");
        ByteArrayOutputStream out = new ByteArrayOutputStream(
                1 + 2 + collection.length + Long.BYTES + Integer.BYTES);
        out.write(NAMESPACE_INDEX_BUCKET);
        writeComponent(out, collection);
        writeLong(out, generation);
        writeInt(out, bucket);
        return cap(out.toByteArray());
    }

    /** Returns the internal key for a collection's metadata: {@code 0x04 + collection}. */
    static byte[] meta(byte[] collection) {
        requireBytes(collection, "collection");
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 + 2 + collection.length);
        out.write(NAMESPACE_META);
        writeComponent(out, collection);
        return cap(out.toByteArray());
    }

    /**
     * Returns the stable index bucket for a member identity, in {@code [0, buckets)}.
     *
     * @param member the encoded member identity
     * @param buckets the number of buckets, positive
     */
    static int bucket(byte[] member, int buckets) {
        Objects.requireNonNull(member, "member");
        if (buckets < 1) {
            throw new IllegalArgumentException("buckets must be positive: " + buckets);
        }
        return Math.floorMod(Hashes.hash64(member), buckets);
    }

    /** Returns the member identity {@code (position, id)} as a single length-prefixed byte array. */
    static byte[] encodeMember(byte[] position, byte[] id) {
        requireBytes(position, "position");
        requireBytes(id, "id");
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + position.length + 2 + id.length);
        writeComponent(out, position);
        writeComponent(out, id);
        return out.toByteArray();
    }

    /** Recovers the {@code {position, id}} pair from a member identity. */
    static byte[][] decodeMember(byte[] member) {
        Objects.requireNonNull(member, "member");
        ByteBuffer buffer = ByteBuffer.wrap(member);
        byte[] position = readComponent(buffer, "position");
        byte[] id = readComponent(buffer, "id");
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("member has trailing bytes");
        }
        return new byte[][] {position, id};
    }

    private static byte[] cap(byte[] key) {
        if (key.length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "internal key exceeds " + MAX_KEY_BYTES + " bytes: " + key.length);
        }
        return key;
    }

    private static void writeComponent(ByteArrayOutputStream out, byte[] bytes) {
        int length = bytes.length;
        if (length > 0xffff) {
            throw new IllegalArgumentException("component exceeds 65535 bytes: " + length);
        }
        out.write((length >>> 8) & 0xff);
        out.write(length & 0xff);
        out.write(bytes, 0, length);
    }

    private static byte[] readComponent(ByteBuffer buffer, String name) {
        if (buffer.remaining() < 2) {
            throw new IllegalArgumentException(name + " length is truncated");
        }
        int length = Short.toUnsignedInt(buffer.getShort());
        if (length > buffer.remaining()) {
            throw new IllegalArgumentException(name + " length out of bounds: " + length);
        }
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return bytes;
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        for (int i = Long.BYTES - 1; i >= 0; i--) {
            out.write((int) (value >>> (8 * i)) & 0xff);
        }
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        for (int i = Integer.BYTES - 1; i >= 0; i--) {
            out.write((value >>> (8 * i)) & 0xff);
        }
    }

    private static void requireBytes(byte[] bytes, String name) {
        Objects.requireNonNull(bytes, name);
    }
}
