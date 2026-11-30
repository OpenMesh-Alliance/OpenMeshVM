package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class DiscardedSyncAckTest {

    @Test
    void aDiscardedSyncIsNotAcknowledged() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("b", 0).stateCapacity(256)
                .peer("a", "127.0.0.1", TestSupport.freePort())
                .peer("c", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = ActorId.of("counter-1");

            try (TestPeer c = TestPeer.connect("c", node.port())) {
                c.send(new WireMessage.Placement(actor, "c", 2, true, CounterActor.TYPE));
                TestSupport.await(TestSupport.WAIT,
                        () -> node.placement(actor)
                                .map(placement -> placement.nodeId().equals("c"))
                                .orElse(false),
                        "conflicting placement");
            }

            try (TestPeer a = TestPeer.connect("a", node.port())) {
                a.readTimeoutMillis(300);
                a.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        1, true, 1, new byte[] {1}, List.of()));
                long deadline = System.nanoTime() + 1_500_000_000L;
                while (System.nanoTime() < deadline) {
                    try {
                        WireMessage message = a.receive();
                        assertTrue(!(message instanceof WireMessage.StateAck),
                                "a discarded sync must not be acknowledged");
                    } catch (SocketTimeoutException expected) {
                        // no ack within this window; heartbeats may still arrive
                    }
                }
            }
            assertTrue(node.replicaData(actor).isEmpty());
        }
    }
}
