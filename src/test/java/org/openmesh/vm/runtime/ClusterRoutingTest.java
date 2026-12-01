package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class ClusterRoutingTest {

    @Test
    void routesTellsAndQueriesBetweenNodes() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build()) {
            a.start();
            b.start();
            TestSupport.awaitContact(a, "b");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, false);

            TestSupport.await(TestSupport.WAIT,
                    () -> b.placement(actor).isPresent(),
                    "placement to reach node b");

            b.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(b, actor, 5);

            a.tell(actor, CounterActor.delta(7));
            TestSupport.awaitValue(a, actor, 12);

            assertEquals("a", b.queryState(actor).ownerNode());
            assertEquals(2, b.flush(actor), "remote flush and reply path");
        }
    }
}
