package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class DrainTest {

    @Test
    void letsAnActiveConnectionFinishInsideTheGrace() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    entered.countDown();
                    connection.in().read();
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "handler started");
            client.getOutputStream().write(1);
            DrainResult result = server.stop(Duration.ofSeconds(2));
            assertTrue(result.finished(), "drain finished inside the grace");
            assertEquals(0, result.cut());
            assertEquals(0, result.stuckThreads());
        }
    }

    @Test
    void cutsWhatIsStillOpenAtTheDeadline() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).readTimeout(Duration.ofSeconds(30)).build(),
                connection -> {
                    entered.countDown();
                    connection.in().read();
                });
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "handler started");
            long startedAt = System.nanoTime();
            DrainResult result = server.stop(Duration.ofMillis(300));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            assertFalse(result.finished(), "the blocked handler cannot finish on its own");
            assertEquals(1, result.cut());
            assertTrue(elapsedMillis < 3_000, "stop must not wait for the read timeout: " + elapsedMillis);
        }
        TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                "accounting drained");
    }

    @Test
    void stopsIdempotently() throws Exception {
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(), connection -> {
                });
        DrainResult first = server.stop(Duration.ofMillis(100));
        DrainResult second = server.stop(Duration.ofMillis(100));
        assertEquals(first, second);
        assertEquals(ServerStatus.STOPPED, server.status());
    }
}
