package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class GracefulLeaveTest {

    @Test
    void aGracefulCloseIsVisibleBeforeTheFailureTimeout() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA).build();
        try {
            a.start();
            b.start();
            TestSupport.await(Duration.ofSeconds(5), () -> b.isAlive("a"),
                    "initial heartbeat");

            a.close();

            TestSupport.await(Duration.ofMillis(700), () -> !b.isAlive("a"),
                    "LEAVE to mark a dead before the failure timeout");
        } finally {
            a.close();
            b.close();
        }
    }
}
