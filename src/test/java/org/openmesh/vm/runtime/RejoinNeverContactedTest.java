package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class RejoinNeverContactedTest {

    @Test
    void aPeerFirstSeenAfterTheLocalTimeoutIsAdmitted() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
        try {
            a.start();
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, false);
            a.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(a, actor, 5);

            // Never contacted: the failure timeout marks b dead without any incarnation.
            Thread.sleep(1_200);
            assertTrue(!a.isAlive("b"));

            try (OpenMeshNode b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA).build()) {
                b.start();
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"),
                        "first contact to re-admit the peer");
                TestSupport.await(TestSupport.WAIT,
                        () -> b.placement(actor).isPresent(),
                        "directory bootstrap after rejoin");
                assertEquals(5, CounterActor.value(b.queryState(actor).state()));
            }
        } finally {
            a.close();
        }
    }
}
