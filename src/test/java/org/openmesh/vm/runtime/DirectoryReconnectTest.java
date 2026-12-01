package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A peer that received only part of a directory snapshot and then reconnects must still converge.
 * Completion must not be recorded when the snapshot was only enqueued; a new session resyncs.
 */
class DirectoryReconnectTest {

    @Test
    void aReconnectingPeerReceivesTheMissingPlacements() throws Exception {
        int probePort = TestSupport.freePort();
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", probePort)
                .directorySyncInterval(Duration.ofMillis(200))
                .failureTimeout(Duration.ofSeconds(5))
                .build()) {
            node.start();
            int actors = 300;
            for (int i = 0; i < actors; i++) {
                node.createActor("c-" + i, CounterActor.TYPE, false);
            }

            // First session: read a few placements, then drop the socket mid-snapshot.
            try (TestPeer first = TestPeer.connect("probe", node.port())) {
                first.send(new WireMessage.Heartbeat("probe", 1));
                for (int i = 0; i < 20; i++) {
                    first.receive();
                }
                // Let the node finish writing the whole snapshot into this socket, then drop it:
                // those frames are lost, which is the scenario a reconnect must repair.
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.health().outboundQueueDepth() == 0,
                        "the snapshot to be written to the first session");
                Thread.sleep(100);
            }

            // Reconnect within the failure timeout: a new session must trigger a fresh snapshot.
            try (TestPeer second = TestPeer.connect("probe", node.port())) {
                second.send(new WireMessage.Heartbeat("probe", 1));
                Set<String> seen = new HashSet<>();
                long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
                while (System.nanoTime() < deadline && seen.size() < actors) {
                    second.readTimeoutMillis(50);
                    try {
                        WireMessage message = second.receive();
                        if (message instanceof WireMessage.Placement placement) {
                            seen.add(placement.actor().value());
                        }
                    } catch (SocketTimeoutException e) {
                        // nothing yet
                    }
                }
                assertTrue(seen.size() >= actors - 5,
                        "the reconnected peer missed placements: saw " + seen.size()
                                + " of " + actors);
            }
        }
    }
}
