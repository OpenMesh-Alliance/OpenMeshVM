package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class QuiescentStopTest {

    @Test
    void stopReturnsOnlyAfterHandlerThreadsExit() throws Exception {
        AtomicReference<Thread> handlerThread = new AtomicReference<>();
        AtomicBoolean handlerFinished = new AtomicBoolean();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    handlerThread.set(Thread.currentThread());
                    try {
                        connection.in().read();
                    } finally {
                        handlerFinished.set(true);
                    }
                });
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            TestSupport.await(Duration.ofSeconds(5),
                    () -> handlerThread.get() != null, "handler started");
            server.stop(Duration.ofMillis(300));
            assertTrue(handlerFinished.get(), "the handler saw the cut before stop returned");
            assertFalse(handlerThread.get().isAlive(), "no handler thread outlives stop");
        }
    }

    @Test
    void stopReportsAHandlerThatIgnoresTheCut() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean handlerFinished = new AtomicBoolean();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    entered.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    handlerFinished.set(true);
                });
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "handler started");
            DrainResult result = server.stop(Duration.ofMillis(300));
            assertFalse(handlerFinished.get(), "the handler outlived the grace");
            assertFalse(result.finished(), "a stuck handler is not a finished drain");
            assertTrue(result.stuckThreads() >= 1, "survivor reported: " + result);
            assertEquals(ServerStatus.STOPPING, server.status(),
                    "stop must not claim STOPPED while a handler runs");
        } finally {
            release.countDown();
        }
        TestSupport.await(Duration.ofSeconds(5), handlerFinished::get, "handler eventually exits");
    }
}
