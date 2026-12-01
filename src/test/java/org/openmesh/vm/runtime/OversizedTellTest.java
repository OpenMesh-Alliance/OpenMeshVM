package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.TcpTransport;
import org.openmesh.vm.transport.WireMessage;

/**
 * A payload that cannot fit a TELL frame must fail fast, and a local encoding failure must not
 * tear down a healthy session and discard unrelated queued frames.
 */
class OversizedTellTest {

    @Test
    void tellRejectsAPayloadOverTheWireLimit() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);
            assertThrows(IllegalArgumentException.class,
                    () -> node.tell(actor, new byte[Codec.MAX_BYTES]));
            assertEquals(0, node.health().pendingTells());

            node.tell(actor, CounterActor.delta(1));
            TestSupport.awaitValue(node, actor, 1);
        }
    }

    @Test
    void aLocalEncodeFailureDoesNotCloseTheSession() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch delivered = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> reader(server, delivered));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("x");
                transport.send("p", new WireMessage.Tell(actor, 1,
                        new byte[Codec.MAX_BYTES]));
                transport.send("p", new WireMessage.Tell(actor, 2, new byte[] {1}));

                assertTrue(delivered.await(5, TimeUnit.SECONDS),
                        "the next frame must still be delivered");
                assertEquals(1, transport.sessions().size(),
                        "an encode failure must not close the session");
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

    private static void reader(ServerSocket server, CountDownLatch delivered) {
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
                if (message instanceof WireMessage.Tell tell && tell.messageId() == 2) {
                    delivered.countDown();
                }
            }
        } catch (IOException e) {
            // transport closed
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
