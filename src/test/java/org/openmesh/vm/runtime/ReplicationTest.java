package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class ReplicationTest {

    @Test
    void durableActorReplicatesAndFlushWaitsForTheReplica() {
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
            a.tell(actor, CounterActor.delta(2));
            TestSupport.awaitValue(a, actor, 3);

            long version = a.flush(actor);

            assertEquals(2, version);
            TestSupport.await(TestSupport.WAIT,
                    () -> b.replicaData(actor).map(data -> data.version() == 2).orElse(false),
                    "replica version 2 on node b");
            ReplicaData replica = b.replicaData(actor).orElseThrow();
            assertEquals(3, CounterActor.value(replica.state()));
            assertEquals("a", replica.ownerNode());
            assertTrue(replica.durable());
        }
    }

    @Test
    void flushWithoutAReplicaFailsInsteadOfClaimingDurability() {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0).build()) {
            a.start();
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            a.tell(actor, CounterActor.delta(4));
            TestSupport.awaitValue(a, actor, 4);

            assertThrows(IllegalStateException.class,
                    () -> a.flush(actor, Duration.ofMillis(500)));
        }
    }
}
