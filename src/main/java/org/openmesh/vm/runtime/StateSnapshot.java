package org.openmesh.vm.runtime;

import java.util.Objects;
import org.openmesh.vm.api.ActorId;

/** Immutable read of an actor's state at one point in time. */
public final class StateSnapshot {

    private final ActorId actor;
    private final String ownerNode;
    private final long epoch;
    private final long version;
    private final byte[] state;
    private final int mailboxSize;

    public StateSnapshot(ActorId actor, String ownerNode, long version, byte[] state,
                         int mailboxSize) {
        this(actor, ownerNode, 0L, version, state, mailboxSize, false);
    }

    public StateSnapshot(ActorId actor, String ownerNode, long epoch, long version, byte[] state,
                         int mailboxSize) {
        this(actor, ownerNode, epoch, version, state, mailboxSize, false);
    }

    /** Wraps an array already owned by the snapshot without a second copy. */
    static StateSnapshot trusted(ActorId actor, String ownerNode, long version, byte[] state,
                                 int mailboxSize) {
        return new StateSnapshot(actor, ownerNode, 0L, version, state, mailboxSize, true);
    }

    static StateSnapshot trusted(ActorId actor, String ownerNode, long epoch, long version,
                                 byte[] state, int mailboxSize) {
        return new StateSnapshot(actor, ownerNode, epoch, version, state, mailboxSize, true);
    }

    private StateSnapshot(ActorId actor, String ownerNode, long epoch, long version, byte[] state,
                          int mailboxSize, boolean owned) {
        this.actor = Objects.requireNonNull(actor, "actor");
        this.ownerNode = Objects.requireNonNull(ownerNode, "ownerNode");
        this.epoch = epoch;
        this.version = version;
        Objects.requireNonNull(state, "state");
        // The public constructor must not retain a caller-owned array; internal query paths
        // already own a fresh copy and transfer it without duplicating it again.
        this.state = owned ? state : state.clone();
        this.mailboxSize = mailboxSize;
    }

    public ActorId actor() {
        return actor;
    }

    public String ownerNode() {
        return ownerNode;
    }

    public long epoch() {
        return epoch;
    }

    public long version() {
        return version;
    }

    public byte[] state() {
        return state;
    }

    public int mailboxSize() {
        return mailboxSize;
    }
}
