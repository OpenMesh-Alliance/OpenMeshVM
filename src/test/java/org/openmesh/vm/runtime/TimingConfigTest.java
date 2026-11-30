package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class TimingConfigTest {

    @Test
    void rejectsInvalidDurationsBeforeAnythingIsBound() {
        var builder = OpenMeshNode.builder("a", 0);
        assertThrows(IllegalArgumentException.class, () -> builder.heartbeatInterval(null));
        assertThrows(IllegalArgumentException.class,
                () -> builder.heartbeatInterval(Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> builder.failureTimeout(Duration.ofMillis(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> builder.replicationInterval(Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> builder.callTimeout(Duration.ZERO));

        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0)
                        .heartbeatInterval(Duration.ofSeconds(2))
                        .failureTimeout(Duration.ofSeconds(1))
                        .build());
    }

    @Test
    void aValidConfigurationStillStarts() {
        assertDoesNotThrow(() -> {
            try (OpenMeshNode node = OpenMeshNode.builder("a", TestSupport.freePort())
                    .heartbeatInterval(Duration.ofMillis(100))
                    .failureTimeout(Duration.ofMillis(800))
                    .build()) {
                node.start();
            }
        });
    }
}
