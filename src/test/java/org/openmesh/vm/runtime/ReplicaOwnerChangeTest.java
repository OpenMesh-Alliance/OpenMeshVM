package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

class ReplicaOwnerChangeTest {

    @Test
    void aSnapshotFromANewOwnerReplacesAnEqualVersionSnapshot() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("b", 0).stateCapacity(256)
                .peer("a", "127.0.0.1", TestSupport.freePort())
                .peer("c", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = ActorId.of("actor-1");
            byte[] state = ByteBuffer.allocate(Long.BYTES).putLong(7).array();

            try (TestPeer a = TestPeer.connect("a", node.port())) {
                a.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        1, false, 0, state, List.of()));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.replicaData(actor)
                                .map(data -> data.ownerNode().equals("a")).orElse(false),
                        "old-owner replica");
            }

            try (TestPeer c = TestPeer.connect("c", node.port())) {
                c.send(new WireMessage.StateSync(actor, "c", 2, true, CounterActor.TYPE,
                        1, false, 0, state, List.of()));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.replicaData(actor)
                                .map(data -> data.ownerNode().equals("c")
                                        && data.epoch() == 2).orElse(false),
                        "new-owner replica at the same version");
            }

            assertTrue(node.replicaData(actor).isPresent());
            assertEquals("c", node.replicaData(actor).orElseThrow().ownerNode());
        }
    }
}
