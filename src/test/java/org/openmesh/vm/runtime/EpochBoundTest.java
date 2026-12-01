package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class EpochBoundTest {

    @Test
    void aMaximumEpochPlacementCannotPoisonLaterMoves() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("victim", CounterActor.TYPE, false);

            try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                evil.send(new WireMessage.Placement(actor, "a", Long.MAX_VALUE, false,
                        CounterActor.TYPE));
                Thread.sleep(200);
            }

            assertEquals(1, a.placement(actor).orElseThrow().epoch(),
                    "an out-of-range epoch must be ignored");
            a.move(actor, "b");
            assertEquals("b", a.placement(actor).orElseThrow().nodeId());
        }
    }
}
