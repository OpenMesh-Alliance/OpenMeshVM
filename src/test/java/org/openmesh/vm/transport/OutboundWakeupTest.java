package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * The writer parks on an idle data queue. A liveness frame enqueued later must wake it
 * immediately, otherwise the transport silently caps heartbeat cadence at the data-poll timeout.
 */
class OutboundWakeupTest {

    @Test
    void aLivenessFrameDoesNotWaitForTheDataPollTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            AtomicInteger heartbeats = new AtomicInteger();
            Thread.ofVirtual().start(() -> countHeartbeats(server, heartbeats));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(300); // park the writer on the empty data queue

                for (int i = 0; i < 20; i++) {
                    transport.send("p", new WireMessage.Heartbeat("a", 1));
                    Thread.sleep(50);
                }
                Thread.sleep(300);
                assertTrue(heartbeats.get() >= 15,
                        "heartbeats were batched behind the data poll: " + heartbeats.get());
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

    private static void countHeartbeats(ServerSocket server, AtomicInteger heartbeats) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            int length = in.readInt();
            in.readFully(new byte[length]);
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            while (true) {
                int next = in.readInt();
                byte[] payload = new byte[next];
                in.readFully(payload);
                if (Codec.decode(payload) instanceof WireMessage.Heartbeat) {
                    heartbeats.incrementAndGet();
                }
            }
        } catch (IOException e) {
            // transport closed
        }
    }

    @Test
    void theControlQueueIsAlsoWokenPromptly() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            java.util.concurrent.CountDownLatch seen = new java.util.concurrent.CountDownLatch(1);
            Thread.ofVirtual().start(() -> awaitQuery(server, seen));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(300);
                long started = System.nanoTime();
                transport.send("p", new WireMessage.Query(ActorId.of("x"), 1));
                assertTrue(seen.await(1, TimeUnit.SECONDS), "the query was never written");
                long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
                assertTrue(elapsedMs < 100, "the control frame waited " + elapsedMs + " ms");
            }
        }
    }

    private static void awaitQuery(ServerSocket server,
                                   java.util.concurrent.CountDownLatch seen) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            int length = in.readInt();
            in.readFully(new byte[length]);
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            while (true) {
                int next = in.readInt();
                byte[] payload = new byte[next];
                in.readFully(payload);
                if (Codec.decode(payload) instanceof WireMessage.Query) {
                    seen.countDown();
                }
            }
        } catch (IOException e) {
            // transport closed
        }
    }
}
