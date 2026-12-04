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

class InboundStateValidationTest {

    @Test
    void oversizedTransferLeavesTheExistingActorIntact() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).stateCapacity(256)
                .peer("evil", "127.0.0.1", TestSupport.freePort()).build()) {
            node.start();
            ActorId actor = node.createActor("victim", CounterActor.TYPE, false);

            try (TestPeer peer = TestPeer.connect("evil", node.port())) {
                peer.send(new WireMessage.Transfer(actor, 2, false, CounterActor.TYPE, 1024, 1,
                        new byte[2048], List.of()));
                Thread.sleep(300);
            }

            assertEquals(1, node.localCellCount(), "the old actor must not be removed");
            assertEquals(0, node.queryState(actor).version());
            assertEquals("a", node.placement(actor).orElseThrow().nodeId());
        }
    }

    @Test
    void oversizedSyncCreatesNoReplicaOrPlacement() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).stateCapacity(256)
                .peer("evil", "127.0.0.1", TestSupport.freePort()).build()) {
            node.start();
            ActorId ghost = ActorId.of("ghost");

            try (TestPeer peer = TestPeer.connect("evil", node.port())) {
                peer.send(new WireMessage.StateSync(ghost, "evil", 1, true, CounterActor.TYPE,
                        1024, 1, true, 1, new byte[2048], List.of(), 0L));
                Thread.sleep(300);
            }

            assertTrue(node.replicaData(ghost).isEmpty());
            assertTrue(node.placement(ghost).isEmpty());
        }
    }

    @Test
    void aNegativeTransferVersionCreatesNoCell() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort()).build()) {
            node.start();
            ActorId ghost = ActorId.of("ghost");

            try (TestPeer peer = TestPeer.connect("evil", node.port())) {
                peer.send(new WireMessage.Placement(ghost, "evil", 1, true,
                        CounterActor.TYPE));
                peer.send(new WireMessage.Transfer(ghost, 2, true, CounterActor.TYPE, -1,
                        new byte[8], List.of()));
                Thread.sleep(300);
            }

            assertEquals(0, node.localCellCount(),
                    "a transfer with a negative version must not install a cell");
        }
    }
}
