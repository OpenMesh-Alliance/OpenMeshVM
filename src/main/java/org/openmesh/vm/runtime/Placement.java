package org.openmesh.vm.runtime;

import java.util.Objects;
import org.openmesh.vm.api.ActorId;

/**
 * Where an actor lives and how authoritative that answer is.
 *
 * <p>Epochs are monotonically increasing per actor. A higher epoch always wins; equal epochs are
 * resolved by node id so all nodes converge without a coordinator.</p>
 */
public record Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type) {

    public Placement {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(type, "type");
        if (epoch <= 0) {
            throw new IllegalArgumentException("epoch must be positive");
        }
    }
}
