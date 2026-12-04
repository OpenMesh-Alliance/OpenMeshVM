package org.openmesh.vm.api;

/** A durable ask could not be acknowledged by a live replica. */
public final class UnreplicatedException extends IllegalStateException {

    public UnreplicatedException(String message) {
        super(message);
    }
}
