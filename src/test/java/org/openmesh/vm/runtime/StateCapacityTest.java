package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class StateCapacityTest {

    @Test
    void aReplicaKeepsTheOwnersCapacityClass() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("capacity", TestActors.Capacity::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("capacity", TestActors.Capacity::new)
                .build()) {
            a.start();
            b.start();

            ActorId session = a.createActor("session-1", "capacity", true, 65_536);
            TestSupport.await(Duration.ofSeconds(10), () -> b.replicaData(session).isPresent(),
                    "replica of session-1 on b");

            assertEquals(65_536, b.replicaData(session).orElseThrow().stateCapacity());
            assertEquals(65_536, b.placement(session).orElseThrow().stateCapacity());
        }
    }
}
