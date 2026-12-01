package org.openmesh.vm.socket;

/** A server could not be started. */
public class SocketServerException extends RuntimeException {

    public SocketServerException(String message, Throwable cause) {
        super(message, cause);
    }

    public SocketServerException(String message) {
        super(message);
    }
}
