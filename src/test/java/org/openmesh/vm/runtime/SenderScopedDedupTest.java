package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class SenderScopedDedupTest {

    @Test
    void theSameIdFromTwoSendersIsProcessedTwice() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("r", 0)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .peer("y", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);

            try (TestPeer x = TestPeer.connect("x", node.port());
                 TestPeer y = TestPeer.connect("y", node.port())) {
                x.send(new WireMessage.Tell(actor, 42L, CounterActor.delta(1)));
                y.send(new WireMessage.Tell(actor, 42L, CounterActor.delta(1)));
                TestSupport.await(TestSupport.WAIT,
                        () -> node.queryState(actor).version() == 2,
                        "both messages to be processed");
            }

            assertEquals(2, CounterActor.value(node.queryState(actor).state()));
            assertEquals(2, node.queryState(actor).version());
        }
    }
}
