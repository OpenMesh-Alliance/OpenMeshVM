package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Hybrid logical clock stamp used to order last-writer-wins decisions.
 *
 * <p>The stamp is ordered by physical time, then by the logical counter, then by node id. The
 * node id is the final tie-break, so two stamps with the same time always compare the same way
 * on every node. Stamps are monotonic even when the wall clock jumps backwards: {@link #tick}
 * keeps the previous physical time and advances the logical part instead.</p>
 *
 * <p>Wire format: the physical time as a big-endian {@code long}, the logical part as a
 * big-endian {@code int}, and the node id as an unsigned 16-bit length followed by UTF-8 bytes.
 * Node ids are bounded to {@link #MAX_NODE_ID_BYTES} encoded bytes.</p>
 */
record Hlc(long physicalMillis, int logical, String nodeId) implements Comparable<Hlc> {

    /** Longest accepted node id in UTF-8 bytes. */
    static final int MAX_NODE_ID_BYTES = 255;

    private static final int HEADER_BYTES = Long.BYTES + Integer.BYTES + Short.BYTES;

    Hlc {
        Objects.requireNonNull(nodeId, "nodeId");
        if (nodeId.isBlank()) {
            throw new IllegalArgumentException("node id must not be blank");
        }
        if (utf8Length(nodeId) > MAX_NODE_ID_BYTES) {
            throw new IllegalArgumentException(
                    "node id must be at most " + MAX_NODE_ID_BYTES + " UTF-8 bytes");
        }
    }

    /**
     * Returns the next stamp for {@code nodeId} at wall-clock time {@code nowMillis}, following
     * {@code previous}. A {@code null} previous starts a new clock. When the physical part does
     * not advance (the clock stands still or moves backwards), the logical counter advances
     * instead.
     */
    static Hlc tick(Hlc previous, long nowMillis, String nodeId) {
        if (previous == null) {
            return new Hlc(nowMillis, 0, nodeId);
        }
        long physical = Math.max(previous.physicalMillis, nowMillis);
        if (physical != previous.physicalMillis) {
            return new Hlc(physical, 0, nodeId);
        }
        if (previous.logical == Integer.MAX_VALUE) {
            // Exhausting the logical part must not break monotonicity; borrow one millisecond.
            if (physical == Long.MAX_VALUE) {
                throw new IllegalStateException("HLC exhausted");
            }
            return new Hlc(physical + 1, 0, nodeId);
        }
        return new Hlc(physical, previous.logical + 1, nodeId);
    }

    /** Returns the later of the two stamps. */
    Hlc merge(Hlc other) {
        Objects.requireNonNull(other, "other");
        return compareTo(other) >= 0 ? this : other;
    }

    byte[] encode() {
        byte[] nodeBytes = nodeId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buffer = ByteBuffer.allocate(HEADER_BYTES + nodeBytes.length);
        buffer.putLong(physicalMillis);
        buffer.putInt(logical);
        buffer.putShort((short) nodeBytes.length);
        buffer.put(nodeBytes);
        return buffer.array();
    }

    static Hlc decode(byte[] data) {
        Objects.requireNonNull(data, "data");
        if (data.length < HEADER_BYTES) {
            throw new IllegalArgumentException("HLC bytes are truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data);
        long physical = buffer.getLong();
        int logical = buffer.getInt();
        int length = Short.toUnsignedInt(buffer.getShort());
        if (length == 0 || length > MAX_NODE_ID_BYTES) {
            throw new IllegalArgumentException("HLC node id length out of bounds: " + length);
        }
        if (buffer.remaining() != length) {
            throw new IllegalArgumentException("HLC byte length does not match the node id");
        }
        byte[] nodeBytes = new byte[length];
        buffer.get(nodeBytes);
        return new Hlc(physical, logical, new String(nodeBytes, StandardCharsets.UTF_8));
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public int compareTo(Hlc other) {
        int byPhysical = Long.compare(physicalMillis, other.physicalMillis);
        if (byPhysical != 0) {
            return byPhysical;
        }
        int byLogical = Integer.compare(logical, other.logical);
        if (byLogical != 0) {
            return byLogical;
        }
        return nodeId.compareTo(other.nodeId);
    }
}
