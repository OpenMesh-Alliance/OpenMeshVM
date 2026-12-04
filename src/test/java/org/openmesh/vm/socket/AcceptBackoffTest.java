package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AcceptBackoffTest {

    @Test
    void aZeroBackoffStillYieldsOnPersistentFailure() throws Exception {
        AtomicInteger acceptCalls = new AtomicInteger();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder().port(0).build(), connection -> {
                });
        ServerSocket listener = new ServerSocket(0);
        Transport alwaysFailing = new Transport() {
            @Override
            public ServerSocket listen(SocketServerConfig config) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Socket accept(ServerSocket ignored) throws IOException {
                acceptCalls.incrementAndGet();
                throw new IOException("simulated fd exhaustion");
            }

            @Override
            public void close(ServerSocket ignored) {
            }

            @Override
            public ListenerInfo sockname(ServerSocket ignored) {
                return new ListenerInfo(new InetSocketAddress("127.0.0.1", ignored.getLocalPort()));
            }

            @Override
            public InetSocketAddress peername(Socket socket) {
                return null;
            }
        };
        Acceptor acceptor = new Acceptor(server, alwaysFailing, listener, 0);
        Thread thread = new Thread(acceptor, "test-accept-backoff");
        thread.setDaemon(true);
        try {
            thread.start();
            Thread.sleep(300);
            acceptor.stop();
            thread.join(2_000);

            assertTrue(acceptCalls.get() <= 60,
                    "a zero backoff must still yield, got " + acceptCalls.get() + " accept calls");
        } finally {
            acceptor.stop();
            listener.close();
            server.stop(Duration.ofMillis(200));
        }
    }
}
