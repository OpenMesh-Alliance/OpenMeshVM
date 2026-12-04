package org.openmesh.vm.api;

/**
 * An actor that answers request/reply messages.
 *
 * <p>Asks are delivered here instead of {@link Actor#onMessage}; tells still go to
 * {@code onMessage}. The actor must answer exactly once through the supplied {@link Reply}.</p>
 */
public interface RequestActor extends Actor {

    /** Handles one ask. The reply handle is valid only for this call. */
    void onRequest(ActorContext context, Message message, Reply reply);
}
