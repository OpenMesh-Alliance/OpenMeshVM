package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class TransportInjectionTest {

    @Test
    void anInjectedTransportOwnsTheListener() throws Exception {
        AtomicInteger listens = new AtomicInteger();
        AtomicInteger handled = new AtomicInteger();
        TcpListenerTransport real = new TcpListenerTransport();
        Transport counting = new Transport() {
            @Override
            public ServerSocket listen(SocketServerConfig config) throws IOException {
                listens.incrementAndGet();
                return real.listen(config);
            }

            @Override
            public Socket accept(ServerSocket listener) throws IOException {
                return real.accept(listener);
            }

            @Override
            public void close(ServerSocket listener) {
                real.close(listener);
            }

            @Override
            public ListenerInfo sockname(ServerSocket listener) {
                return real.sockname(listener);
            }
        };

        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(),
                connection -> handled.incrementAndGet(),
                counting)) {
            assertEquals(1, listens.get(), "the injected transport bound the listener");
            try (Socket ignored = new Socket("127.0.0.1", server.port())) {
                // immediately a connection
            }
            TestSupport.await(Duration.ofSeconds(5), () -> handled.get() == 1,
                    "the handler ran through the injected transport");
            assertTrue(server.port() > 0);
        }
    }
}
