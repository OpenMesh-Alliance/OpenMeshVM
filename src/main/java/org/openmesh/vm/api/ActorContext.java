package org.openmesh.vm.api;

import java.util.Objects;
import java.util.function.BiConsumer;
import org.openmesh.vm.store.ClusterStore;

/** Everything an actor may use while handling a message. */
public final class ActorContext {

    private final ActorId self;
    private final String nodeId;
    private final ActorState state;
    private final BiConsumer<ActorId, byte[]> sender;
    private final ClusterStore store;

    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender) {
        this(self, nodeId, state, sender, null);
    }

    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender, ClusterStore store) {
        this.self = Objects.requireNonNull(self, "self");
        this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
        this.state = Objects.requireNonNull(state, "state");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.store = store;
    }

    public ActorId self() {
        return self;
    }

    public String nodeId() {
        return nodeId;
    }

    public ActorState state() {
        return state;
    }

    /**
     * The node's {@link ClusterStore}, available to actor code only when the store is enabled.
     *
     * @return the store facade
     * @throws IllegalStateException when the store is not enabled on this node
     */
    public ClusterStore store() {
        if (store == null) {
            throw new IllegalStateException("store is not enabled");
        }
        return store;
    }

    /** Fire-and-forget message to another actor, routed by the cluster. */
    public void send(ActorId target, byte[] payload) {
        sender.accept(target, payload);
    }
}
