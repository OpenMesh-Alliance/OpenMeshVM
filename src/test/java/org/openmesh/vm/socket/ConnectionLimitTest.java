package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ConnectionLimitTest {

    @Test
    void maxConnectionsIsServerWideAcrossAcceptors() throws Exception {
        AtomicInteger rejections = new AtomicInteger();
        java.util.concurrent.CountDownLatch firstEntered = new java.util.concurrent.CountDownLatch(1);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .acceptors(2)
                        .maxConnections(1)
                        .maxConnectionsRetryCount(0)
                        .events(new ServerEvents() {
                            @Override
                            public void rejectedOverLimit(InetSocketAddress remote, long waited) {
                                rejections.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                    firstEntered.countDown();
                    try {
                        connection.in().read();
                    } catch (IOException ignored) {
                        // the drain closes it
                    }
                })) {
            try (Socket first = new Socket("127.0.0.1", server.port())) {
                assertTrue(first.isConnected(), "first connection is open");
                assertTrue(firstEntered.await(5, TimeUnit.SECONDS), "first handler started");
                try (Socket second = new Socket("127.0.0.1", server.port())) {
                    second.setSoTimeout(2_000);
                    try {
                        assertEquals(-1, second.getInputStream().read(),
                                "the documented cap is server-wide, not acceptors x maxConnections");
                    } catch (IOException expected) {
                        // a reset is also a rejection
                    }
                }
            }
            TestSupport.await(Duration.ofSeconds(5), () -> rejections.get() == 1,
                    "one rejection event, got " + rejections.get());
        }
    }

    @Test
    void oneSourceCannotTakeEverySlot() throws Exception {
        AtomicInteger rejections = new AtomicInteger();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(4)
                        .maxConnectionsPerSource(1)
                        .maxConnectionsRetryCount(0)
                        .events(new ServerEvents() {
                            @Override
                            public void rejectedOverLimit(InetSocketAddress remote, long waited) {
                                rejections.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                    entered.countDown();
                    try {
                        connection.in().read();
                    } catch (IOException ignored) {
                        // the drain closes it
                    }
                })) {
            try (Socket first = new Socket("127.0.0.1", server.port())) {
                assertTrue(first.isConnected(), "first connection is open");
                assertTrue(entered.await(5, TimeUnit.SECONDS), "first handler started");
                try (Socket second = new Socket("127.0.0.1", server.port())) {
                    second.setSoTimeout(2_000);
                    try {
                        assertEquals(-1, second.getInputStream().read(),
                                "the per-source cap rejects the second socket");
                    } catch (IOException expected) {
                        // a reset is also a rejection
                    }
                }
            }
            TestSupport.await(Duration.ofSeconds(5), () -> rejections.get() == 1,
                    "one rejection event, got " + rejections.get());
        }
    }

    @Test
    void rejectsBeyondLimitWithoutStallingTheAcceptor() throws Exception {
        AtomicInteger rejections = new AtomicInteger();
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(1)
                        .maxConnectionsRetryCount(0)
                        .events(new ServerEvents() {
                            @Override
                            public void rejectedOverLimit(InetSocketAddress remote, long waited) {
                                rejections.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                    try {
                        Thread.sleep(1_500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })) {
            try (Socket first = new Socket("127.0.0.1", server.port())) {
                assertTrue(first.isConnected(), "first connection is open");
                TestSupport.await(Duration.ofSeconds(2),
                        () -> server.activeConnections() == 1, "first connection admitted");
                try (Socket second = new Socket("127.0.0.1", server.port())) {
                    second.setSoTimeout(2_000);
                    try {
                        assertEquals(-1, second.getInputStream().read(),
                                "over-limit socket is closed");
                    } catch (IOException expected) {
                        // a reset is also a rejection
                    }
                }
            }
            TestSupport.await(Duration.ofSeconds(5), () -> rejections.get() == 1,
                    "one rejection event, got " + rejections.get());
        }
    }
}
