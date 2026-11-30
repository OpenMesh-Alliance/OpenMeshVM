package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.transport.Transport.Envelope;

class TcpTransportTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    void exchangesMessagesInBothDirections() throws Exception {
        int portA = freePort();
        int portB = freePort();
        TcpTransport a = new TcpTransport("a", portA).addPeer("b", "127.0.0.1", portB);
        TcpTransport b = new TcpTransport("b", portB).addPeer("a", "127.0.0.1", portA);
        BlockingQueue<Envelope> inboxA = new LinkedBlockingQueue<>();
        BlockingQueue<Envelope> inboxB = new LinkedBlockingQueue<>();
        a.setMessageHandler(inboxA::add);
        b.setMessageHandler(inboxB::add);
        try {
            a.start();
            b.start();

            ActorId actor = ActorId.of("counter-1");
            a.send("b", new WireMessage.Tell(actor, 1L, new byte[] {1}));
            Envelope atB = inboxB.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertEquals("a", atB.from());
            WireMessage.Tell tell = (WireMessage.Tell) atB.message();
            assertEquals(actor, tell.actor());
            assertEquals(1L, tell.messageId());
            assertArrayEquals(new byte[] {1}, tell.payload());

            b.send("a", new WireMessage.Heartbeat("b", 2L));
            Envelope atA = inboxA.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertEquals("b", atA.from());
            assertEquals(new WireMessage.Heartbeat("b", 2L), atA.message());
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void noticesAbruptDisconnect() throws Exception {
        int portA = freePort();
        int portB = freePort();
        TcpTransport a = new TcpTransport("a", portA).addPeer("b", "127.0.0.1", portB);
        TcpTransport b = new TcpTransport("b", portB).addPeer("a", "127.0.0.1", portA);
        BlockingQueue<Envelope> inboxB = new LinkedBlockingQueue<>();
        b.setMessageHandler(inboxB::add);
        CountDownLatch disconnected = new CountDownLatch(1);
        b.setDisconnectHandler(node -> {
            if ("a".equals(node)) {
                disconnected.countDown();
            }
        });
        try {
            a.start();
            b.start();
            a.send("b", new WireMessage.Heartbeat("a", 1L));
            assertTrue(inboxB.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS) != null,
                    "connection must be established before closing");

            a.close();

            assertTrue(disconnected.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                    "peer should observe the closed connection");
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void rejectsUnknownPeer() throws Exception {
        TcpTransport a = new TcpTransport("a", freePort());
        try {
            a.start();
            assertThrows(IllegalArgumentException.class,
                    () -> a.send("ghost", new WireMessage.Heartbeat("a", 1L)));
        } finally {
            a.close();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
