package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class TcpNoDelayTest {

    @Test
    void acceptedConnectionsHaveNagleDisabled() throws Exception {
        AtomicBoolean noDelay = new AtomicBoolean();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    try {
                        noDelay.set(connection.socket().getTcpNoDelay());
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                });
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            TestSupport.await(Duration.ofSeconds(5),
                    () -> noDelay.get(), "the library sets TCP_NODELAY after accept");
            assertTrue(noDelay.get());
        } finally {
            server.stop(Duration.ofMillis(200));
        }
    }
}
