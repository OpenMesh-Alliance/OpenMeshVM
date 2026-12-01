package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * Outbound queues must bound retained bytes, not only frame count: a small request can produce a
 * full-state reply, and a non-reading peer must not pin that many copies of the state.
 */
class OutboundByteBudgetTest {

    @Test
    void aNonReadingPeerCannotGrowTheOutboundQueueBeyondItsByteBudget() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> silentReader(server));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("x");
                for (int i = 0; i < 20; i++) {
                    transport.send("p", new WireMessage.Tell(actor, i, new byte[4 * 1024 * 1024]));
                }
                Thread.sleep(1_000);

                long budget = 64L * 1024 * 1024;
                assertTrue(transport.outboundQueuedBytes() <= budget,
                        "queued bytes " + transport.outboundQueuedBytes() + " exceed " + budget);
                assertTrue(transport.droppedFrames() > 0,
                        "excess frames must be dropped, not queued");
            }
        }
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

    private static void silentReader(ServerSocket server) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            int length = in.readInt();
            in.readFully(new byte[length]);
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            // Never read again: the writer blocks and the queue fills.
            Thread.sleep(10_000);
        } catch (IOException | InterruptedException e) {
            // transport closed
        }
    }
}
