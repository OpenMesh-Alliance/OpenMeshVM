package org.openmesh.vm.socket;

/**
 * Why a connection ended.
 *
 * <p>The library never reads the socket, so the reason comes from what escapes the handler
 * ({@code EOFException} is the peer closing, {@code SocketTimeoutException} a read timeout) or
 * from the library's own intent ({@link #CLOSED_BY_APP}, {@link #DRAIN_TIMEOUT}). A handler that
 * swallows an {@code EOFException} and returns normally is reported as
 * {@link #HANDLER_RETURNED}; that is documented behaviour, not a guess.</p>
 */
public enum CloseReason {
    /** The handler returned normally. */
    HANDLER_RETURNED,
    /** The handler saw end-of-stream from the peer. */
    PEER_CLOSED,
    /** The read timeout expired. */
    TIMEOUT,
    /** The handler saw another I/O failure. */
    IO_ERROR,
    /** The handler threw a runtime exception. */
    HANDLER_FAILED,
    /** The application closed the connection from outside the handler. */
    CLOSED_BY_APP,
    /** The transport's optional negotiation did not finish inside the handshake timeout. */
    HANDSHAKE_TIMEOUT,
    /** The connection was still open when the drain deadline expired. */
    DRAIN_TIMEOUT
}
