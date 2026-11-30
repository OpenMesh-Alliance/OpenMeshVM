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
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

class FlushTimeoutTest {

    @Test
    void flushFailsWithinTheTimeoutWhenTheReplicaNeverAcks() throws Exception {
        try (ServerSocket replicaSocket = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> silentPeer(replicaSocket));
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replicaSocket.getLocalPort())
                    .build()) {
                node.start();
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
                node.tell(actor, CounterActor.delta(1));
                TestSupport.awaitValue(node, actor, 1);

                long started = System.nanoTime();
                assertThrows(IllegalStateException.class,
                        () -> node.flush(actor, Duration.ofMillis(500)));
                long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

                assertEquals(0, node.health().pendingFlushes());
                assertTrue(elapsedMs < 2_000, "flush waited " + elapsedMs + " ms");
            }
        }
    }

    private static void silentPeer(ServerSocket server) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in); // HELLO
            writeFrame(out, new WireMessage.Hello("b"));
            while (true) {
                readFrame(in); // deliberately never acknowledge anything
            }
        } catch (IOException ignored) {
            // test fixture shut down
        }
    }

    private static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
        byte[] payload = Codec.encode(message);
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
