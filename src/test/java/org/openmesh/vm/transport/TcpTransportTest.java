package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.socket.CloseReason;
import org.openmesh.vm.socket.DrainResult;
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
    void bindsLoopbackByDefaultAndAcceptsAConfiguredAddress() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0)) {
            assertEquals("127.0.0.1", transport.bindHost());
            transport.start();
            try (Socket socket = new Socket("127.0.0.1", transport.port())) {
                assertTrue(socket.isConnected());
            }
        }
        try (TcpTransport transport = new TcpTransport("a", 0).bindAddress("0.0.0.0")) {
            assertEquals("0.0.0.0", transport.bindHost());
        }
    }

    @Test
    void capsInboundConnections() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0).maxInboundConnections(1)) {
            transport.start();
            try (Socket first = new Socket("127.0.0.1", transport.port())) {
                first.setSoTimeout(2_000);
                Thread.sleep(200);
                try (Socket second = new Socket("127.0.0.1", transport.port())) {
                    second.setSoTimeout(2_000);
                    assertEquals(-1, second.getInputStream().read(),
                            "the second inbound connection should be closed");
                }
            }
        }
    }

    @Test
    void aMalformedHandshakeClosesOnlyThatSocket() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0)
                .addPeer("b", "127.0.0.1", freePort())) {
            transport.start();
            try (Socket broken = new Socket("127.0.0.1", transport.port())) {
                broken.setSoTimeout(2_000);
                DataInputStream in = new DataInputStream(broken.getInputStream());
                DataOutputStream out = new DataOutputStream(broken.getOutputStream());
                int serverHello = in.readInt();
                in.readFully(new byte[serverHello]);
                out.writeInt(-1);
                out.flush();
                assertEquals(-1, in.read());
            }

            try (Socket valid = new Socket("127.0.0.1", transport.port())) {
                valid.setSoTimeout(2_000);
                DataOutputStream out = new DataOutputStream(valid.getOutputStream());
                DataInputStream in = new DataInputStream(valid.getInputStream());
                byte[] hello = Codec.encode(new WireMessage.Hello("b"));
                out.writeInt(hello.length);
                out.write(hello);
                out.flush();
                int length = in.readInt();
                assertTrue(length > 0);
            }
        }
    }

    @Test
    void rejectsOversizePreAuthFrameBeforeAllocatingIt() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0)
                .addPeer("b", "127.0.0.1", freePort())) {
            transport.start();
            try (Socket socket = new Socket("127.0.0.1", transport.port())) {
                socket.setSoTimeout(2_000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                int serverHello = in.readInt();
                in.readFully(new byte[serverHello]);
                out.writeInt(TcpTransport.MAX_PREAUTH_FRAME_BYTES + 1);
                out.flush();
                assertEquals(-1, in.read(), "pre-auth frame must be rejected and the socket closed");
            }
        }
    }

    @Test
    void rejectsAnIncompatibleProtocolVersion() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0)
                .addPeer("b", "127.0.0.1", freePort())) {
            transport.start();
            try (Socket socket = new Socket("127.0.0.1", transport.port())) {
                socket.setSoTimeout(2_000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                int serverHello = in.readInt();
                in.readFully(new byte[serverHello]);
                byte[] hello = Codec.encode(new WireMessage.Hello("b", 999));
                out.writeInt(hello.length);
                out.write(hello);
                out.flush();
                assertEquals(-1, in.read(), "incompatible protocol version must be rejected");
            }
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

    @Test
    void closeDrainsAConnectedPeerWithoutCuttingIt() throws Exception {
        int portA = freePort();
        int portB = freePort();
        TcpTransport a = new TcpTransport("a", portA).addPeer("b", "127.0.0.1", portB);
        TcpTransport b = new TcpTransport("b", portB).addPeer("a", "127.0.0.1", portA);
        BlockingQueue<Envelope> inboxB = new LinkedBlockingQueue<>();
        b.setMessageHandler(inboxB::add);
        try {
            a.start();
            b.start();
            a.send("b", new WireMessage.Heartbeat("a", 1L));
            assertTrue(inboxB.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS) != null,
                    "a-to-b connection established");

            b.close();

            DrainResult result = b.lastDrain();
            assertTrue(result.finished(), "clean drain, got " + result);
            assertEquals(0, result.cut(), "no forced cuts: " + result);
            assertEquals(0, result.stuckThreads());
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void peerCloseReportsPeerClosed() throws Exception {
        int portA = freePort();
        int portB = freePort();
        TcpTransport a = new TcpTransport("a", portA).addPeer("b", "127.0.0.1", portB);
        TcpTransport b = new TcpTransport("b", portB).addPeer("a", "127.0.0.1", portA);
        BlockingQueue<Envelope> inboxB = new LinkedBlockingQueue<>();
        b.setMessageHandler(inboxB::add);
        try {
            a.start();
            b.start();
            a.send("b", new WireMessage.Heartbeat("a", 1L));
            assertNotNull(inboxB.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                    "connection established");
            a.close();
            TestSupport.await(TIMEOUT, () -> b.lastCloseReason() == CloseReason.PEER_CLOSED,
                    "peer close must report PEER_CLOSED, got " + b.lastCloseReason());
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void silenceReportsTimeout() throws Exception {
        int portA = freePort();
        int portB = freePort();
        TcpTransport a = new TcpTransport("a", portA).addPeer("b", "127.0.0.1", portB);
        TcpTransport b = new TcpTransport("b", portB).addPeer("a", "127.0.0.1", portA);
        b.readTimeoutNanos(TimeUnit.MILLISECONDS.toNanos(500));
        BlockingQueue<Envelope> inboxB = new LinkedBlockingQueue<>();
        b.setMessageHandler(inboxB::add);
        try {
            a.start();
            b.start();
            a.send("b", new WireMessage.Heartbeat("a", 1L));
            assertNotNull(inboxB.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                    "connection established");
            TestSupport.await(TIMEOUT, () -> b.lastCloseReason() == CloseReason.TIMEOUT,
                    "silence must report TIMEOUT, got " + b.lastCloseReason());
        } finally {
            a.close();
            b.close();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
