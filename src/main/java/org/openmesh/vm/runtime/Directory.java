package org.openmesh.vm.runtime;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openmesh.vm.api.ActorId;

/** Replicated, eventually consistent actor directory. */
final class Directory {

    private final ConcurrentHashMap<ActorId, Placement> placements = new ConcurrentHashMap<>();

    Optional<Placement> get(ActorId actor) {
        return Optional.ofNullable(placements.get(actor));
    }

    /**
     * Applies a placement if it is newer. Returns true when the directory changed.
     *
     * <p>Convergence rule: higher epoch wins; on equal epochs the lexicographically greater node
     * id wins. Both the old and the new owner apply the same rule, so they agree.</p>
     */
    boolean apply(Placement candidate) {
        AtomicBoolean changed = new AtomicBoolean(false);
        placements.compute(candidate.actor(), (actor, existing) -> {
            if (existing == null
                    || candidate.epoch() > existing.epoch()
                    || (candidate.epoch() == existing.epoch()
                        && candidate.nodeId().compareTo(existing.nodeId()) > 0)) {
                if (!candidate.equals(existing)) {
                    changed.set(true);
                }
                return candidate;
            }
            return existing;
        });
        return changed.get();
    }

    List<Placement> snapshot() {
        return List.copyOf(placements.values());
    }

    void remove(ActorId actor) {
        placements.remove(actor);
    }

    int size() {
        return placements.size();
    }
}
