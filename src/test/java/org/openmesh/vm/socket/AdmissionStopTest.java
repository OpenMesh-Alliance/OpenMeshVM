package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class AdmissionStopTest {

    @Test
    void stopClosesThrottledSocketsAndNeverStartsTheirHandlers() throws Exception {
        CountDownLatch firstHandlerEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger handled = new AtomicInteger();
        ServerEvents events = new ServerEvents() {
            @Override
            public void accepted(InetSocketAddress remote, int activeConnections) {
                accepted.incrementAndGet();
            }
        };
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .maxConnections(1)
                        .maxConnectionsRetryCount(100)
                        .maxConnectionsRetryWait(Duration.ofMillis(100))
                        .events(events)
                        .build(),
                connection -> {
                    if (handled.incrementAndGet() == 1) {
                        firstHandlerEntered.countDown();
                        try {
                            releaseFirst.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                });
        Socket first = new Socket("127.0.0.1", server.port());
        Socket second = new Socket("127.0.0.1", server.port());
        try {
            assertTrue(firstHandlerEntered.await(5, TimeUnit.SECONDS), "first handler started");
            // Give the second socket time to land on its admission thread (budget is 10 s).
            Thread.sleep(300);

            server.stop(Duration.ofMillis(100));
            releaseFirst.countDown();

            assertEquals(1, accepted.get(), "only the admitted connection reported accepted");
            second.setSoTimeout(1_500);
            long startedAt = System.nanoTime();
            try {
                assertEquals(-1, second.getInputStream().read(),
                        "stop closed the throttled socket");
            } catch (SocketTimeoutException e) {
                throw new AssertionError("stop left the throttled socket open", e);
            } catch (IOException reset) {
                // a reset is also a close
            }
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            assertTrue(elapsedMillis < 1_000, "socket closed promptly, took " + elapsedMillis + " ms");

            TestSupport.await(Duration.ofSeconds(5), () -> server.activeConnections() == 0,
                    "accounting drained");
            Thread.sleep(300);
            assertEquals(1, handled.get(), "the throttled socket never reached a handler");
        } finally {
            releaseFirst.countDown();
            first.close();
            second.close();
            server.stop(Duration.ofSeconds(1));
        }
    }
}
