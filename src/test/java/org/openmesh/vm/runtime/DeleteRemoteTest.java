package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class DeleteRemoteTest {

    @Test
    void aRemoteDeleteDropsTheReplicaAndAllowsARecreate() {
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
            ActorId actor = a.createActor("session-remote", "echo", true, 4096);
            TestSupport.await(Duration.ofSeconds(10), () -> b.replicaData(actor).isPresent(),
                    "replica on b");

            assertTrue(b.deleteActor(actor, Duration.ofSeconds(2)));
            TestSupport.await(Duration.ofSeconds(5), () -> b.replicaData(actor).isEmpty(),
                    "replica drop on b");
            assertEquals(0, a.localCellCount());
            assertTrue(b.placement(actor).orElseThrow().deleted());

            a.crash();
            TestSupport.await(Duration.ofSeconds(5), () -> !b.isAlive("a"),
                    "a marked dead on b");
            assertTrue(b.placement(actor).orElseThrow().deleted(),
                    "a tombstone must outlive the node that wrote it");

            ActorId recreated = b.createActor("session-remote", "echo", false, 4096);
            assertEquals(3, b.placement(recreated).orElseThrow().epoch());
            assertArrayEquals(longBytes(0), b.ask(recreated, longBytes(0), Duration.ofSeconds(2)));
        }
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
