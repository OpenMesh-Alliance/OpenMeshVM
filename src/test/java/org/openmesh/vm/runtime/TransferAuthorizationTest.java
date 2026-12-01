package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class TransferAuthorizationTest {

    @Test
    void aConfiguredMemberCannotOverwriteAnActorItDoesNotOwn() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = node.createActor("victim", CounterActor.TYPE, true);
            byte[] forged = ByteBuffer.allocate(Long.BYTES).putLong(777).array();

            try (TestPeer evil = TestPeer.connect("evil", node.port())) {
                evil.send(new WireMessage.Transfer(actor, 2, false, CounterActor.TYPE,
                        1, forged, List.of()));
                Thread.sleep(300);
            }

            assertEquals(0, CounterActor.value(node.queryState(actor).state()));
            assertEquals("a", node.placement(actor).orElseThrow().nodeId());
            assertEquals(1, node.placement(actor).orElseThrow().epoch());
        }
    }
}
