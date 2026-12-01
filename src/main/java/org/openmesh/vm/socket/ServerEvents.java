package org.openmesh.vm.socket;

import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * The only observability seam of the socket layer.
 *
 * <p>The library never logs. Every method has a no-op default, and
 * {@link #NOOP} is the default sink. Events are delivered <em>inline on the thread that owns the
 * fact</em> and must return promptly. Handlers must not re-enter the server lifecycle
 * ({@code start/stop/suspend/resume}) from an event method; closing a connection is allowed.</p>
 */
public interface ServerEvents {

    /** Sink used when the application registers none. */
    ServerEvents NOOP = new ServerEvents() {
    };

    /** The listener bound to an address. */
    default void listenerBound(ListenerInfo info) {
    }

    /** A connection was admitted and is about to be handled. */
    default void accepted(InetSocketAddress remote, int activeConnections) {
    }

    /** The accept loop failed; it keeps running. */
    default void acceptFailed(IOException cause) {
    }

    /** A connection was closed because no slot was free within the retry budget. */
    default void rejectedOverLimit(InetSocketAddress remote, long waitedMillis) {
    }

    /** A connection ended; exactly one of these is emitted per connection. */
    default void closed(InetSocketAddress remote, CloseReason reason, Throwable cause) {
    }

    /** The listener is closed and active connections are draining. */
    default void draining(int activeConnections) {
    }

    /** The drain finished, with how many connections were cut and how many threads refused to exit. */
    default void drained(boolean finished, int cut, int stuckThreads) {
    }

    /** The server stopped accepting; existing connections keep running. */
    default void suspended() {
    }

    /** The server is accepting again. */
    default void resumed() {
    }
}
