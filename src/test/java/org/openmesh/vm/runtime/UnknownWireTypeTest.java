package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class UnknownWireTypeTest {

    @Test
    void anUnknownFrameIsIgnoredAndTheSessionStaysOpen() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);

            try (TestPeer peer = TestPeer.connect("x", node.port())) {
                peer.sendRaw(new byte[] {99});
                peer.send(new WireMessage.Tell(actor, 1L, CounterActor.delta(1)));

                TestSupport.await(TestSupport.WAIT,
                        () -> node.queryState(actor).version() == 1,
                        "the valid frame after the unknown one to be handled");
            }

            assertEquals(1, CounterActor.value(node.queryState(actor).state()));
        }
    }
}
