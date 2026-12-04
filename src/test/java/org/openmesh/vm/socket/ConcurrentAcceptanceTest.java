package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ConcurrentAcceptanceTest {

    @Test
    void oneHundredConcurrentClientsAreEachCountedOnce() throws Exception {
        CountDownLatch allConnected = new CountDownLatch(100);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(200)
                        .maxConnectionsPerSource(200)
                        .events(new ServerEvents() {
                            @Override
                            public void accepted(java.net.InetSocketAddress remote, int active) {
                                accepted.incrementAndGet();
                            }

                            @Override
                            public void closed(java.net.InetSocketAddress remote, CloseReason reason,
                                               Throwable cause) {
                                closed.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                    allConnected.countDown();
                    try {
                        allConnected.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    connection.in().read();
                });
        List<Socket> clients = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                clients.add(new Socket("127.0.0.1", server.port()));
            }
            assertTrue(allConnected.await(10, TimeUnit.SECONDS),
                    "all 100 clients are served concurrently");
            assertEquals(100, accepted.get(), "each connection is reported exactly once");
            assertEquals(100, server.activeConnections());

            for (Socket client : clients) {
                client.close();
            }
            TestSupport.await(Duration.ofSeconds(10), () -> server.activeConnections() == 0,
                    "accounting returns to zero, got " + server.activeConnections());
            TestSupport.await(Duration.ofSeconds(10), () -> closed.get() == 100,
                    "one close event per connection, got " + closed.get());
        } finally {
            for (Socket client : clients) {
                client.close();
            }
            server.stop(Duration.ofMillis(500));
        }
    }

    @Test
    void everyAcceptorCountAndThreadModeServes() throws Exception {
        for (int acceptors : new int[] {1, 2}) {
            for (ThreadMode mode : ThreadMode.values()) {
                try (SocketServer server = SocketServer.start(
                        SocketServerConfig.builder()
                                .port(0)
                                .acceptors(acceptors)
                                .connectionThreads(mode)
                                .build(),
                        connection -> {
                            try {
                                connection.out().write(connection.in().read());
                                connection.out().flush();
                            } catch (IOException e) {
                                throw new AssertionError(e);
                            }
                        })) {
                    try (Socket client = new Socket("127.0.0.1", server.port())) {
                        client.setSoTimeout(5_000);
                        client.getOutputStream().write(42);
                        assertEquals(42, client.getInputStream().read(),
                                "acceptors=" + acceptors + " mode=" + mode);
                    }
                }
            }
        }
    }

    @Test
    void lifecycleEventsAreEmittedOncePerTransition() throws Exception {
        AtomicInteger listenerBound = new AtomicInteger();
        AtomicInteger suspended = new AtomicInteger();
        AtomicInteger resumed = new AtomicInteger();
        AtomicInteger draining = new AtomicInteger();
        AtomicInteger drained = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .events(new ServerEvents() {
                            @Override
                            public void listenerBound(ListenerInfo info) {
                                listenerBound.incrementAndGet();
                            }

                            @Override
                            public void suspended() {
                                suspended.incrementAndGet();
                            }

                            @Override
                            public void resumed() {
                                resumed.incrementAndGet();
                            }

                            @Override
                            public void draining(int activeConnections) {
                                draining.incrementAndGet();
                            }

                            @Override
                            public void drained(boolean finished, int cut, int stuckThreads) {
                                drained.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                });
        server.suspend();
        server.resume();
        server.stop(Duration.ofMillis(200));

        assertEquals(2, listenerBound.get(), "initial bind plus resume");
        assertEquals(1, suspended.get());
        assertEquals(1, resumed.get());
        assertEquals(1, draining.get());
        assertEquals(1, drained.get());
    }
}
