package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class StateCapacityConfigTest {

    @Test
    void aStateCapacityLargerThanTheWireFrameIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> TestSupport.counterNode("a", 0)
                        .stateCapacity(17 * 1024 * 1024)
                        .build());
    }

    @Test
    void stateAndMailboxBudgetsMustTogetherFitTheFrame() {
        assertThrows(IllegalArgumentException.class,
                () -> TestSupport.counterNode("a", 0)
                        .stateCapacity(9 * 1024 * 1024)
                        .build());
    }

    @Test
    void aPlacementCapacityMustBeASizeClass() {
        assertThrows(IllegalArgumentException.class,
                () -> new Placement(ActorId.of("bad-capacity"), "a", 1, true, "counter",
                        5_000, false));
    }

    @Test
    void aPerActorRequestIsRoundedToTheNextClass() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("capacity", TestActors.Capacity::new)
                .build()) {
            node.start();
            ActorId id = node.createActor("capacity-1", "capacity", false, 5_000);
            node.tell(id, new byte[0]);

            TestSupport.await(Duration.ofSeconds(5), () -> {
                byte[] state = node.queryState(id).state();
                return state.length >= Integer.BYTES
                        && ByteBuffer.wrap(state).getInt() == 16 * 1024;
            }, "capacity actor to record its 16 KiB block");
            assertEquals(16 * 1024, ByteBuffer.wrap(node.queryState(id).state()).getInt());
        }
    }
}
