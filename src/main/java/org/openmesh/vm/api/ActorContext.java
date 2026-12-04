package org.openmesh.vm.api;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/** Everything an actor may use while handling a message. */
public final class ActorContext {

    private final ActorId self;
    private final String nodeId;
    private final ActorState state;
    private final BiConsumer<ActorId, byte[]> sender;
    private final BiPredicate<Long, byte[]> endpointSender;

    /**
     * @apiNote Runtime-internal. Actors receive a context from the runtime and must not construct
     *     one; the constructor is public only because the runtime lives in another package.
     */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender) {
        this(self, nodeId, state, sender, (endpointId, payload) -> false);
    }

    /**
     * @apiNote Runtime-internal; see the four-argument constructor.
     */
    public ActorContext(ActorId self, String nodeId, ActorState state,
                        BiConsumer<ActorId, byte[]> sender,
                        BiPredicate<Long, byte[]> endpointSender) {
        this.self = Objects.requireNonNull(self, "self");
        this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
        this.state = Objects.requireNonNull(state, "state");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.endpointSender = Objects.requireNonNull(endpointSender, "endpointSender");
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

    /** Fire-and-forget message to another actor, routed by the cluster. */
    public void send(ActorId target, byte[] payload) {
        sender.accept(target, payload);
    }

    /** Pushes bytes to a node-local endpoint; false when it is unknown or refused. */
    public boolean sendEndpoint(long endpointId, byte[] payload) {
        return endpointSender.test(endpointId, payload);
    }
}
