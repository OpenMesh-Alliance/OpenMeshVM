package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * A dropped initial replica snapshot must be retried, and a bulk replica repair must converge
 * without new actor traffic.
 */
class ReplicaRepairTest {

    @Test
    void aDroppedInitialSyncIsRetriedUntilAcknowledged() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            AtomicInteger syncs = new AtomicInteger();
            Thread.ofVirtual().start(() -> serve(socket, syncs));
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("probe", "127.0.0.1", socket.getLocalPort())
                    .failureTimeout(Duration.ofSeconds(30))
                    .build()) {
                node.start();
                TestSupport.await(TestSupport.WAIT, () -> node.isAlive("probe"),
                        "probe contact");
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);

                TestSupport.await(Duration.ofSeconds(5), () -> syncs.get() >= 2,
                        "the dropped initial sync to be retried");
                TestSupport.await(Duration.ofSeconds(5), () -> {
                    NodeHealth health = node.health();
                    return node.isReplicated(actor) && health.replicationLagActors() == 0;
                }, "the retried sync to be acknowledged");
            }
        }
    }

    @Test
    void aBulkReplicaRepairConvergesWithoutActorTraffic() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode b = null;
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .build()) {
            a.start();
            int actors = 300;
            for (int i = 0; i < actors; i++) {
                a.createActor("counter-" + i, CounterActor.TYPE, true);
            }
            assertEquals(actors, a.health().unreplicatedDurableActors(),
                    "no replica exists before the peer joins");

            b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA)
                    .build();
            b.start();
            OpenMeshNode replica = b;
            TestSupport.await(Duration.ofSeconds(20), () -> {
                NodeHealth health = a.health();
                return health.replicationLagActors() == 0
                        && health.unreplicatedDurableActors() == 0
                        && replica.replicaCount() == actors;
            }, "all replicas to be repaired without further actor traffic");
        } finally {
            if (b != null) {
                b.close();
            }
        }
    }

    @Test
    void aBulkRepairWithRealStateRespectsTheOutboundByteBudget() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("grow", GrowActor::new)
                .stateCapacity(1024 * 1024)
                .build()) {
            a.start();
            int actors = 100;
            for (int i = 0; i < actors; i++) {
                ActorId actor = a.createActor("grow-" + i, "grow", true);
                a.tell(actor, new byte[0]);
            }
            TestSupport.await(TestSupport.WAIT, () -> a.health().mailboxDepth() == 0,
                    "all actors to grow their state");

            try (OpenMeshNode b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA)
                    .actorType("grow", GrowActor::new)
                    .stateCapacity(1024 * 1024)
                    .build()) {
                b.start();
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
                long baselineDrops = a.health().droppedFrames();
                TestSupport.await(Duration.ofSeconds(30), () -> {
                    NodeHealth health = a.health();
                    return health.replicationLagActors() == 0
                            && health.unreplicatedDurableActors() == 0
                            && b.replicaCount() == actors;
                }, "all 1 MiB replicas to converge");
                assertEquals(baselineDrops, a.health().droppedFrames(),
                        "a bulk repair must be paced by bytes, not burst into the queue");
            }
        }
    }

    static final class GrowActor implements org.openmesh.vm.api.Actor {
        @Override
        public void onMessage(org.openmesh.vm.api.ActorContext context,
                              org.openmesh.vm.api.Message message) {
            context.state().usedBytes(1024 * 1024);
            context.state().writeByte(0, (byte) 1);
        }
    }

    private static void serve(ServerSocket server, AtomicInteger syncs) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            writeFrame(out, new WireMessage.Hello("probe"));
            Thread.ofVirtual().start(() -> heartbeat(out));
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.StateSync sync) {
                    // Ignore the first full snapshot: simulate a dropped frame.
                    if (syncs.incrementAndGet() > 1) {
                        writeFrame(out, new WireMessage.StateAck(sync.actor(), sync.version(),
                                sync.snapshotId()));
                    }
                }
            }
        } catch (IOException e) {
            // node closed
        }
    }

    private static void heartbeat(DataOutputStream out) {
        try {
            while (true) {
                Thread.sleep(100);
                writeFrame(out, new WireMessage.Heartbeat("probe", 1));
            }
        } catch (IOException | InterruptedException e) {
            // node closed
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
