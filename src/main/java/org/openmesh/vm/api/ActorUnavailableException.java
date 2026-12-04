package org.openmesh.vm.api;

/** The actor is unknown, removed, or could not accept the message. */
public final class ActorUnavailableException extends IllegalStateException {

    public ActorUnavailableException(String message) {
        super(message);
    }
}
