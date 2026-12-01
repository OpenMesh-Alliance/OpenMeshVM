package org.openmesh.vm.transport;

/** Raised when a frame cannot be decoded into a known message, or an unknown type is encoded. */
public final class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
