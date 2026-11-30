package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class PendingTellBoundTest {

    @Test
    void pendingTellsAreBounded() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .maxPendingTells(10)
                .build()) {
            node.start();
            ActorId actor = ActorId.of("remote-1");
            try (TestPeer b = TestPeer.connect("b", node.port())) {
                b.send(new WireMessage.Placement(actor, "b", 1, true, CounterActor.TYPE));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.placement(actor)
                                .map(placement -> placement.nodeId().equals("b"))
                                .orElse(false),
                        "remote placement");

                for (int i = 0; i < 100; i++) {
                    node.tell(actor, CounterActor.delta(1));
                }
                Thread.sleep(100);

                assertTrue(node.health().pendingTells() <= 10,
                        "pending=" + node.health().pendingTells());
            }
        }
    }
}
