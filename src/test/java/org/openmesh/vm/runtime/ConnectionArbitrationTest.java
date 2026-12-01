package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.TcpTransport;

/**
 * Two nodes that connect to each other at the same time must agree on one TCP session each. If
 * both sides keep a different socket, a large write can block forever while the peer reads the
 * other one.
 */
class ConnectionArbitrationTest {

    private static final int PAIRS = 20;

    @Test
    void twoNodesConvergeOnOneSessionInBothDirections() {
        for (int i = 0; i < PAIRS; i++) {
            int portA = TestSupport.freePort();
            int portB = TestSupport.freePort();
            try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                    .peer("b", "127.0.0.1", portB)
                    .build();
                 OpenMeshNode b = TestSupport.counterNode("b", portB)
                         .peer("a", "127.0.0.1", portA)
                         .build()) {
                a.start();
                b.start();
                int iteration = i;
                TestSupport.await(Duration.ofSeconds(5),
                        () -> a.isAlive("b") && b.isAlive("a"),
                        "both nodes to see each other in iteration " + iteration);

                List<TcpTransport.SessionInfo> sessionsA = a.transportSessions();
                List<TcpTransport.SessionInfo> sessionsB = b.transportSessions();
                assertEquals(1, sessionsA.size(), "a should hold one session in iteration " + i);
                assertEquals(1, sessionsB.size(), "b should hold one session in iteration " + i);
                TcpTransport.SessionInfo sessionA = sessionsA.get(0);
                TcpTransport.SessionInfo sessionB = sessionsB.get(0);
                assertEquals(sessionA.localPort(), sessionB.remotePort(),
                        "a and b must use the same socket in iteration " + i);
                assertEquals(sessionA.remotePort(), sessionB.localPort(),
                        "a and b must use the same socket in iteration " + i);
            }
        }
    }
}
