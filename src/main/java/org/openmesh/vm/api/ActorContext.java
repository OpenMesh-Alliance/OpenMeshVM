package org.openmesh.vm.api;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import org.openmesh.vm.store.ClusterStore;

/** Everything an actor may use while handling a message. */
public final class ActorContext {

    private final ActorId self;
    private final String nodeId;
    private final ActorState state;
    private final BiConsumer<ActorId, byte[]> sender;
    private final BiPredicate<Long, byte[]> endpointSender;
    private final ClusterStore store;

    /**
     * @apiNote Runtime-internal. Actors receive a context from the runtime and must not construct
     *     one; the constructor is public only because the runtime lives in another package.
     */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender) {
        this(self, nodeId, state, sender, (endpointId, payload) -> false, null);
    }

    /** Runtime-internal constructor with a local push endpoint sink. */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender,
                        BiPredicate<Long, byte[]> endpointSender) {
        this(self, nodeId, state, sender, endpointSender, null);
    }

    /** Runtime-internal constructor with the node's store. */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender, ClusterStore store) {
        this(self, nodeId, state, sender, (endpointId, payload) -> false, store);
    }

    /** Runtime-internal canonical constructor. */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender,
                        BiPredicate<Long, byte[]> endpointSender, ClusterStore store) {
        this.self = Objects.requireNonNull(self, "self");
        this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
        this.state = Objects.requireNonNull(state, "state");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.endpointSender = Objects.requireNonNull(endpointSender, "endpointSender");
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

    /** Pushes bytes to a node-local endpoint; false when it is unknown or refused. */
    public boolean sendEndpoint(long endpointId, byte[] payload) {
        return endpointSender.test(endpointId, payload);
    }
}
