package org.openmesh.vm.store;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.openmesh.vm.transport.WireMessage;

/**
 * Bounded, per-origin record of applied operation sequences, used to deduplicate retried
 * {@code StoreOp}s that cannot rely on an entry's {@link VersionVector} (for example because the
 * entry was deleted and recreated, or the op was a no-op on an absent key).
 *
 * <p>An origin is the {@code (nodeId, storeEpoch)} pair rendered with {@link #originKey}; the
 * sequence is the accepting node's monotonic per-origin counter. Each origin keeps at most
 * {@link #DEFAULT_WINDOW} recently applied sequences in a bounded {@link LinkedHashMap}; the
 * oldest entry is evicted once the window is exceeded, so a very old retry (older than the
 * window) is no longer deduplicated. That is the documented bound: the entry's
 * {@link VersionVector} is the authoritative, unbounded check while the entry survives, and this
 * log is the bounded fallback for the cases the vector cannot cover.</p>
 *
 * <p>Sequences are monotonic per origin in practice, but the log does not assume it: it stores a
 * set of seen sequences, so an out-of-order delivery cannot cause a later sequence to be mistaken
 * for an earlier one.</p>
 */
final class DeltaLog {

    /** Default bound: at most 65,536 applied sequences are remembered per origin. */
    static final int DEFAULT_WINDOW = 65_536;

    private final int window;
    private final Map<String, LinkedHashMap<Long, Boolean>> applied = new ConcurrentHashMap<>();

    DeltaLog() {
        this(DEFAULT_WINDOW);
    }

    DeltaLog(int window) {
        if (window <= 0) {
            throw new IllegalArgumentException("window must be positive: " + window);
        }
        this.window = window;
    }

    /** Renders an origin key for {@code (nodeId, storeEpoch)}. Version-vector keys are strings. */
    static String originKey(String nodeId, long storeEpoch) {
        Objects.requireNonNull(nodeId, "nodeId");
        return nodeId + ":" + storeEpoch;
    }

    /** Renders the origin key of {@code opId}. */
    static String originKey(WireMessage.StoreOpId opId) {
        return originKey(opId.nodeId(), opId.storeEpoch());
    }

    /** Returns whether {@code opId} has already been recorded as applied. */
    boolean contains(WireMessage.StoreOpId opId) {
        Objects.requireNonNull(opId, "opId");
        LinkedHashMap<Long, Boolean> seen = applied.get(originKey(opId));
        return seen != null && seen.containsKey(opId.seq());
    }

    /** Records {@code opId} as applied, bounded by the window. */
    void record(WireMessage.StoreOpId opId) {
        Objects.requireNonNull(opId, "opId");
        LinkedHashMap<Long, Boolean> seen = applied.computeIfAbsent(originKey(opId),
                ignored -> new LinkedHashMap<>());
        synchronized (seen) {
            seen.put(opId.seq(), Boolean.TRUE);
            evictOldest(seen);
        }
    }

    /**
     * Returns whether {@code opId} is new, recording it as applied when it is. A subsequent call
     * with the same {@code opId} returns {@code false}.
     */
    boolean apply(WireMessage.StoreOpId opId) {
        Objects.requireNonNull(opId, "opId");
        String origin = originKey(opId);
        LinkedHashMap<Long, Boolean> seen = applied.computeIfAbsent(origin,
                ignored -> new LinkedHashMap<>());
        synchronized (seen) {
            boolean added = seen.putIfAbsent(opId.seq(), Boolean.TRUE) == null;
            if (added) {
                evictOldest(seen);
            }
            return added;
        }
    }

    private void evictOldest(LinkedHashMap<Long, Boolean> seen) {
        while (seen.size() > window) {
            Iterator<Long> oldest = seen.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }
}
