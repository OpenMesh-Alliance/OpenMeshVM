package org.openmesh.vm.api;

/**
 * Actor behavior.
 *
 * <p>Implementations MUST be stateless: no mutable Java fields. Everything the actor remembers
 * belongs in {@link ActorContext#state()}, which is off-heap memory the runtime can move and
 * replicate. A behavior instance is created once per actor and reused for every message.</p>
 */
@FunctionalInterface
public interface Actor {

    void onMessage(ActorContext context, Message message) throws Exception;
}
