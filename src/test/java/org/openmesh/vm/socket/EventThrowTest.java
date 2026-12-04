package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class EventThrowTest {

    @Test
    void aThrowingClosedListenerDoesNotLeakTheSlot() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        CountDownLatch secondHandled = new CountDownLatch(1);
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(1)
                        .events(new ServerEvents() {
                            @Override
                            public void closed(InetSocketAddress remote, CloseReason reason,
                                               Throwable cause) {
                                throw new IllegalStateException("telemetry bridge is broken");
                            }
                        })
                        .build(),
                connection -> {
                    if (handled.incrementAndGet() == 2) {
                        secondHandled.countDown();
                    }
                    connection.in().read();
                });
        try {
            try (Socket first = new Socket("127.0.0.1", server.port())) {
                TestSupport.await(Duration.ofSeconds(5), () -> handled.get() == 1,
                        "first connection handled");
            }

            try (Socket second = new Socket("127.0.0.1", server.port())) {
                assertTrue(secondHandled.await(5, TimeUnit.SECONDS),
                        "the slot was released despite the throwing listener");
            }
            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                    "accounting completes for both connections");
            assertEquals(0, server.activeConnections());
        } finally {
            server.stop(Duration.ofMillis(200));
        }
    }
}
