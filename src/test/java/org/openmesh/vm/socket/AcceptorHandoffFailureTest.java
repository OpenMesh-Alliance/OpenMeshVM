package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class AcceptorHandoffFailureTest {

    @Test
    void aFailedHandoffDoesNotKillTheAcceptor() throws Exception {
        AtomicInteger acceptFailed = new AtomicInteger();
        CountDownLatch handled = new CountDownLatch(1);
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(2)
                        .events(new ServerEvents() {
                            @Override
                            public void acceptFailed(IOException cause) {
                                acceptFailed.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> handled.countDown());

        ServerSocket incoming = new ServerSocket(0);
        Thread client = new Thread(() -> {
            try (Socket socket = new Socket("127.0.0.1", incoming.getLocalPort())) {
                socket.getInputStream().read();
            } catch (IOException ignored) {
                // the assertion on the latch reports the failure
            }
        }, "test-client");
        client.setDaemon(true);
        client.start();

        Transport transport = new Transport() {
            private final AtomicInteger accepts = new AtomicInteger();

            @Override
            public ServerSocket listen(SocketServerConfig config) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Socket accept(ServerSocket listener) throws IOException {
                if (accepts.incrementAndGet() == 1) {
                    return new Socket() {
                        @Override
                        public SocketAddress getRemoteSocketAddress() {
                            throw new IllegalStateException("simulated thread budget exhaustion");
                        }
                    };
                }
                return incoming.accept();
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
                return (InetSocketAddress) socket.getRemoteSocketAddress();
            }
        };

        Thread acceptor = new Thread(
                new Acceptor(server, transport, incoming, 10), "test-acceptor");
        acceptor.setDaemon(true);
        try {
            acceptor.start();

            assertTrue(handled.await(5, TimeUnit.SECONDS),
                    "the acceptor kept serving after the failed handoff");
            TestSupport.await(Duration.ofSeconds(5), () -> acceptFailed.get() == 1,
                    "one acceptFailed event, got " + acceptFailed.get());
            assertTrue(acceptor.isAlive(), "the acceptor thread survived");
            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                    "no reservation leaked, got " + server.activeConnections());
            assertEquals(0, server.activeConnections());
        } finally {
            server.stop(Duration.ofMillis(200));
            incoming.close();
        }
    }
}
