package org.openmesh.vm.store;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable byte-array key with value equality.
 *
 * <p>A plain {@code byte[]} compares by identity, so equal keys from two messages would miss in
 * a map. This wrapper compares by content and copies the array on the way in and out, which
 * also stops a caller from changing a key after it has been inserted.</p>
 *
 * <p>The natural order is unsigned lexicographic, matching how a shard scan orders key
 * bytes.</p>
 */
final class ByteKey implements Comparable<ByteKey> {

    private final byte[] bytes;

    ByteKey(byte[] bytes) {
        this.bytes = Objects.requireNonNull(bytes, "bytes").clone();
    }

    /** Returns a copy of the key bytes. */
    byte[] bytes() {
        return bytes.clone();
    }

    /** Returns the key length in bytes. */
    int length() {
        return bytes.length;
    }

    @Override
    public int compareTo(ByteKey other) {
        Objects.requireNonNull(other, "other");
        return Arrays.compareUnsigned(bytes, other.bytes);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ByteKey that && Arrays.equals(bytes, that.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "ByteKey[0x" + HexFormat.of().formatHex(bytes) + "]";
    }
}
