package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class HandlerFailureTest {

    @Test
    void failureClosesOnlyItsConnectionAndStaysVisible() {
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        List<Throwable> causes = new CopyOnWriteArrayList<>();
        AtomicInteger accepted = new AtomicInteger();
        ServerEvents events = new ServerEvents() {
            @Override
            public void accepted(InetSocketAddress remote, int activeConnections) {
                accepted.incrementAndGet();
            }

            @Override
            public void closed(InetSocketAddress remote, CloseReason reason, Throwable cause) {
                reasons.add(reason);
                if (cause != null) {
                    causes.add(cause);
                }
            }
        };
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .readTimeout(Duration.ofSeconds(5))
                        .events(events)
                        .build(),
                connection -> {
                    throw new IllegalStateException("boom");
                })) {
            assertClosed(server);
            assertClosed(server);
            TestSupport.await(Duration.ofSeconds(5), () -> reasons.size() == 2,
                    "two closed events, got " + reasons);
        }
        assertEquals(List.of(CloseReason.HANDLER_FAILED, CloseReason.HANDLER_FAILED), reasons);
        assertTrue(causes.get(0) instanceof IllegalStateException, "cause: " + causes.get(0));
        assertEquals(2, accepted.get());
    }

    private static void assertClosed(SocketServer server) {
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            client.setSoTimeout(2_000);
            try {
                assertEquals(-1, client.getInputStream().read(), "server closed the connection");
            } catch (IOException expected) {
                // a reset is also a close
            }
        } catch (IOException e) {
            throw new AssertionError("could not connect", e);
        }
    }
}
