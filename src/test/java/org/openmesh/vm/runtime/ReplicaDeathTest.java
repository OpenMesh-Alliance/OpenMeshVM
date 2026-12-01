package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class ReplicaDeathTest {

    @Test
    void replicaDeathMarksTheActorUnreplicatedAndFlushFailsFast() throws Exception {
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
            TestSupport.awaitValue(a, actor, 1);
            assertEquals(1, a.flush(actor));
            assertTrue(a.isReplicated(actor));

            b.crash();
            TestSupport.await(TestSupport.WAIT, () -> !a.isAlive("b"),
                    "node a to detect the dead replica");
            TestSupport.await(TestSupport.WAIT, () -> !a.isReplicated(actor),
                    "replica repair to clear the dead replica");
            assertFalse(a.isReplicated(actor));

            long started = System.nanoTime();
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> a.flush(actor, Duration.ofSeconds(3)));
            long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
            assertTrue(elapsedMs < 500, "flush should fail fast, took " + elapsedMs + " ms");
            assertEquals(1, CounterActor.value(a.queryState(actor).state()));
        } finally {
            a.close();
            b.close();
        }
    }
}
