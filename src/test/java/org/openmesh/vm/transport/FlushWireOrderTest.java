package org.openmesh.vm.transport;

import org.openmesh.vm.TestFrames;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * A flush is the tell→durability barrier. It must keep the sender's wire order with earlier
 * tells, so it may not be promoted into the control queue ahead of them.
 */
class FlushWireOrderTest {

    @Test
    void aFlushKeepsWireOrderWithTells() {
        ActorId actor = ActorId.of("x");
        assertTrue(TcpTransport.orderedWithTells(new WireMessage.Flush(actor, 1)),
                "a flush request must stay on the data queue");
        assertTrue(TcpTransport.orderedWithTells(new WireMessage.Tell(actor, 1, new byte[0])));
        assertTrue(!TcpTransport.orderedWithTells(new WireMessage.Query(actor, 1)),
                "queries may be prioritized");
        assertTrue(!TcpTransport.orderedWithTells(new WireMessage.FlushReply(1, true, 0, "")));
        assertTrue(!TcpTransport.orderedWithTells(new WireMessage.HealthRequest(1, "b")),
                "a health request is control traffic");
        assertTrue(!TcpTransport.orderedWithTells(
                        new WireMessage.HealthReply(1, false, "b", "boom", null)),
                "a health reply is control traffic");
    }

    @Test
    void aFlushDoesNotOvertakeAnEarlierTellOnTheSender() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            List<Class<?>> seen = new CopyOnWriteArrayList<>();
            CountDownLatch flushSeen = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> slowReader(server, seen, flushSeen));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("x");
                // Fill the socket so both following frames are queued before either is written.
                transport.send("p", new WireMessage.Tell(actor, 1, new byte[15 * 1024 * 1024]));
                transport.send("p", new WireMessage.Tell(actor, 2, new byte[] {9}));
                transport.send("p", new WireMessage.Flush(actor, 7));

                assertTrue(flushSeen.await(10, TimeUnit.SECONDS), "the flush was never written");
                int flushAt = indexOf(seen, WireMessage.Flush.class);
                int smallTellAt = -1;
                for (int i = 0; i < flushAt; i++) {
                    if (seen.get(i) == WireMessage.Tell.class) {
                        smallTellAt = i;
                    }
                }
                assertTrue(smallTellAt >= 0,
                        "the flush overtook the tell sent before it: " + seen);
            }
        }
    }

    private static int indexOf(List<Class<?>> seen, Class<?> type) {
        for (int i = 0; i < seen.size(); i++) {
            if (seen.get(i) == type) {
                return i;
            }
        }
        return -1;
    }

    private static void awaitSession(TcpTransport transport) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (!transport.sessions().isEmpty()) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void slowReader(ServerSocket server, List<Class<?>> seen,
                                   CountDownLatch flushSeen) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            // Let the 8 MiB tell fill the socket and block the writer, so the next two frames
            // are queued before the writer resumes.
            Thread.sleep(400);
            while (true) {
                WireMessage message = readFrame(in);
                seen.add(message.getClass());
                if (message instanceof WireMessage.Flush) {
                    flushSeen.countDown();
                    return;
                }
            }
        } catch (IOException | InterruptedException e) {
            // transport closed
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        return TestFrames.readFrame(in);
    }
}
