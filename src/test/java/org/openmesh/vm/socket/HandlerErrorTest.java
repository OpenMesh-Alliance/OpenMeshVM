package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class HandlerErrorTest {

    @Test
    void anErrorFromTheHandlerIsNotReportedAsHandlerFailure() throws Exception {
        AtomicInteger closedEvents = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .events(new ServerEvents() {
                            @Override
                            public void closed(InetSocketAddress remote, CloseReason reason,
                                               Throwable cause) {
                                closedEvents.incrementAndGet();
                            }
                        })
                        .build(),
                connection -> {
                    throw new AssertionError("simulated VM-level failure");
                });
        try {
            try (Socket client = new Socket("127.0.0.1", server.port())) {
                Thread.sleep(300);
            }
            assertEquals(0, closedEvents.get(),
                    "an Error must propagate, not be classified and reported as a handler failure");
        } finally {
            server.stop(Duration.ofMillis(200));
        }
    }
}
