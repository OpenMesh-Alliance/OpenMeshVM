package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class SuspendResumeTest {

    @Test
    void suspendStopsAcceptingButKeepsServing() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    connection.out().write(7);
                    connection.out().flush();
                })) {
            int port = server.port();
            try (Socket live = new Socket("127.0.0.1", port)) {
                live.setSoTimeout(5_000);
                TestSupport.await(java.time.Duration.ofSeconds(5),
                        () -> server.activeConnections() == 1, "first connection admitted");

                server.suspend();
                assertEquals(ServerStatus.SUSPENDED, server.status());
                assertThrows(IOException.class, () -> new Socket("127.0.0.1", port),
                        "a suspended server does not accept");

                release.countDown();
                assertEquals(7, live.getInputStream().read(), "the existing connection still works");

                server.resume();
                assertEquals(ServerStatus.RUNNING, server.status());
                try (Socket again = new Socket("127.0.0.1", server.port())) {
                    assertTrue(again.isConnected());
                }
            }
        }
    }
}
