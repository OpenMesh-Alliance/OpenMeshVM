package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class StartupLivenessTest {

    @Test
    void anUncontactedPeerIsNotAliveOrAReplica() {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .build()) {
            a.start();
            assertFalse(a.isAlive("b"), "no heartbeat has been received");
            assertEquals(0, a.health().alivePeers());

            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            assertEquals(1, a.health().unreplicatedDurableActors());
            assertThrows(IllegalStateException.class,
                    () -> a.flush(actor, Duration.ofMillis(200)),
                    "a durable actor without a replica must not report a successful flush");
        }
    }
}
