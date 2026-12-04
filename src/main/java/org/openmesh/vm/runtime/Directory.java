package org.openmesh.vm.runtime;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.openmesh.vm.api.ActorId;

/** Replicated, eventually consistent actor directory. */
final class Directory {

    private final ConcurrentHashMap<ActorId, Placement> placements = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ActorId, Long> tombstoneAt = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong version =
            new java.util.concurrent.atomic.AtomicLong();
    private final LongSupplier nowNanos;

    Directory() {
        this(System::nanoTime);
    }

    Directory(LongSupplier nowNanos) {
        this.nowNanos = java.util.Objects.requireNonNull(nowNanos, "nowNanos");
    }

    Optional<Placement> get(ActorId actor) {
        return Optional.ofNullable(placements.get(actor));
    }

    /**
     * Applies a placement if it is newer.
     *
     * <p>Convergence rule: higher epoch wins; on equal epochs the lexicographically greater node
     * id wins. Both the old and the new owner apply the same rule, so they agree.</p>
     */
    void apply(Placement candidate) {
        placements.compute(candidate.actor(), (actor, existing) -> {
            if (existing == null
                    || candidate.epoch() > existing.epoch()
                    || (candidate.epoch() == existing.epoch()
                        && candidate.nodeId().compareTo(existing.nodeId()) > 0)) {
                version.incrementAndGet();
                return candidate;
            }
            return existing;
        });
        if (placements.get(candidate.actor()) == candidate) {
            if (candidate.deleted()) {
                tombstoneAt.put(candidate.actor(), nowNanos.getAsLong());
            } else {
                tombstoneAt.remove(candidate.actor());
            }
        }
    }

    /** Drops deleted placements older than {@code ttlNanos}; live placements are untouched. */
    void gcTombstones(long ttlNanos) {
        long now = nowNanos.getAsLong();
        for (Map.Entry<ActorId, Long> entry : tombstoneAt.entrySet()) {
            if (now - entry.getValue() < ttlNanos) {
                continue;
            }
            Placement placement = placements.get(entry.getKey());
            if (placement == null || !placement.deleted()) {
                tombstoneAt.remove(entry.getKey(), entry.getValue());
                continue;
            }
            if (placements.remove(entry.getKey(), placement)) {
                tombstoneAt.remove(entry.getKey(), entry.getValue());
                version.incrementAndGet();
            }
        }
    }

    int tombstoneCount() {
        return tombstoneAt.size();
    }

    /** Monotonic counter bumped whenever a placement actually changes. */
    long version() {
        return version.get();
    }

    List<Placement> snapshot() {
        return List.copyOf(placements.values());
    }

    /**
     * Removes a placement only when it still belongs to the given node and epoch. A promotion
     * broadcast that lands while a dead node's entries are being cleaned up must survive.
     */
    boolean removeIf(ActorId actor, String nodeId, long epoch) {
        Placement current = placements.get(actor);
        if (current != null && current.nodeId().equals(nodeId) && current.epoch() == epoch) {
            boolean removed = placements.remove(actor, current);
            if (removed) {
                tombstoneAt.remove(actor);
            }
            return removed;
        }
        return false;
    }

    /** Removes the entry only if it still equals {@code expected}; safe against a concurrent update. */
    boolean remove(ActorId actor, Placement expected) {
        return placements.remove(actor, expected);
    }

    int size() {
        return placements.size();
    }
}
