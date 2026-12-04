package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class StateCapacityMigrationTest {

    @Test
    void aMoveTargetKeepsTheCapacityClass() {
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

            ActorId session = a.createActor("session-2", "capacity", false, 65_536);
            a.move(session, "b");

            assertEquals(65_536, b.placement(session).orElseThrow().stateCapacity());
            b.tell(session, new byte[0]);
            TestSupport.await(Duration.ofSeconds(5), () -> {
                byte[] state = b.queryState(session).state();
                return state.length >= Integer.BYTES
                        && ByteBuffer.wrap(state).getInt() == 65_536;
            }, "moved actor to allocate the 64 KiB class");
        }
    }
}
