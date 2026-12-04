package org.openmesh.vm.api;

/** The ask did not produce a reply within the caller's deadline. The outcome is unknown. */
public final class AskTimeoutException extends RuntimeException {

    public AskTimeoutException(String message) {
        super(message);
    }
}
