package org.openmesh.vm.runtime;

import java.util.Objects;
import org.openmesh.vm.api.ActorId;

/** Immutable read of an actor's state at one point in time. */
public record StateSnapshot(ActorId actor, String ownerNode, long version, byte[] state,
                            int mailboxSize) {

    public StateSnapshot {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(ownerNode, "ownerNode");
        Objects.requireNonNull(state, "state");
        state = state.clone();
    }

    @Override
    public byte[] state() {
        return state.clone();
    }
}
