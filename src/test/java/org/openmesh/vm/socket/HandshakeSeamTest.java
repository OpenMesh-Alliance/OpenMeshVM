package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class HandshakeSeamTest {

    @Test
    void theTransportHandshakeIsInvokedBeforeTheHandler() throws Exception {
        AtomicInteger handshakes = new AtomicInteger();
        AtomicInteger handled = new AtomicInteger();
        Transport transport = new DelegatingTransport() {
            @Override
            public void handshake(Socket socket) {
                handshakes.incrementAndGet();
            }
        };
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> handled.incrementAndGet(), transport)) {
            try (Socket ignored = new Socket("127.0.0.1", server.port())) {
                // connection is enough
            }
            TestSupport.await(Duration.ofSeconds(5), () -> handled.get() == 1, "handler ran");
            assertEquals(1, handshakes.get(), "the seam was invoked exactly once");
        }
    }

    @Test
    void aHandshakeThatOutlivesTheTimeoutIsClosedWithItsOwnReason() throws Exception {
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        AtomicInteger handled = new AtomicInteger();
        Transport transport = new DelegatingTransport() {
            @Override
            public void handshake(Socket socket) throws IOException {
                socket.getInputStream().read();
            }
        };
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .handshakeTimeout(Duration.ofMillis(150))
                        .events(new ServerEvents() {
                            @Override
                            public void closed(java.net.InetSocketAddress remote,
                                               CloseReason reason, Throwable cause) {
                                reasons.add(reason);
                            }
                        })
                        .build(),
                connection -> handled.incrementAndGet(), transport)) {
            try (Socket client = new Socket("127.0.0.1", server.port())) {
                TestSupport.await(Duration.ofSeconds(5),
                        () -> reasons.contains(CloseReason.HANDSHAKE_TIMEOUT),
                        "reasons: " + reasons);
                assertEquals(0, handled.get(), "the handler never saw a half-negotiated socket");
            }
        }
    }

    /** Delegates the socket mechanics and leaves only the handshake to the test. */
    private abstract static class DelegatingTransport implements Transport {

        private final TcpListenerTransport real = new TcpListenerTransport();

        @Override
        public ServerSocket listen(SocketServerConfig config) throws IOException {
            return real.listen(config);
        }

        @Override
        public Socket accept(ServerSocket listener) throws IOException {
            return real.accept(listener);
        }

        @Override
        public void close(ServerSocket listener) {
            real.close(listener);
        }

        @Override
        public ListenerInfo sockname(ServerSocket listener) {
            return real.sockname(listener);
        }
    }
}
