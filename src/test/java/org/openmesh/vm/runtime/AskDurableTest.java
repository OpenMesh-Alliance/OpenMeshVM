package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Durability;
import org.openmesh.vm.api.UnreplicatedException;

class AskDurableTest {

    @Test
    void aReplicaAcknowledgedAskSurvivesTheOwnerDeath() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("echo", TestActors.RequestEcho::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("durable-echo", "echo", true, 4096);
            TestSupport.await(Duration.ofSeconds(10), () -> b.replicaData(actor).isPresent(),
                    "durable replica on b");

            assertArrayEquals(longBytes(2), a.ask(actor, longBytes(2), Duration.ofSeconds(2),
                    Durability.REPLICA_ACK));

            a.crash();
            TestSupport.await(Duration.ofSeconds(10), () -> b.placement(actor)
                            .map(placement -> placement.nodeId().equals("b") && !placement.deleted())
                            .orElse(false),
                    "promotion of durable-echo on b");

            assertArrayEquals(longBytes(2), b.ask(actor, longBytes(0), Duration.ofSeconds(2)));
        }
    }

    @Test
    void aVolatileActorCannotBeDurablyAsked() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("volatile-echo", "echo", false, 4096);

            assertThrows(UnreplicatedException.class, () -> node.ask(actor, longBytes(1),
                    Duration.ofSeconds(1), Durability.REPLICA_ACK));
        }
    }

    @Test
    void aDurableActorWithoutAReplicaFails() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("lonely-echo", "echo", true, 4096);

            assertThrows(UnreplicatedException.class, () -> node.ask(actor, longBytes(1),
                    Duration.ofSeconds(1), Durability.REPLICA_ACK));
        }
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
