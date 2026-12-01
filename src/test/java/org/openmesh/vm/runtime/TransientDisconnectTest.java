package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class TransientDisconnectTest {

    @Test
    void aTransientSocketCloseDoesNotKillALivePeer() throws Exception {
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

            a.dropConnectionTo("b");
            assertTrue(a.isAlive("b"), "a socket close alone must not mark the peer dead");

            Thread.sleep(1_200); // longer than failureTimeout (800 ms)
            assertTrue(a.isAlive("b"), "heartbeats must keep the live peer alive");
            assertEquals("a", a.placement(actor).orElseThrow().nodeId());
            assertEquals(0, b.localCellCount(), "the replica must not be promoted");
        }
    }
}
