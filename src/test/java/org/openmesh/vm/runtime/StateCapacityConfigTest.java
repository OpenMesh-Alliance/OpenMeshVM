package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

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
}
