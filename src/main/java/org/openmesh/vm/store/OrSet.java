package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable observed-remove set (OR-Set).
 *
 * <p>Every add carries a unique dot {@code (origin, seq)}. A remove records only the dots the
 * remover had actually observed for that member; merging unions the adds and the removed dots.
 * An add the remover had not seen therefore survives the merge, which is the add-wins rule.
 * Removed dots are kept, not dropped, so a state that still contains the add cannot resurrect
 * the member later.</p>
 *
 * <p>The natural order of members is unsigned lexicographic by their bytes, which makes
 * {@link #members()} and {@link #encode()} deterministic.</p>
 *
 * <p>Wire format: an add-entry count as a big-endian {@code int}, then per member, sorted by
 * key bytes, a length-prefixed member, a dot count, and the dots; then a remove count and the
 * removed dots. A dot is a length-prefixed UTF-8 origin followed by a big-endian {@code long}
 * sequence.</p>
 */
final class OrSet {

    private static final int MAX_ORIGIN_KEY_BYTES = VersionVector.MAX_ORIGIN_KEY_BYTES;

    private static final int COUNT_BYTES = Integer.BYTES;
    private static final int LENGTH_BYTES = Integer.BYTES;
    private static final int SEQUENCE_BYTES = Long.BYTES;
    /** Smallest possible dot: a one-byte origin, its length, and the sequence. */
    private static final int MIN_DOT_BYTES = LENGTH_BYTES + 1 + SEQUENCE_BYTES;
    /** Smallest possible add entry: an empty member, a dot count, and one dot. */
    private static final int MIN_MEMBER_BYTES = LENGTH_BYTES + COUNT_BYTES + MIN_DOT_BYTES;

    private static final OrSet EMPTY = new OrSet(new TreeMap<>(), new TreeSet<>());

    private final SortedMap<ByteKey, SortedSet<Dot>> adds;
    private final SortedSet<Dot> removes;

    private OrSet(SortedMap<ByteKey, SortedSet<Dot>> adds, SortedSet<Dot> removes) {
        TreeMap<ByteKey, SortedSet<Dot>> copiedAdds = new TreeMap<>();
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : adds.entrySet()) {
            copiedAdds.put(entry.getKey(), new TreeSet<>(entry.getValue()));
        }
        this.adds = Collections.unmodifiableSortedMap(copiedAdds);
        this.removes = Collections.unmodifiableSortedSet(new TreeSet<>(removes));
    }

    static OrSet empty() {
        return EMPTY;
    }

    /** Returns a set with the add dot {@code (origin, seq)} for {@code member}. */
    OrSet add(byte[] member, String origin, long seq) {
        ByteKey key = new ByteKey(member);
        Dot dot = new Dot(origin, seq);
        SortedSet<Dot> current = adds.get(key);
        if (current != null && current.contains(dot)) {
            return this;
        }
        TreeMap<ByteKey, SortedSet<Dot>> nextAdds = copyAdds();
        nextAdds.computeIfAbsent(key, ignored -> new TreeSet<>()).add(dot);
        return new OrSet(nextAdds, removes);
    }

    /**
     * Returns a set with every dot currently observed for {@code member} marked removed. A
     * member that is not present is left unchanged.
     */
    OrSet remove(byte[] member) {
        ByteKey key = new ByteKey(member);
        SortedSet<Dot> observed = adds.get(key);
        if (observed == null || observed.isEmpty()) {
            return this;
        }
        TreeSet<Dot> nextRemoves = new TreeSet<>(removes);
        if (!nextRemoves.addAll(observed)) {
            return this;
        }
        return new OrSet(adds, nextRemoves);
    }

    /** Returns the union of the adds and of the removed dots. */
    OrSet merge(OrSet other) {
        Objects.requireNonNull(other, "other");
        if (other == this || (other.adds.isEmpty() && other.removes.isEmpty())) {
            return this;
        }
        if (adds.isEmpty() && removes.isEmpty()) {
            return other;
        }
        TreeMap<ByteKey, SortedSet<Dot>> mergedAdds = copyAdds();
        boolean changed = false;
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : other.adds.entrySet()) {
            SortedSet<Dot> local = mergedAdds.get(entry.getKey());
            if (local == null) {
                mergedAdds.put(entry.getKey(), new TreeSet<>(entry.getValue()));
                changed = true;
            } else if (local.addAll(entry.getValue())) {
                changed = true;
            }
        }
        TreeSet<Dot> mergedRemoves = new TreeSet<>(removes);
        if (mergedRemoves.addAll(other.removes)) {
            changed = true;
        }
        return changed ? new OrSet(mergedAdds, mergedRemoves) : this;
    }

    /** Returns the members with at least one dot that has not been removed, in key order. */
    List<byte[]> members() {
        List<byte[]> members = new ArrayList<>();
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : adds.entrySet()) {
            for (Dot dot : entry.getValue()) {
                if (!removes.contains(dot)) {
                    members.add(entry.getKey().bytes());
                    break;
                }
            }
        }
        return List.copyOf(members);
    }

    byte[] encode() {
        ByteBuffer buffer = ByteBuffer.allocate(encodedSize());
        buffer.putInt(adds.size());
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : adds.entrySet()) {
            byte[] member = entry.getKey().bytes();
            buffer.putInt(member.length);
            buffer.put(member);
            buffer.putInt(entry.getValue().size());
            for (Dot dot : entry.getValue()) {
                putDot(buffer, dot);
            }
        }
        buffer.putInt(removes.size());
        for (Dot dot : removes) {
            putDot(buffer, dot);
        }
        return buffer.array();
    }

    static OrSet decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        ByteBuffer buffer = ByteBuffer.wrap(data);
        if (buffer.remaining() < COUNT_BYTES) {
            throw new IllegalArgumentException("set bytes are truncated");
        }
        int memberCount = buffer.getInt();
        if (memberCount < 0 || memberCount > buffer.remaining() / MIN_MEMBER_BYTES) {
            throw new IllegalArgumentException("set member count out of bounds: " + memberCount);
        }
        TreeMap<ByteKey, SortedSet<Dot>> decodedAdds = new TreeMap<>();
        for (int i = 0; i < memberCount; i++) {
            if (buffer.remaining() < LENGTH_BYTES) {
                throw new IllegalArgumentException("set member length is truncated");
            }
            int memberLength = buffer.getInt();
            if (memberLength < 0 || memberLength > buffer.remaining()) {
                throw new IllegalArgumentException(
                        "set member length out of bounds: " + memberLength);
            }
            byte[] member = new byte[memberLength];
            buffer.get(member);

            if (buffer.remaining() < COUNT_BYTES) {
                throw new IllegalArgumentException("set dot count is truncated");
            }
            int dotCount = buffer.getInt();
            if (dotCount <= 0 || dotCount > buffer.remaining() / MIN_DOT_BYTES) {
                throw new IllegalArgumentException("set dot count out of bounds: " + dotCount);
            }
            TreeSet<Dot> dots = new TreeSet<>();
            for (int d = 0; d < dotCount; d++) {
                if (!dots.add(readDot(buffer))) {
                    throw new IllegalArgumentException("duplicate dot in set member");
                }
            }
            if (decodedAdds.put(new ByteKey(member), dots) != null) {
                throw new IllegalArgumentException("duplicate member in set");
            }
        }

        if (buffer.remaining() < COUNT_BYTES) {
            throw new IllegalArgumentException("set remove count is truncated");
        }
        int removeCount = buffer.getInt();
        if (removeCount < 0 || removeCount > buffer.remaining() / MIN_DOT_BYTES) {
            throw new IllegalArgumentException("set remove count out of bounds: " + removeCount);
        }
        TreeSet<Dot> decodedRemoves = new TreeSet<>();
        for (int i = 0; i < removeCount; i++) {
            if (!decodedRemoves.add(readDot(buffer))) {
                throw new IllegalArgumentException("duplicate removed dot in set");
            }
        }
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("set has trailing bytes");
        }
        return decodedAdds.isEmpty() && decodedRemoves.isEmpty()
                ? empty()
                : new OrSet(decodedAdds, decodedRemoves);
    }

    private TreeMap<ByteKey, SortedSet<Dot>> copyAdds() {
        TreeMap<ByteKey, SortedSet<Dot>> copy = new TreeMap<>();
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : adds.entrySet()) {
            copy.put(entry.getKey(), new TreeSet<>(entry.getValue()));
        }
        return copy;
    }

    private int encodedSize() {
        int size = COUNT_BYTES;
        for (Map.Entry<ByteKey, SortedSet<Dot>> entry : adds.entrySet()) {
            size = Math.addExact(size, LENGTH_BYTES);
            size = Math.addExact(size, entry.getKey().length());
            size = Math.addExact(size, COUNT_BYTES);
            for (Dot dot : entry.getValue()) {
                size = Math.addExact(size, dotSize(dot));
            }
        }
        size = Math.addExact(size, COUNT_BYTES);
        for (Dot dot : removes) {
            size = Math.addExact(size, dotSize(dot));
        }
        return size;
    }

    private static int dotSize(Dot dot) {
        return Math.addExact(LENGTH_BYTES,
                Math.addExact(utf8Length(dot.origin()), SEQUENCE_BYTES));
    }

    private static void putDot(ByteBuffer buffer, Dot dot) {
        byte[] origin = dot.origin().getBytes(StandardCharsets.UTF_8);
        buffer.putInt(origin.length);
        buffer.put(origin);
        buffer.putLong(dot.seq());
    }

    private static Dot readDot(ByteBuffer buffer) {
        if (buffer.remaining() < LENGTH_BYTES) {
            throw new IllegalArgumentException("set dot origin length is truncated");
        }
        int originLength = buffer.getInt();
        if (originLength <= 0 || originLength > MAX_ORIGIN_KEY_BYTES
                || originLength > buffer.remaining()) {
            throw new IllegalArgumentException("set dot origin length out of bounds: "
                    + originLength);
        }
        byte[] originBytes = new byte[originLength];
        buffer.get(originBytes);
        if (buffer.remaining() < SEQUENCE_BYTES) {
            throw new IllegalArgumentException("set dot sequence is truncated");
        }
        long seq = buffer.getLong();
        return new Dot(new String(originBytes, StandardCharsets.UTF_8), seq);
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

    /** A unique add identifier: the origin that produced it and its sequence there. */
    record Dot(String origin, long seq) implements Comparable<Dot> {

        Dot {
            requireOrigin(origin);
            if (seq < 0L) {
                throw new IllegalArgumentException("dot sequence must not be negative");
            }
        }

        @Override
        public int compareTo(Dot other) {
            int byOrigin = origin.compareTo(other.origin);
            return byOrigin != 0 ? byOrigin : Long.compare(seq, other.seq);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OrSet that
                && adds.equals(that.adds)
                && removes.equals(that.removes);
    }

    @Override
    public int hashCode() {
        return 31 * adds.hashCode() + removes.hashCode();
    }

    @Override
    public String toString() {
        return "OrSet{adds=" + adds + ", removes=" + removes + "}";
    }
}
