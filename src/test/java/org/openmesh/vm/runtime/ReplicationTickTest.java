package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/**
 * A dirty durable actor with a drained mailbox is replicated on the tick. A backlogged actor
 * cannot send a state-only snapshot (it would erase the flushed mailbox), so dispatching a task
 * that immediately does nothing burns an executor task per actor per tick.
 */
class ReplicationTickTest {

    @Test
    void aBackloggedDurableActorDoesNotDispatchNoopReplicationTasks() {
        TestActors.Slow slowActor = new TestActors.Slow(150);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("slow", () -> slowActor)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .actorType("slow", () -> slowActor)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");

            ActorId backlogged = a.createActor("slow-1", "slow", true);
            TestSupport.await(TestSupport.WAIT, replicated(a, backlogged),
                    "slow actor replicated");
            for (int i = 0; i < 20; i++) {
                a.tell(backlogged, new byte[] {1});
            }
            sleep(500); // the first message is processed (dirty), 19 are still queued

            long backloggedDispatches = a.replicationDispatches();
            sleep(600);
            assertEquals(backloggedDispatches, a.replicationDispatches(),
                    "a backlogged actor must not dispatch replication tasks");

            ActorId fast = a.createActor("counter-1", CounterActor.TYPE, true);
            TestSupport.await(TestSupport.WAIT, replicated(a, fast),
                    "fast actor replicated");
            long beforeFast = a.replicationDispatches();
            a.tell(fast, CounterActor.delta(1));
            TestSupport.await(Duration.ofSeconds(5),
                    () -> a.replicationDispatches() > beforeFast,
                    "a drained dirty actor to be replicated");
        }
    }

    private static java.util.function.BooleanSupplier replicated(OpenMeshNode node, ActorId actor) {
        return () -> {
            NodeHealth health = node.health();
            return node.isReplicated(actor) && health.replicationLagActors() == 0;
        };
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
