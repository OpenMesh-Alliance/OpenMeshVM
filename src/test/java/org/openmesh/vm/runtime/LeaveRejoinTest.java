package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.WireMessage;

class LeaveRejoinTest {

    @Test
    void aPeerThatLeftBeforeItsFirstHeartbeatCanRejoin() throws Exception {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .build()) {
            a.start();
            try (TestPeer b = TestPeer.connect("b", a.port())) {
                b.send(new WireMessage.Leave("b", 0));
                TestSupport.await(TestSupport.WAIT, () -> !a.isAlive("b"), "LEAVE to mark b dead");
                b.send(new WireMessage.Heartbeat("b", 1));
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"),
                        "a restarted peer to rejoin");
                assertTrue(a.isAlive("b"));
            }
        }
    }
}
