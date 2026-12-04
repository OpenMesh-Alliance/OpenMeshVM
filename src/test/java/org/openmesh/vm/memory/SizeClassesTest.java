package org.openmesh.vm.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SizeClassesTest {

    @Test
    void roundsARequestUpToTheNextClass() {
        assertEquals(1024, SizeClasses.capacityFor(64));
        assertEquals(1024, SizeClasses.capacityFor(1024));
        assertEquals(4096, SizeClasses.capacityFor(1025));
        assertEquals(16 * 1024, SizeClasses.capacityFor(5_000));
        assertEquals(4 * 1024 * 1024, SizeClasses.capacityFor(4 * 1024 * 1024));
    }

    @Test
    void rejectsRequestsOutsideTheSupportedRange() {
        assertThrows(IllegalArgumentException.class, () -> SizeClasses.capacityFor(63));
        assertThrows(IllegalArgumentException.class,
                () -> SizeClasses.capacityFor(4 * 1024 * 1024 + 1));
    }
}
