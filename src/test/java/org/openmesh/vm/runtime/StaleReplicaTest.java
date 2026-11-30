package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class StaleReplicaTest {

    @Test
    void placementFromANewOwnerDropsTheOldReplica() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("d", 0).stateCapacity(256)
                .peer("a", "127.0.0.1", TestSupport.freePort())
                .peer("b", "127.0.0.1", TestSupport.freePort()).build()) {
            node.start();
            ActorId actor = ActorId.of("moved");
            byte[] state = ByteBuffer.allocate(Long.BYTES).putLong(3).array();

            try (TestPeer peer = TestPeer.connect("a", node.port())) {
                peer.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        2, true, 1, state, List.of()));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.replicaData(actor).isPresent(), "replica to arrive");

                peer.send(new WireMessage.Placement(actor, "b", 2, true, CounterActor.TYPE));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.placement(actor)
                                .map(placement -> placement.nodeId().equals("b"))
                                .orElse(false),
                        "placement to move to b");
            }

            assertTrue(node.replicaData(actor).isEmpty(),
                    "a replica for the old owner must not survive the placement change");
        }
    }
}
