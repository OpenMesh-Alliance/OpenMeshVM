package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class RejoinTest {

    @Test
    void aCrashedPeerIsReAdmittedAndGetsTheDirectory() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
        OpenMeshNode firstB = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA).build();
        try {
            a.start();
            firstB.start();
            TestSupport.awaitContact(a, "b");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE);
            a.flush(actor);

            firstB.crash();
            TestSupport.await(TestSupport.WAIT, () -> !a.isAlive("b"),
                    "a to declare the crashed peer dead");
            assertEquals(1, a.health().deadPeers());

            try (OpenMeshNode secondB = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA).build()) {
                secondB.start();
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"),
                        "a to re-admit the restarted peer");
                TestSupport.await(TestSupport.WAIT,
                        () -> secondB.placement(actor).isPresent(),
                        "directory bootstrap for the restarted peer");
                assertEquals("a", secondB.placement(actor).orElseThrow().nodeId());
            }
        } finally {
            a.close();
            firstB.close();
        }
    }

    @Test
    void aLeaveBeforeTheFirstHeartbeatCanBeOverriddenByANewerIncarnation() throws Exception {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort()).build()) {
            a.start();
            try (TestPeer peer = TestPeer.connect("b", a.port())) {
                peer.send(new WireMessage.Leave("b"));
            }
            TestSupport.await(Duration.ofSeconds(5), () -> !a.isAlive("b"),
                    "LEAVE to mark the peer dead");
            assertEquals(1, a.health().deadPeers());

            try (TestPeer peer = TestPeer.connect("b", a.port())) {
                peer.send(new WireMessage.Heartbeat("b", System.currentTimeMillis()));
            }
            TestSupport.await(Duration.ofSeconds(5), () -> a.isAlive("b"),
                    "a newer incarnation to re-admit the peer");
            assertEquals(0, a.health().deadPeers());
        }
    }
}
