package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class HealthSnapshotTest {

    @Test
    void reportsLocalActorsAndDirectoryEntries() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            assertFalse(node.health().started());
            node.start();
            assertTrue(node.health().started());

            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);
            node.tell(actor, CounterActor.delta(1));
            TestSupport.awaitValue(node, actor, 1);

            NodeHealth health = node.health();
            assertEquals("a", health.nodeId());
            assertEquals(1, health.localActors());
            assertEquals(1, health.directoryEntries());
            assertEquals(0, health.pendingTells());
        }
    }

    @Test
    void reportsReplicationStateOnOwnerAndReplica() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer b to contact");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            a.tell(actor, CounterActor.delta(1));
            TestSupport.awaitValue(a, actor, 1);
            a.flush(actor);

            assertEquals(0, a.health().replicationLagActors());
            assertEquals(0, a.health().heldReplicas());
            TestSupport.await(TestSupport.WAIT,
                    () -> b.health().heldReplicas() == 1, "replica to be visible");
        }
    }
}
