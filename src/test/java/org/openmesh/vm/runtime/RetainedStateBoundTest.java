package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class RetainedStateBoundTest {

    @Test
    void peerSnapshotsAndPlacementsRespectTheirLimits() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .stateCapacity(256)
                .maxReplicas(2)
                .maxDirectoryEntries(2)
                .build()) {
            node.start();
            try (TestPeer peer = TestPeer.connect("evil", node.port())) {
                for (int i = 0; i < 5; i++) {
                    peer.send(new WireMessage.StateSync(ActorId.of("ghost-" + i), "evil", 1,
                            true, CounterActor.TYPE, 1, true, 1, new byte[] {1}, List.of()));
                }
                Thread.sleep(400);
            }

            assertEquals(2, node.replicaCount());
            assertEquals(2, node.directorySize());
        }
    }
}
