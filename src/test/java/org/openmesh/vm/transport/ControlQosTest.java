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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * A control reply must not wait behind a burst of data frames. Only heartbeat/LEAVE used to be
 * prioritized, so a query or flush reply sat in the same FIFO as thousands of tells.
 */
class ControlQosTest {

    @Test
    void aQueryReplyOvertakesADataBurst() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch replySeen = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> slowReader(server, replySeen));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("a");
                for (int i = 0; i < 100; i++) {
                    transport.send("p", new WireMessage.Tell(actor, i, new byte[] {1}));
                }
                long started = System.nanoTime();
                transport.send("p", new WireMessage.QueryReply(7, true, actor, "a", 0,
                        new byte[0], 0));

                assertTrue(replySeen.await(1, TimeUnit.SECONDS),
                        "the control reply was stuck behind the tell burst");
                long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
                assertTrue(elapsedMs < 700, "control reply took " + elapsedMs + " ms");
            }
        }
    }

    @Test
    void aSustainedControlStreamDoesNotStarveData() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            java.util.concurrent.atomic.AtomicInteger controls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger beforeTell = new java.util.concurrent.atomic.AtomicInteger(-1);
            java.util.concurrent.CountDownLatch tellSeen = new java.util.concurrent.CountDownLatch(1);
            Thread.ofVirtual().start(() -> countFrames(server, controls, beforeTell, tellSeen));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("a");
                for (int i = 0; i < 200; i++) {
                    transport.send("p", new WireMessage.QueryReply(i, true, actor, "a", 0,
                            new byte[0], 0));
                }
                transport.send("p", new WireMessage.Tell(actor, 1, new byte[] {1}));

                assertTrue(tellSeen.await(2, TimeUnit.SECONDS),
                        "data frame was starved by a sustained control stream");
                assertTrue(beforeTell.get() <= 64,
                        "too many control frames were served before the data frame: "
                                + beforeTell.get());
            }
        }
    }

    private static void countFrames(ServerSocket server,
                                    java.util.concurrent.atomic.AtomicInteger controls,
                                    java.util.concurrent.atomic.AtomicInteger beforeTell,
                                    CountDownLatch tellSeen) {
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
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.QueryReply) {
                    controls.incrementAndGet();
                } else if (message instanceof WireMessage.Tell) {
                    beforeTell.compareAndSet(-1, controls.get());
                    tellSeen.countDown();
                    return;
                }
            }
        } catch (IOException e) {
            // transport closed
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

    private static void slowReader(ServerSocket server, CountDownLatch replySeen) {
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
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.QueryReply) {
                    replySeen.countDown();
                }
                Thread.sleep(10);
            }
        } catch (IOException | InterruptedException e) {
            // transport closed
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        return TestFrames.readFrame(in);
    }
}
