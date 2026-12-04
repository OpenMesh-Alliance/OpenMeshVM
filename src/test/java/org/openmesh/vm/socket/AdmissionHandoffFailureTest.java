package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

class AdmissionHandoffFailureTest {

    @Test
    void aFailedHandoffFromTheAdmissionThreadReleasesTheSlot() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(1)
                        .maxConnectionsRetryCount(20)
                        .maxConnectionsRetryWait(Duration.ofMillis(50))
                        .build(),
                connection -> {
                    handled.incrementAndGet();
                    connection.in().read();
                });

        ServerSocket incoming = new ServerSocket(0);
        Socket secondClient = new Socket("127.0.0.1", incoming.getLocalPort());
        Socket secondAccepted = incoming.accept();
        FlakySocket flaky = new FlakySocket(secondAccepted);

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
                    return flaky;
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
        Thread acceptorThread = new Thread(acceptor, "admission-failure-acceptor");
        acceptorThread.setDaemon(true);

        Socket firstClient = new Socket("127.0.0.1", server.port());
        try {
            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 1,
                    "first connection holds the only slot");
            acceptorThread.start();
            TestSupport.await(Duration.ofSeconds(5), () -> flaky.remoteCalls() >= 1,
                    "the throttled socket reached an admission thread");

            firstClient.close();
            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                    "the failed handoff returned the slot, got " + server.activeConnections());
            assertEquals(1, handled.get(), "the failed socket never reached a handler");
            secondClient.setSoTimeout(2_000);
            assertEquals(-1, secondClient.getInputStream().read(),
                    "the failed handoff closed the socket");
        } finally {
            acceptor.stop();
            firstClient.close();
            secondClient.close();
            incoming.close();
            server.stop(Duration.ofMillis(200));
        }
    }

    /** Reports a usable remote address once, then fails like an exhausted thread budget. */
    private static final class FlakySocket extends Socket {

        private final Socket delegate;
        private final AtomicInteger remoteCalls = new AtomicInteger();

        private FlakySocket(Socket delegate) {
            this.delegate = delegate;
        }

        int remoteCalls() {
            return remoteCalls.get();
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
            if (remoteCalls.incrementAndGet() >= 2) {
                throw new IllegalStateException("simulated thread budget exhaustion");
            }
            return delegate.getRemoteSocketAddress();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
