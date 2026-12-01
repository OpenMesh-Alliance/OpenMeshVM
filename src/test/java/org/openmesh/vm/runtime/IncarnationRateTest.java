package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A member can increase the heartbeat incarnation arbitrarily often; each increase is
 * indistinguishable from a restart. Reconciliation (promotion scans plus a full resnapshot of
 * every actor) must therefore be rate-limited instead of running per heartbeat.
 */
class IncarnationRateTest {

    @Test
    void repeatedIncarnationBumpsDoNotResnapshotEveryHeartbeat() throws Exception {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .failureTimeout(Duration.ofSeconds(30))
                .build()) {
            a.start();
            try (TestPeer b = TestPeer.connect("b", a.port())) {
                b.send(new WireMessage.Heartbeat("b", 100));
                ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
                WireMessage sync = await(a, b, WireMessage.StateSync.class, Duration.ofSeconds(5));
                b.send(new WireMessage.StateAck(actor, ((WireMessage.StateSync) sync).version(),
                        ((WireMessage.StateSync) sync).snapshotId()));

                int bumps = 5;
                for (int i = 1; i <= bumps; i++) {
                    b.send(new WireMessage.Heartbeat("b", 100 + i));
                }
                int syncs = 0;
                long deadline = System.nanoTime() + Duration.ofMillis(700).toNanos();
                while (System.nanoTime() < deadline) {
                    try {
                        if (b.receive() instanceof WireMessage.StateSync update) {
                            syncs++;
                            b.send(new WireMessage.StateAck(update.actor(), update.version(),
                                    update.snapshotId()));
                        }
                    } catch (SocketTimeoutException e) {
                        // nothing yet
                    }
                }
                assertTrue(syncs <= 2,
                        "each incarnation bump must not force a full resnapshot, saw " + syncs);
            }
        }
    }

    private static WireMessage await(OpenMeshNode node, TestPeer peer, Class<?> type,
                                     Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        peer.readTimeoutMillis(50);
        while (System.nanoTime() < deadline) {
            try {
                WireMessage message = peer.receive();
                if (type.isInstance(message)) {
                    return message;
                }
            } catch (SocketTimeoutException e) {
                // retry
            }
        }
        throw new AssertionError("timed out waiting for " + type.getSimpleName());
    }
}
