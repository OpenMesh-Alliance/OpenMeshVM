package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.demo.CounterActor;

class ReplicaResyncTest {

    @Test
    void aLatePeerReceivesEveryMissingReplicaInBatches() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA).build();
        try {
            a.start();
            int actors = 200;
            for (int i = 0; i < actors; i++) {
                a.createActor("resync-" + i, CounterActor.TYPE, false);
            }
            assertEquals(0, a.replicaCount(), "no replica before the peer exists");

            b.start();
            TestSupport.awaitContact(a, "b");
            TestSupport.await(TestSupport.WAIT,
                    () -> b.replicaCount() == actors,
                    "all missing replicas to arrive in paced batches");
            assertEquals(actors, b.replicaCount());
        } finally {
            a.close();
            b.close();
        }
    }
}
