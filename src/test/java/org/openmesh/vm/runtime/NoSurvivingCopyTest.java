package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/**
 * The survival contract is "at least one copy survives". With one replica, losing both the owner
 * and the replica holder must remove the actor, not resurrect it from a third node that never
 * held it.
 */
class NoSurvivingCopyTest {

    @Test
    void anActorWithNoSurvivingCopyIsGoneAndNotResurrected() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        OpenMeshNode a = node("a", portA, portB, portC);
        OpenMeshNode b = node("b", portB, portA, portC);
        OpenMeshNode c = node("c", portC, portA, portB);
        try {
            a.start();
            b.start();
            c.start();
            TestSupport.awaitContact(a, "b");
            TestSupport.awaitContact(a, "c");

            ActorId actor = a.createActor("orphan-1", CounterActor.TYPE, false);
            a.tell(actor, CounterActor.delta(7));
            TestSupport.awaitValue(a, actor, 7);
            a.flush(actor);

            OpenMeshNode holder = b.replicaData(actor).isPresent() ? b
                    : c.replicaData(actor).isPresent() ? c : null;
            assertTrue(holder != null, "the actor must have a replica before the failure");
            OpenMeshNode survivor = holder == b ? c : b;

            a.crash();
            holder.crash();

            TestSupport.await(TestSupport.WAIT,
                    () -> !survivor.isAlive("a") && !survivor.isAlive(holder.nodeId()),
                    "the survivor to declare both holders dead");
            TestSupport.await(TestSupport.WAIT,
                    () -> survivor.placement(actor).isEmpty(),
                    "the orphaned directory entry to expire");
            assertThrows(IllegalStateException.class, () -> survivor.queryState(actor));
        } finally {
            a.close();
            b.close();
            c.close();
        }
    }

    private static OpenMeshNode node(String id, int port, int peer1Port, int peer2Port) {
        String peer1 = id.equals("a") ? "b" : id.equals("b") ? "a" : "a";
        String peer2 = id.equals("c") ? "b" : "c";
        return TestSupport.counterNode(id, port)
                .peer(peer1, "127.0.0.1", peer1Port)
                .peer(peer2, "127.0.0.1", peer2Port)
                .failureTimeout(Duration.ofSeconds(5))
                .build();
    }
}
