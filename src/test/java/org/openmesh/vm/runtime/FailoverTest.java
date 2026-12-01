package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class FailoverTest {

    @Test
    void promotesReplicaWithLastFlushedStateAndContinues() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA).build();
        try {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer b to contact");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            a.tell(actor, CounterActor.delta(1));
            a.tell(actor, CounterActor.delta(2));
            a.tell(actor, CounterActor.delta(3));
            TestSupport.awaitValue(a, actor, 6);
            assertEquals(3, a.flush(actor));

            a.crash();

            TestSupport.await(TestSupport.WAIT,
                    () -> b.placement(actor)
                            .map(placement -> placement.nodeId().equals("b")
                                    && placement.epoch() == 2)
                            .orElse(false),
                    "node b to promote the actor");
            TestSupport.awaitValue(b, actor, 6);

            b.tell(actor, CounterActor.delta(4));
            TestSupport.awaitValue(b, actor, 10);
            assertEquals(4, b.queryState(actor).version());
        } finally {
            a.close();
            b.close();
        }
    }

    @Test
    void actorWithoutReplicaIsGoneAfterNodeDeath() {
        OpenMeshNode a = TestSupport.counterNode("a", 0).build();
        try {
            a.start();
            ActorId actor = a.createActor("counter-2", CounterActor.TYPE, true);
            a.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(a, actor, 5);
            assertThrows(IllegalStateException.class, () -> a.flush(actor),
                    "without a replica there is no durability barrier");

            a.crash();

            try (OpenMeshNode replacement = TestSupport.counterNode("a", 0).build()) {
                replacement.start();
                assertTrue(replacement.placement(actor).isEmpty(),
                        "no replica and no disk means the actor is gone");
                ActorId gone = actor;
                assertThrows(IllegalStateException.class,
                        () -> replacement.queryState(gone));
            }
        } finally {
            a.close();
        }
    }
}
