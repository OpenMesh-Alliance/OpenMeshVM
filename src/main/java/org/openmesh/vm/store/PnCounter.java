package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Immutable PN-Counter: one {@code (positive, negative)} pair per origin.
 *
 * <p>Each replica only ever increases its own origin's pair, so {@link #merge} takes the
 * per-component maximum instead of summing. Summing would double count once the same state
 * crosses a link more than once. {@link #add} applies a signed delta to one origin and returns
 * a new counter; the receiver never changes.</p>
 *
 * <p>Wire format: an entry count as a big-endian {@code int}, then per origin, sorted by origin,
 * a big-endian {@code int} UTF-8 length, the origin bytes, and the positive and negative counts
 * as big-endian {@code long}s.</p>
 */
final class PnCounter {

    private static final int MAX_ORIGIN_KEY_BYTES = VersionVector.MAX_ORIGIN_KEY_BYTES;

    private static final int COUNT_BYTES = Integer.BYTES;
    private static final int LENGTH_BYTES = Integer.BYTES;
    private static final int COMPONENT_BYTES = Long.BYTES;
    /** Smallest possible encoded entry: a one-byte origin, its length, and both counts. */
    private static final int MIN_ENTRY_BYTES = LENGTH_BYTES + 1 + 2 * COMPONENT_BYTES;

    private static final PnCounter EMPTY = new PnCounter(new TreeMap<>());

    /** Origin to a two-element array {@code {positive, negative}}. */
    private final SortedMap<String, long[]> counts;

    private PnCounter(SortedMap<String, long[]> counts) {
        TreeMap<String, long[]> copy = new TreeMap<>();
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        this.counts = Collections.unmodifiableSortedMap(copy);
    }

    static PnCounter empty() {
        return EMPTY;
    }

    /** Returns the sum of every origin's positive count minus its negative count. */
    long value() {
        long positive = 0L;
        long negative = 0L;
        for (long[] pair : counts.values()) {
            positive = Math.addExact(positive, pair[0]);
            negative = Math.addExact(negative, pair[1]);
        }
        return Math.subtractExact(positive, negative);
    }

    /**
     * Returns a counter with {@code delta} applied to {@code origin}. A positive delta grows the
     * positive count, a negative delta grows the negative count; zero returns the receiver.
     */
    PnCounter add(String origin, long delta) {
        requireOrigin(origin);
        if (delta == 0L) {
            return this;
        }
        long[] current = counts.get(origin);
        long positive = current == null ? 0L : current[0];
        long negative = current == null ? 0L : current[1];
        if (delta > 0L) {
            positive = Math.addExact(positive, delta);
        } else {
            negative = Math.addExact(negative, Math.negateExact(delta));
        }
        TreeMap<String, long[]> next = new TreeMap<>(counts);
        next.put(origin, new long[] {positive, negative});
        return new PnCounter(next);
    }

    /** Returns the per-origin, per-component maximum of the two counters. */
    PnCounter merge(PnCounter other) {
        Objects.requireNonNull(other, "other");
        if (other == this || other.counts.isEmpty()) {
            return this;
        }
        if (counts.isEmpty()) {
            return other;
        }
        TreeMap<String, long[]> next = new TreeMap<>(counts);
        boolean changed = false;
        for (Map.Entry<String, long[]> entry : other.counts.entrySet()) {
            String origin = entry.getKey();
            long[] remote = entry.getValue();
            long[] local = next.get(origin);
            if (local == null) {
                next.put(origin, remote.clone());
                changed = true;
                continue;
            }
            long positive = Math.max(local[0], remote[0]);
            long negative = Math.max(local[1], remote[1]);
            if (positive != local[0] || negative != local[1]) {
                next.put(origin, new long[] {positive, negative});
                changed = true;
            }
        }
        return changed ? new PnCounter(next) : this;
    }

    byte[] encode() {
        ByteBuffer buffer = ByteBuffer.allocate(encodedSize());
        buffer.putInt(counts.size());
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            byte[] origin = entry.getKey().getBytes(StandardCharsets.UTF_8);
            buffer.putInt(origin.length);
            buffer.put(origin);
            buffer.putLong(entry.getValue()[0]);
            buffer.putLong(entry.getValue()[1]);
        }
        return buffer.array();
    }

    static PnCounter decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        if (data.length < COUNT_BYTES) {
            throw new IllegalArgumentException("counter bytes are truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data);
        int count = buffer.getInt();
        if (count < 0 || count > buffer.remaining() / MIN_ENTRY_BYTES) {
            throw new IllegalArgumentException("counter entry count out of bounds: " + count);
        }
        TreeMap<String, long[]> decoded = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            if (buffer.remaining() < LENGTH_BYTES) {
                throw new IllegalArgumentException("counter origin length is truncated");
            }
            int originLength = buffer.getInt();
            if (originLength <= 0 || originLength > MAX_ORIGIN_KEY_BYTES
                    || originLength > buffer.remaining()) {
                throw new IllegalArgumentException(
                        "counter origin length out of bounds: " + originLength);
            }
            byte[] originBytes = new byte[originLength];
            buffer.get(originBytes);
            String origin = new String(originBytes, StandardCharsets.UTF_8);
            requireOrigin(origin);

            if (buffer.remaining() < 2 * COMPONENT_BYTES) {
                throw new IllegalArgumentException("counter components are truncated");
            }
            long positive = buffer.getLong();
            long negative = buffer.getLong();
            if (positive < 0L || negative < 0L) {
                throw new IllegalArgumentException("counter components must not be negative");
            }
            if (decoded.put(origin, new long[] {positive, negative}) != null) {
                throw new IllegalArgumentException("duplicate origin in counter");
            }
        }
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("counter has trailing bytes");
        }
        return decoded.isEmpty() ? empty() : new PnCounter(decoded);
    }

    private int encodedSize() {
        int size = COUNT_BYTES;
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            size = Math.addExact(size, LENGTH_BYTES);
            size = Math.addExact(size, utf8Length(entry.getKey()));
            size = Math.addExact(size, 2 * COMPONENT_BYTES);
        }
        return size;
    }

    private static void requireOrigin(String origin) {
        Objects.requireNonNull(origin, "origin");
        if (origin.isBlank()) {
            throw new IllegalArgumentException("origin must not be blank");
        }
        if (utf8Length(origin) > MAX_ORIGIN_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "origin must be at most " + MAX_ORIGIN_KEY_BYTES + " UTF-8 bytes");
        }
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public boolean equals(Object other) {
        if (other == this) {
            return true;
        }
        if (!(other instanceof PnCounter that) || !counts.keySet().equals(that.counts.keySet())) {
            return false;
        }
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            if (!Arrays.equals(entry.getValue(), that.counts.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 0;
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            result += entry.getKey().hashCode() ^ Arrays.hashCode(entry.getValue());
        }
        return result;
    }

    @Override
    public String toString() {
        StringBuilder builder = new StringBuilder("PnCounter{");
        boolean first = true;
        for (Map.Entry<String, long[]> entry : counts.entrySet()) {
            if (!first) {
                builder.append(", ");
            }
            first = false;
            builder.append(entry.getKey())
                    .append("=+").append(entry.getValue()[0])
                    .append("/-").append(entry.getValue()[1]);
        }
        return builder.append('}').toString();
    }
}
