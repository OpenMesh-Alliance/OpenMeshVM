package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.store.StoreStats;

class HealthWireTest {

    @Test
    void roundTripsEveryField() {
        NodeHealth health = new NodeHealth("node-a", true, false,
                1, 2, 3, 4, 5, 6, List.of("p1", "p2"), 7L,
                8, 9L, 10, 11, 12, 13, 14L, 15, 16, 17, 18,
                19L, 20L, 21L, 22L, 23L, 24, 25L, 26, 27,
                28L, 29L, 30L, 31,
                new StoreStats(32L, 33L, 34, 35, 36, 37, 38L, 39L, 40L, 41L, 42L, 43L,
                        44L, 45L, 46L, 47L, 48));

        assertEquals(health, HealthWire.fromWire(HealthWire.toWire(health)));
    }

    @Test
    void nullStoreStaysNull() {
        NodeHealth health = new NodeHealth("node-a", false, true,
                0, 0, 0, 0, 0, 0, List.of(), 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, null);

        assertNull(HealthWire.fromWire(HealthWire.toWire(health)).store());
    }
}
