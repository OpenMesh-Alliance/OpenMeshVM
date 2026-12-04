package org.openmesh.vm.runtime;

import java.util.Objects;
import org.openmesh.vm.api.ActorId;

/**
 * Where an actor lives and how authoritative that answer is.
 *
 * <p>Epochs are monotonically increasing per actor. A higher epoch always wins; equal epochs are
 * resolved by node id so all nodes converge without a coordinator.</p>
 */
public record Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type,
                        int stateCapacity, boolean deleted) {

    public Placement {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(type, "type");
        if (epoch <= 0) {
            throw new IllegalArgumentException("epoch must be positive");
        }
        if (!org.openmesh.vm.memory.SizeClasses.isClass(stateCapacity)) {
            throw new IllegalArgumentException(
                    "stateCapacity must be one of the size classes, got " + stateCapacity);
        }
    }

    /** Compatibility constructor for callers that predate per-actor capacity and tombstones. */
    public Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type) {
        this(actor, nodeId, epoch, durable, type, 1024, false);
    }
}
