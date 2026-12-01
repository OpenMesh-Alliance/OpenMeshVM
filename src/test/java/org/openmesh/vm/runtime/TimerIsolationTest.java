package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class TimerIsolationTest {

    @Test
    void aSlowActorDoesNotStarveHeartbeats() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("slow", () -> new TestActors.Slow(3_000))
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer b to contact");
            ActorId actor = a.createActor("slow-1", "slow", true);
            a.flush(actor); // replica exists on b before the slow message

            a.tell(actor, new byte[0]);
            Thread.sleep(2_000); // well past the 800 ms failure timeout

            assertTrue(b.isAlive("a"), "heartbeats must continue while the actor is busy");
            assertEquals("a", b.placement(actor).orElseThrow().nodeId());
            assertEquals(0, b.localCellCount(), "the replica must not be promoted");

            TestSupport.await(Duration.ofSeconds(10),
                    () -> value(a, actor) == 1, "slow message to complete");
            assertEquals("a", b.placement(actor).orElseThrow().nodeId());
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        try {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
