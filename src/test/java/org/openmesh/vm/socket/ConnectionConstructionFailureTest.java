package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ConnectionConstructionFailureTest {

    @Test
    void aNonInternetPeerAddressIsRejectedAsIOException() throws Exception {
        try (ServerSocket listener = new ServerSocket(0);
                Socket client = new Socket("127.0.0.1", listener.getLocalPort());
                Socket accepted = listener.accept()) {
            Socket wrapped = new ForeignAddressSocket(accepted);
            assertThrows(IOException.class, () -> new Connection(wrapped),
                    "a non-INET address family must not crash with ClassCastException");
        }
    }

    @Test
    void aRefusedConstructionReleasesTheReservation() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> handled.incrementAndGet());
        ServerSocket incoming = new ServerSocket(0);
        Socket client = new Socket("127.0.0.1", incoming.getLocalPort());
        Socket accepted = incoming.accept();
        Transport transport = new Transport() {
            private boolean first = true;

            @Override
            public ServerSocket listen(SocketServerConfig config) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Socket accept(ServerSocket listener) throws IOException {
                if (first) {
                    first = false;
                    return new ForeignAddressSocket(accepted);
                }
                throw new IOException("no more sockets in this test");
            }

            @Override
            public void close(ServerSocket listener) {
            }

            @Override
            public ListenerInfo sockname(ServerSocket listener) {
                return new ListenerInfo(new InetSocketAddress("127.0.0.1", listener.getLocalPort()));
            }

            @Override
            public InetSocketAddress peername(Socket socket) {
                return null;
            }
        };
        Acceptor acceptor = new Acceptor(server, transport, incoming, 1_000);
        Thread thread = new Thread(acceptor, "foreign-address-acceptor");
        thread.setDaemon(true);
        try {
            thread.start();
            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                    "the reservation is released, got " + server.activeConnections());
            assertEquals(0, handled.get(), "the handler never ran");
        } finally {
            acceptor.stop();
            client.close();
            incoming.close();
            server.stop(Duration.ofMillis(200));
        }
    }

    /** Wraps a real connected socket and reports a non-INET peer address. */
    private static final class ForeignAddressSocket extends Socket {

        private final Socket delegate;

        private ForeignAddressSocket(Socket delegate) {
            this.delegate = delegate;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return delegate.getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return delegate.getOutputStream();
        }

        @Override
        public InetAddress getInetAddress() {
            return delegate.getInetAddress();
        }

        @Override
        public SocketAddress getRemoteSocketAddress() {
            return new SocketAddress() {
            };
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
