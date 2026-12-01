package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ExternalCloseTest {

    @Test
    void foreignCloseUnblocksHandlerExactlyOnce() throws Exception {
        AtomicReference<Connection> handle = new AtomicReference<>();
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(1);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .events(new ServerEvents() {
                            @Override
                            public void closed(InetSocketAddress remote, CloseReason reason,
                                               Throwable cause) {
                                reasons.add(reason);
                            }
                        })
                        .build(),
                connection -> {
                    handle.set(connection);
                    entered.countDown();
                    connection.in().read();
                })) {
            try (Socket client = new Socket("127.0.0.1", server.port())) {
                assertTrue(entered.await(5, TimeUnit.SECONDS), "handler started");

                Thread closer = Thread.ofPlatform().start(() -> handle.get().close());
                closer.join(2_000);

                TestSupport.await(Duration.ofSeconds(5), () -> !reasons.isEmpty(), "close event");
                assertDoesNotThrow(() -> handle.get().close(), "second close is a no-op");
                TestSupport.await(Duration.ofSeconds(5),
                        () -> server.activeConnections() == 0, "accounting released");
                assertEquals(List.of(CloseReason.CLOSED_BY_APP), reasons);
            }
        }
    }
}
