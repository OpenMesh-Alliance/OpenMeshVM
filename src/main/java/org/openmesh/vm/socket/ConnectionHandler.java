package org.openmesh.vm.socket;

import java.io.IOException;

/**
 * The application contract: two methods, no lifecycle of its own.
 *
 * <p>{@link #onConnection(Connection)} runs on the connection's own thread and returns when the
 * connection is done. The reason for the close is taken from what escapes it: let
 * {@code EOFException} and {@code SocketTimeoutException} propagate so the event can name the
 * cause truthfully.</p>
 */
public interface ConnectionHandler {

    void onConnection(Connection connection) throws IOException;

    /** Called after the handler returned, on the same thread, before the thread exits. */
    default void onClose(Connection connection, CloseReason reason) {
    }
}
