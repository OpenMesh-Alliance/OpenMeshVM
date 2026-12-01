package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * Last-writer-wins register value.
 *
 * <p>The payload and the stamp that wrote it travel together. {@link #merge} keeps the side
 * with the higher {@link Hlc}; because the HLC ends in the node id, two writes with the same
 * physical time and logical counter still resolve the same way on every replica. A tombstone
 * is an ordinary value with {@code tombstone = true}, so a delete competes with writes exactly
 * like any other write.</p>
 *
 * <p>Wire format: a big-endian {@code int} length and the bytes of the {@link Hlc}, a
 * big-endian {@code int} payload length and the payload bytes, then one byte {@code 0} or
 * {@code 1} for the tombstone flag.</p>
 */
final class LwwRegister {

    private static final int LENGTH_BYTES = Integer.BYTES;
    private static final int FLAG_BYTES = 1;

    private LwwRegister() {
    }

    /**
     * Immutable register content. The byte array is copied on construction and on every access,
     * so a caller can never mutate a stored value.
     */
    record Value(byte[] bytes, Hlc hlc, boolean tombstone) {

        Value {
            Objects.requireNonNull(bytes, "bytes");
            Objects.requireNonNull(hlc, "hlc");
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Value that
                    && tombstone == that.tombstone
                    && Arrays.equals(bytes, that.bytes)
                    && hlc.equals(that.hlc);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * Arrays.hashCode(bytes) + hlc.hashCode())
                    + Boolean.hashCode(tombstone);
        }

        @Override
        public String toString() {
            return "Value[hlc=" + hlc + ", tombstone=" + tombstone
                    + ", bytes=" + bytes.length + "]";
        }
    }

    /** Returns the later of the two values, keeping the receiver on an exact tie. */
    static Value merge(Value left, Value right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        return right.hlc.compareTo(left.hlc) > 0 ? right : left;
    }

    static byte[] encode(Value value) {
        Objects.requireNonNull(value, "value");
        byte[] hlcBytes = value.hlc().encode();
        byte[] valueBytes = value.bytes();
        ByteBuffer buffer = ByteBuffer.allocate(
                LENGTH_BYTES + hlcBytes.length + LENGTH_BYTES + valueBytes.length + FLAG_BYTES);
        buffer.putInt(hlcBytes.length);
        buffer.put(hlcBytes);
        buffer.putInt(valueBytes.length);
        buffer.put(valueBytes);
        buffer.put((byte) (value.tombstone() ? 1 : 0));
        return buffer.array();
    }

    static Value decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        ByteBuffer buffer = ByteBuffer.wrap(data);
        if (buffer.remaining() < LENGTH_BYTES) {
            throw new IllegalArgumentException("register bytes are truncated");
        }
        int hlcLength = buffer.getInt();
        if (hlcLength < 0 || hlcLength > buffer.remaining()) {
            throw new IllegalArgumentException("register HLC length out of bounds: " + hlcLength);
        }
        byte[] hlcBytes = new byte[hlcLength];
        buffer.get(hlcBytes);
        Hlc hlc = Hlc.decode(hlcBytes);

        if (buffer.remaining() < LENGTH_BYTES) {
            throw new IllegalArgumentException("register payload length is truncated");
        }
        int valueLength = buffer.getInt();
        if (valueLength < 0 || valueLength > buffer.remaining()) {
            throw new IllegalArgumentException(
                    "register payload length out of bounds: " + valueLength);
        }
        byte[] valueBytes = new byte[valueLength];
        buffer.get(valueBytes);

        if (!buffer.hasRemaining()) {
            throw new IllegalArgumentException("register tombstone flag is missing");
        }
        byte flag = buffer.get();
        if (flag != 0 && flag != 1) {
            throw new IllegalArgumentException("register tombstone flag out of bounds: " + flag);
        }
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("register has trailing bytes");
        }
        return new Value(valueBytes, hlc, flag == 1);
    }
}
