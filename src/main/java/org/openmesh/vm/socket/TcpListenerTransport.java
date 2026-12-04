package org.openmesh.vm.socket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Plain TCP: the only transport in v1. */
final class TcpListenerTransport implements Transport {

    @Override
    public ServerSocket listen(SocketServerConfig config) throws IOException {
        ServerSocket listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress(config.host(), config.port()));
        return listener;
    }

    @Override
    public Socket accept(ServerSocket listener) throws IOException {
        Socket socket = listener.accept();
        try {
            socket.setTcpNoDelay(true);
        } catch (IOException ignored) {
            // A socket that rejects the option still works, just with Nagle delays.
        }
        return socket;
    }

    @Override
    public void close(ServerSocket listener) {
        try {
            listener.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    @Override
    public ListenerInfo sockname(ServerSocket listener) {
        return new ListenerInfo(new InetSocketAddress(listener.getInetAddress(),
                listener.getLocalPort()));
    }

    @Override
    public InetSocketAddress peername(Socket socket) {
        return (InetSocketAddress) socket.getRemoteSocketAddress();
    }
}
