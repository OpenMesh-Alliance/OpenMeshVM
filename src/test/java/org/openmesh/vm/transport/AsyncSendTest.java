package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AsyncSendTest {

    @Test
    void sendReturnsImmediatelyWhenAPeerNeverCompletesTheHandshake() throws Exception {
        try (ServerSocket stuck = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> {
                try (Socket ignored = stuck.accept()) {
                    Thread.sleep(10_000);
                } catch (Exception ignored) {
                    // test fixture
                }
            });
            try (TcpTransport transport = new TcpTransport("a", 0)
                    .addPeer("stuck", "127.0.0.1", stuck.getLocalPort())) {
                transport.start();

                long started = System.nanoTime();
                transport.send("stuck", new WireMessage.Heartbeat("a", 1L));
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

                assertTrue(elapsedMs < 500,
                        "send must enqueue, not wait for the handshake; took " + elapsedMs + " ms");
            }
        }
    }
}
