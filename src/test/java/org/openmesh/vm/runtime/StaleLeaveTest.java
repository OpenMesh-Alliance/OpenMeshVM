package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.WireMessage;

/**
 * A delayed LEAVE from a stopped incarnation must not permanently tombstone the restarted one,
 * while a LEAVE from the current incarnation still keeps the peer dead.
 */
class StaleLeaveTest {

    @Test
    void aDelayedLeaveDoesNotExcludeTheRestartedPeer() throws Exception {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .failureTimeout(Duration.ofSeconds(5))
                .build()) {
            a.start();
            try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                evil.send(new WireMessage.Heartbeat("evil", 100));
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("evil"),
                        "the peer to be alive");
                evil.send(new WireMessage.Heartbeat("evil", 200));
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("evil"),
                        "the restart to stay alive");

                // Delayed LEAVE from the old (100) incarnation.
                evil.send(new WireMessage.Leave("evil", 100));
                TestSupport.await(TestSupport.WAIT, () -> !a.isAlive("evil"),
                        "the stale leave to mark the peer dead for now");
                evil.send(new WireMessage.Heartbeat("evil", 200));
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("evil"),
                        "the live incarnation to rejoin");

                // A LEAVE from the current incarnation is a real stop.
                evil.send(new WireMessage.Leave("evil", 200));
                TestSupport.await(TestSupport.WAIT, () -> !a.isAlive("evil"),
                        "the current leave to mark the peer dead");
                evil.send(new WireMessage.Heartbeat("evil", 200));
                Thread.sleep(300);
                assertFalse(a.isAlive("evil"),
                        "a heartbeat from the left incarnation must not resurrect the peer");
            }
        }
    }
}
