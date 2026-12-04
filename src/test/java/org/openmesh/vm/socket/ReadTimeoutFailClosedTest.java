package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ReadTimeoutFailClosedTest {

    @Test
    void aConnectionWithoutAnEffectiveTimeoutNeverReachesTheHandler() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        List<CloseReason> reasons = new CopyOnWriteArrayList<>();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .readTimeout(Duration.ofSeconds(1))
                        .events(new ServerEvents() {
                            @Override
                            public void closed(InetSocketAddress remote, CloseReason reason,
                                               Throwable cause) {
                                reasons.add(reason);
                            }
                        })
                        .build(),
                connection -> handled.incrementAndGet());

        ServerSocket incoming = new ServerSocket(0);
        Socket client = new Socket("127.0.0.1", incoming.getLocalPort());
        Socket accepted = incoming.accept();
        Transport transport = new Transport() {
            private boolean first = true;

            @Override
            public ServerSocket listen(SocketServerConfig config) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Socket accept(ServerSocket listener) throws IOException {
                if (first) {
                    first = false;
                    return new TimeoutRejectingSocket(accepted);
                }
                throw new IOException("no more sockets in this test");
            }

            @Override
            public void close(ServerSocket listener) {
            }

            @Override
            public ListenerInfo sockname(ServerSocket listener) {
                return new ListenerInfo(new InetSocketAddress("127.0.0.1", listener.getLocalPort()));
            }

            @Override
            public InetSocketAddress peername(Socket socket) {
                return (InetSocketAddress) socket.getRemoteSocketAddress();
            }
        };
        Acceptor acceptor = new Acceptor(server, transport, incoming, 1_000);
        Thread thread = new Thread(acceptor, "timeout-rejecting-acceptor");
        thread.setDaemon(true);
        try {
            thread.start();
            TestSupport.await(Duration.ofSeconds(5), () -> !reasons.isEmpty(),
                    "the refused connection is reported");
            assertEquals(List.of(CloseReason.IO_ERROR), reasons);
            assertEquals(0, handled.get(), "the handler never ran without a timeout");
        } finally {
            acceptor.stop();
            client.close();
            incoming.close();
            server.stop(Duration.ofMillis(200));
        }
    }

    /** Wraps a real connected socket but refuses the timeout the server tries to apply. */
    private static final class TimeoutRejectingSocket extends Socket {

        private final Socket delegate;

        private TimeoutRejectingSocket(Socket delegate) {
            this.delegate = delegate;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return delegate.getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return delegate.getOutputStream();
        }

        @Override
        public InetAddress getInetAddress() {
            return delegate.getInetAddress();
        }

        @Override
        public SocketAddress getRemoteSocketAddress() {
            return delegate.getRemoteSocketAddress();
        }

        @Override
        public void setSoTimeout(int timeout) throws SocketException {
            throw new SocketException("timeout cannot be applied");
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
