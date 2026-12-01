package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.time.Duration;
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
}
