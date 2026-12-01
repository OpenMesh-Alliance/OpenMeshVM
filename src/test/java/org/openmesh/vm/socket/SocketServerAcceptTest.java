package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SocketServerAcceptTest {

    @Test
    void servesTwoConcurrentClients() throws Exception {
        CountDownLatch handled = new CountDownLatch(2);
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> {
                    connection.out().write(connection.in().read());
                    connection.out().flush();
                    handled.countDown();
                })) {
            for (int i = 0; i < 2; i++) {
                try (Socket echo = new Socket("127.0.0.1", server.port())) {
                    echo.setSoTimeout(5_000);
                    echo.getOutputStream().write(42);
                    assertEquals(42, echo.getInputStream().read());
                }
            }
            assertTrue(handled.await(5, TimeUnit.SECONDS), "both connections were handled");
        }
    }

    @Test
    void reportsBoundPortAndStatus() {
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(), connection -> {
                })) {
            assertEquals(ServerStatus.RUNNING, server.status());
            assertTrue(server.port() > 0);
            assertEquals(server.port(), server.listenerInfo().address().getPort());
        }
    }
}
