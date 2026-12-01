package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * A peer must be repaired after the directory changed, but an idle directory must not generate
 * periodic traffic.
 */
class DirectoryAntiEntropyTest {

    @Test
    void aChangedDirectoryIsRepairedButAnIdleOneStaysSilent() throws Exception {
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
                // The handshake resync and the first-contact snapshot both run now; let them
                // settle before measuring idle traffic.
                drain(probe, Duration.ofMillis(600));

                AtomicInteger placements = new AtomicInteger();
                assertTrue(!awaitPlacement(probe, actor, placements, 1, Duration.ofMillis(800)),
                        "an idle directory must not be re-sent every interval");

                // A change bumps the directory version and triggers a repair snapshot.
                node.createActor("counter-2", CounterActor.TYPE, false);
                assertTrue(awaitPlacement(probe, actor, placements, 1, Duration.ofSeconds(3)),
                        "a changed directory must be re-sent");
                assertEquals(1, placements.get(), "the repair sends the directory once per change");
            }
        }
    }

    /** Reads and discards frames for the given duration. */
    private static void drain(TestPeer probe, Duration duration) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            probe.readTimeoutMillis(50);
            try {
                probe.receive();
            } catch (java.net.SocketTimeoutException e) {
                // nothing yet
            }
        }
    }

    /** Reads frames until the actor's placement was seen {@code target} times. */
    private static boolean awaitPlacement(TestPeer probe, ActorId actor, AtomicInteger seen,
                                          int target, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline && seen.get() < target) {
            probe.readTimeoutMillis(50);
            try {
                WireMessage message = probe.receive();
                if (message instanceof WireMessage.Placement placement
                        && placement.actor().equals(actor)) {
                    seen.incrementAndGet();
                }
            } catch (java.net.SocketTimeoutException e) {
                // nothing yet
            }
        }
        return seen.get() >= target;
    }
}
