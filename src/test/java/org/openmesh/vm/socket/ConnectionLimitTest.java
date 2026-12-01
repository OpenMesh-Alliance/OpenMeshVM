package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ConnectionLimitTest {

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
