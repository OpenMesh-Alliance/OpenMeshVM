package org.openmesh.vm.socket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The socket seam: everything above it is lifecycle, everything below it is a socket family.
 *
 * <p>v1 ships plain TCP only. TLS becomes a second implementation later without touching
 * accept, limits, drain, or events; transports that negotiate on connect implement
 * {@link #handshake(Socket)}.</p>
 */
public interface Transport {

    ServerSocket listen(SocketServerConfig config) throws IOException;

    Socket accept(ServerSocket listener) throws IOException;

    /** Optional negotiation after accept (TLS); plain TCP does nothing. */
    default void handshake(Socket socket) throws IOException {
    }

    void close(ServerSocket listener);

    ListenerInfo sockname(ServerSocket listener);

    InetSocketAddress peername(Socket socket);
}
