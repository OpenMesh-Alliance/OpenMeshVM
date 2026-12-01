package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ReadTimeoutTest {

    @Test
    void closesAndReportsTimeout() throws Exception {
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        ServerEvents events = new ServerEvents() {
            @Override
            public void closed(InetSocketAddress remote, CloseReason reason, Throwable cause) {
                reasons.add(reason);
            }
        };
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .readTimeout(Duration.ofMillis(200))
                        .events(events)
                        .build(),
                connection -> connection.in().read())) {
            try (Socket silent = new Socket("127.0.0.1", server.port())) {
                silent.setSoTimeout(5_000);
                TestSupport.await(Duration.ofSeconds(5),
                        () -> reasons.contains(CloseReason.TIMEOUT), "TIMEOUT event");
            }
        }
        assertTrue(reasons.contains(CloseReason.TIMEOUT), "reasons: " + reasons);
    }
}
