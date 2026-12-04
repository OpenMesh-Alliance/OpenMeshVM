package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Immutable version vector: the highest sequence observed per origin.
 *
 * <p>An origin is a {@code (nodeId, storeEpoch)} pair rendered as a string, so a restarted node
 * never reuses a previous life's sequence numbers. Every mutating method returns a new vector;
 * {@link #advance} and {@link #merge} are monotonic and idempotent.</p>
 *
 * <p>Origins are kept sorted so {@link #encode()} is deterministic. Wire format: an entry count
 * as a big-endian {@code int}, then per origin a big-endian {@code int} UTF-8 byte length, the
 * origin bytes, and the sequence as a big-endian {@code long}.</p>
 */
final class VersionVector {

    /** Longest accepted origin key in UTF-8 bytes. */
    static final int MAX_ORIGIN_KEY_BYTES = 512;

    private static final int COUNT_BYTES = Integer.BYTES;
    private static final int KEY_LENGTH_BYTES = Integer.BYTES;
    private static final int SEQUENCE_BYTES = Long.BYTES;
    /** Smallest possible encoded entry: a one-byte origin plus its length and sequence. */
    private static final int MIN_ENTRY_BYTES = KEY_LENGTH_BYTES + 1 + SEQUENCE_BYTES;

    private static final VersionVector EMPTY = new VersionVector(new TreeMap<>());

    private final SortedMap<String, Long> sequences;

    private VersionVector(SortedMap<String, Long> sequences) {
        this.sequences = Collections.unmodifiableSortedMap(new TreeMap<>(sequences));
    }

    static VersionVector empty() {
        return EMPTY;
    }

    /** Returns the highest sequence observed for {@code originKey}, or {@code 0} if none. */
    long seq(String originKey) {
        requireOriginKey(originKey);
        Long sequence = sequences.get(originKey);
        return sequence == null ? 0L : sequence;
    }

    /** Returns whether the sequence has already been observed for {@code originKey}. */
    boolean contains(String originKey, long sequence) {
        requireOriginKey(originKey);
        return sequence >= 0 && seq(originKey) >= sequence;
    }

    /**
     * Returns a vector that has observed at least {@code sequence} for {@code originKey}. The
     * result never moves a sequence backwards, so replaying an old advance is a no-op.
     */
    VersionVector advance(String originKey, long sequence) {
        requireOriginKey(originKey);
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must not be negative");
        }
        if (sequence <= seq(originKey)) {
            return this;
        }
        TreeMap<String, Long> next = new TreeMap<>(sequences);
        next.put(originKey, sequence);
        return new VersionVector(next);
    }

    /** Returns the per-origin maximum of the two vectors. */
    VersionVector merge(VersionVector other) {
        Objects.requireNonNull(other, "other");
        if (other.sequences.isEmpty()) {
            return this;
        }
        TreeMap<String, Long> next = new TreeMap<>(sequences);
        boolean changed = false;
        for (Map.Entry<String, Long> entry : other.sequences.entrySet()) {
            Long local = next.get(entry.getKey());
            if (local == null || entry.getValue() > local) {
                next.put(entry.getKey(), entry.getValue());
                changed = true;
            }
        }
        return changed ? new VersionVector(next) : this;
    }

    /**
     * Returns the per-origin <em>minimum</em> of this vector and {@code other}. An origin absent
     * from either side is treated as sequence 0, so it is dropped from the result (a minimum of 0
     * means "no replica has advanced"). Used by tombstone GC to compute the frontier that every
     * current replica has in common: a tombstone is collectible only when this common frontier
     * {@link #dominates(VersionVector) dominates} the tombstone's version vector.
     */
    VersionVector min(VersionVector other) {
        Objects.requireNonNull(other, "other");
        TreeMap<String, Long> next = new TreeMap<>();
        for (Map.Entry<String, Long> entry : sequences.entrySet()) {
            long otherSeq = other.seq(entry.getKey());
            if (otherSeq > 0) {
                next.put(entry.getKey(), Math.min(entry.getValue(), otherSeq));
            }
        }
        return next.isEmpty() ? empty() : new VersionVector(next);
    }

    /** Returns whether this vector has observed every sequence in {@code other}. */
    boolean dominates(VersionVector other) {
        Objects.requireNonNull(other, "other");
        for (Map.Entry<String, Long> entry : other.sequences.entrySet()) {
            if (seq(entry.getKey()) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the origins and their highest sequences, sorted by origin. The returned map is
     * unmodifiable.
     */
    Map<String, Long> entries() {
        return sequences;
    }

    byte[] encode() {
        int size = COUNT_BYTES;
        for (Map.Entry<String, Long> entry : sequences.entrySet()) {
            size += KEY_LENGTH_BYTES + utf8Length(entry.getKey()) + SEQUENCE_BYTES;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(sequences.size());
        for (Map.Entry<String, Long> entry : sequences.entrySet()) {
            byte[] key = entry.getKey().getBytes(StandardCharsets.UTF_8);
            buffer.putInt(key.length);
            buffer.put(key);
            buffer.putLong(entry.getValue());
        }
        return buffer.array();
    }

    static VersionVector decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        if (data.length < COUNT_BYTES) {
            throw new IllegalArgumentException("version vector bytes are truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data);
        int count = buffer.getInt();
        if (count < 0 || count > buffer.remaining() / MIN_ENTRY_BYTES) {
            throw new IllegalArgumentException("version vector entry count out of bounds: " + count);
        }
        TreeMap<String, Long> decoded = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            if (buffer.remaining() < KEY_LENGTH_BYTES) {
                throw new IllegalArgumentException("version vector origin length is truncated");
            }
            int keyLength = buffer.getInt();
            if (keyLength <= 0 || keyLength > MAX_ORIGIN_KEY_BYTES
                    || keyLength > buffer.remaining()) {
                throw new IllegalArgumentException("origin length out of bounds: " + keyLength);
            }
            byte[] keyBytes = new byte[keyLength];
            buffer.get(keyBytes);
            String originKey = new String(keyBytes, StandardCharsets.UTF_8);
            requireOriginKey(originKey);
            if (buffer.remaining() < SEQUENCE_BYTES) {
                throw new IllegalArgumentException("version vector sequence is truncated");
            }
            long sequence = buffer.getLong();
            if (sequence < 0) {
                throw new IllegalArgumentException("sequence must not be negative");
            }
            if (decoded.put(originKey, sequence) != null) {
                throw new IllegalArgumentException("duplicate origin in version vector");
            }
        }
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("version vector has trailing bytes");
        }
        return decoded.isEmpty() ? empty() : new VersionVector(decoded);
    }

    private static void requireOriginKey(String originKey) {
        Objects.requireNonNull(originKey, "originKey");
        if (originKey.isBlank()) {
            throw new IllegalArgumentException("origin key must not be blank");
        }
        if (utf8Length(originKey) > MAX_ORIGIN_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "origin key must be at most " + MAX_ORIGIN_KEY_BYTES + " UTF-8 bytes");
        }
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof VersionVector that && sequences.equals(that.sequences);
    }

    @Override
    public int hashCode() {
        return sequences.hashCode();
    }

    @Override
    public String toString() {
        return "VersionVector" + sequences;
    }
}
