package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class FreshDurableFlushTest {

    @Test
    void aFreshDurableActorIsNotFlushedGreenWithoutAReplica() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .callTimeout(Duration.ofMillis(500))
                .build()) {
            a.start();
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);

            assertThrows(IllegalStateException.class,
                    () -> a.flush(actor, Duration.ofMillis(300)),
                    "version 0 without an acked replica is not durable");

            try (OpenMeshNode b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA).build()) {
                b.start();
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"),
                        "replica node to join");
                TestSupport.await(TestSupport.WAIT,
                        () -> a.health().unreplicatedDurableActors() == 0,
                        "replica assignment to the joined node");
                a.flush(actor, Duration.ofSeconds(5));
                TestSupport.await(TestSupport.WAIT,
                        () -> b.replicaData(actor).isPresent(),
                        "replica to be created after the node appears");
                assertTrue(b.replicaData(actor).isPresent());
            }
        }
    }
}
