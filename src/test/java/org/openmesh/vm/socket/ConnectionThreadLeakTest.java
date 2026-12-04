package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ConnectionThreadLeakTest {

    @Test
    void immediateReturnConnectionsLeaveNoThreadEntry() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> handled.incrementAndGet());
        try {
            for (int i = 0; i < 1_000; i++) {
                try (Socket ignored = new Socket("127.0.0.1", server.port())) {
                    // connect and close immediately; the handler returns at once
                    assertTrue(ignored.isConnected());
                }
            }
            TestSupport.await(Duration.ofSeconds(10), () -> handled.get() == 1_000,
                    "all connections handled, got " + handled.get());
            TestSupport.await(Duration.ofSeconds(5), () -> server.connectionThreadCount() == 0,
                    "no dead thread stays registered, got " + server.connectionThreadCount());
            assertEquals(0, server.connectionThreadCount());
        } finally {
            server.stop(Duration.ofMillis(500));
        }
    }
}
