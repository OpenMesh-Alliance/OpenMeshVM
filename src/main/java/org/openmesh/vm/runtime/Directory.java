package org.openmesh.vm.runtime;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.openmesh.vm.api.ActorId;

/** Replicated, eventually consistent actor directory. */
final class Directory {

    private final ConcurrentHashMap<ActorId, Placement> placements = new ConcurrentHashMap<>();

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
                return candidate;
            }
            return existing;
        });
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
            return placements.remove(actor, current);
        }
        return false;
    }

    int size() {
        return placements.size();
    }
}
