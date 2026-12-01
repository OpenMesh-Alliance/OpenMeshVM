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
import java.util.concurrent.atomic.AtomicBoolean;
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
            ScriptedReplica replica = new ScriptedReplica(replicaSocket);
            replica.start();
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replicaSocket.getLocalPort())
                    .failureTimeout(Duration.ofSeconds(5))
                    .build()) {
                node.start();
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
                awaitReplicated(node, actor);

                replica.acknowledge.set(false);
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

    @Test
    void aCallerTimeoutLongerThanCallTimeoutIsHonoured() throws Exception {
        try (ServerSocket replicaSocket = new ServerSocket(0)) {
            ScriptedReplica replica = new ScriptedReplica(replicaSocket);
            replica.start();
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replicaSocket.getLocalPort())
                    .callTimeout(Duration.ofMillis(300))
                    .failureTimeout(Duration.ofSeconds(5))
                    .build()) {
                node.start();
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
                awaitReplicated(node, actor);

                replica.acknowledge.set(false);
                node.tell(actor, CounterActor.delta(1));
                TestSupport.awaitValue(node, actor, 1);

                long started = System.nanoTime();
                assertThrows(IllegalStateException.class,
                        () -> node.flush(actor, Duration.ofSeconds(2)));
                long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

                assertTrue(elapsedMs >= 1_500,
                        "flush gave up after " + elapsedMs + " ms instead of the caller's 2000 ms");
            }
        }
    }

    private static void awaitReplicated(OpenMeshNode node, ActorId actor) {
        TestSupport.await(TestSupport.WAIT, () -> {
            NodeHealth health = node.health();
            return node.isReplicated(actor) && health.replicationLagActors() == 0;
        }, "actor to be replicated");
    }

    /** A peer that acks state syncs until told to stop, and keeps heartbeating. */
    private static final class ScriptedReplica {

        private final ServerSocket server;
        private final AtomicBoolean acknowledge = new AtomicBoolean(true);

        private ScriptedReplica(ServerSocket server) {
            this.server = server;
        }

        private void start() {
            Thread.ofVirtual().start(this::serve);
        }

        private void serve() {
            try (Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(
                        new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(
                        new BufferedOutputStream(socket.getOutputStream()));
                readFrame(in);
                writeFrame(out, new WireMessage.Hello("b"));
                Thread.ofVirtual().start(() -> heartbeat(out));
                while (true) {
                    WireMessage message = readFrame(in);
                    if (message instanceof WireMessage.StateSync sync && acknowledge.get()) {
                        writeFrame(out, new WireMessage.StateAck(sync.actor(), sync.version(),
                                sync.snapshotId()));
                    }
                }
            } catch (IOException e) {
                // node closed
            }
        }

        private void heartbeat(DataOutputStream out) {
            try {
                while (true) {
                    Thread.sleep(100);
                    writeFrame(out, new WireMessage.Heartbeat("b", 1));
                }
            } catch (IOException | InterruptedException e) {
                // node closed
            }
        }
    }

    private static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
        byte[] payload = Codec.encode(message);
        synchronized (out) {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
