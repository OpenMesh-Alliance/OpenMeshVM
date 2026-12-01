package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A session storm must not turn every handshake into a full directory transfer. The periodic
 * anti-entropy path is version-gated; the reconnect path is limited to one snapshot per second
 * while keeping a skipped resync pending.
 */
class DirectoryResyncRateTest {

    @Test
    void rapidReconnectsSendAtMostOneFullSnapshot() throws Exception {
        int probePort = TestSupport.freePort();
        int actors = 60;
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", probePort)
                .directorySyncInterval(Duration.ofHours(1))
                .failureTimeout(Duration.ofSeconds(30))
                .build()) {
            node.start();
            for (int i = 0; i < actors; i++) {
                node.createActor("c-" + i, CounterActor.TYPE, false);
            }

            try (TestPeer first = TestPeer.connect("probe", node.port())) {
                first.send(new WireMessage.Heartbeat("probe", 1));
                drain(first, Duration.ofSeconds(5));
            }
            long baseline = node.directorySnapshots();

            for (int i = 0; i < 3; i++) {
                try (TestPeer again = TestPeer.connect("probe", node.port())) {
                    again.send(new WireMessage.Heartbeat("probe", 1));
                    Thread.sleep(100);
                }
            }
            Thread.sleep(200);
            long extra = node.directorySnapshots() - baseline;
            assertTrue(extra <= 1,
                    "rapid reconnects must not each resend the directory: " + extra
                            + " snapshots for " + actors + " entries");
        }
    }

    private static void drain(TestPeer peer, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        peer.readTimeoutMillis(100);
        while (System.nanoTime() < deadline) {
            try {
                peer.receive();
            } catch (SocketTimeoutException e) {
                return;
            }
        }
    }
}
