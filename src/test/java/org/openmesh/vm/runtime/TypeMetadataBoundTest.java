package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class TypeMetadataBoundTest {

    @Test
    void oversizedPlacementOrReplicaTypesAreNotRetained() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .maxDirectoryEntries(2)
                .maxReplicas(2)
                .build()) {
            node.start();
            String huge = "x".repeat(8 * 1024 * 1024);
            ActorId actor = ActorId.of("ghost");

            try (TestPeer evil = TestPeer.connect("evil", node.port())) {
                evil.send(new WireMessage.Placement(actor, "evil", 1, true, huge));
                evil.send(new WireMessage.StateSync(actor, "evil", 1, true, huge,
                        1, true, 1, new byte[] {1}, List.of()));
                Thread.sleep(300);
            }

            assertTrue(node.placement(actor).isEmpty(), "the placement must be rejected");
            assertEquals(0, node.health().heldReplicas());
            assertEquals(0, node.health().directoryEntries());
        }
    }
}
