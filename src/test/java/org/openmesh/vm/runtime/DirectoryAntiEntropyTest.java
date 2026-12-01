package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A placement frame can be lost with a transient write failure and is never retried directly.
 * Periodic directory anti-entropy must repair a peer's directory without new actor traffic.
 */
class DirectoryAntiEntropyTest {

    @Test
    void aPeerReceivesTheDirectoryRepeatedlyWithoutNewEvents() throws Exception {
        int probePort = TestSupport.freePort();
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", probePort)
                .directorySyncInterval(Duration.ofMillis(300))
                .failureTimeout(Duration.ofSeconds(5))
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);

            try (TestPeer probe = TestPeer.connect("probe", node.port())) {
                probe.send(new WireMessage.Heartbeat("probe", 1));
                AtomicInteger placements = new AtomicInteger();
                long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                while (System.nanoTime() < deadline && placements.get() < 3) {
                    WireMessage message = probe.receive();
                    if (message instanceof WireMessage.Placement placement
                            && placement.actor().equals(actor)) {
                        placements.incrementAndGet();
                    }
                }
                assertTrue(placements.get() >= 3,
                        "expected repeated directory syncs, saw " + placements.get());
            }
        }
    }
}
