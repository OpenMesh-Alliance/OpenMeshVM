package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/**
 * A target that dies while the source is still freezing the actor must fail the move cleanly:
 * the actor keeps its accepted messages and keeps processing, and replicas of the dead node's
 * durable actors are still promoted.
 */
class MoveTargetDeathDuringFreezeTest {

    @Test
    void aTargetDyingDuringTheFreezeLeavesTheSourceServing() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        gate = new TestActors.Blocking(entered, release);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("gate", () -> gate)
                .build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("gate", () -> gate)
                .build();
        try {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b") && b.isAlive("a"),
                    "peer contact");

            ActorId durable = b.createActor("dur-1", CounterActor.TYPE, true);
            b.flush(durable);
            TestSupport.await(TestSupport.WAIT, () -> a.replicaData(durable).isPresent(),
                    "replica on a");

            ActorId gateActor = a.createActor("gate-1", "gate", false);
            a.tell(gateActor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS), "gate actor to start");
            a.tell(gateActor, new byte[0]);
            a.tell(gateActor, new byte[0]);

            AtomicReference<Throwable> moveFailure = new AtomicReference<>();
            Thread.ofVirtual().start(() -> {
                try {
                    a.move(gateActor, "b", Duration.ofSeconds(10));
                } catch (Throwable failure) {
                    moveFailure.set(failure);
                }
            });
            TestSupport.await(TestSupport.WAIT, () -> a.health().pendingMoves() == 1,
                    "the move to start freezing");

            b.crash();
            TestSupport.await(Duration.ofSeconds(5), () -> !a.isAlive("b"),
                    "a to notice the dead target");
            // Give the repair task time to fail the move while the actor is still freezing.
            Thread.sleep(300);
            release.countDown();

            TestSupport.await(Duration.ofSeconds(15), () -> moveFailure.get() != null,
                    "the move to fail");
            assertThrows(IllegalStateException.class, () -> {
                throw moveFailure.get();
            });

            // All three accepted messages survive: the in-flight one completes and the two
            // queued ones are restored.
            TestSupport.awaitValue(a, gateActor, 3);
            TestSupport.await(Duration.ofSeconds(5), () -> a.health().pendingMoves() == 0,
                    "the move context to be cleaned up");

            // The dead node's durable actor is still promoted from a's replica.
            TestSupport.await(Duration.ofSeconds(10),
                    () -> a.placement(durable).map(p -> p.nodeId().equals("a")).orElse(false),
                    "the replica of the dead node to be promoted");
            assertEquals(0, CounterActor.value(a.queryState(durable).state()));
        } finally {
            release.countDown();
            a.close();
            b.close();
        }
    }

    private static CountDownLatch entered;
    private static CountDownLatch release;
    private static TestActors.Blocking gate;
}
