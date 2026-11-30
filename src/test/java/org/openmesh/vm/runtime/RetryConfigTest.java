package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetryConfigTest {

    @Test
    void defaultsMatchTheSpec() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0).build()) {
            assertEquals(Duration.ofMillis(200), node.retryInterval());
            assertEquals(Duration.ofSeconds(5), node.callTimeout());
        }
    }

    @Test
    void overridesAreHonoured() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .retryInterval(Duration.ofMillis(50))
                .callTimeout(Duration.ofSeconds(2))
                .build()) {
            assertEquals(Duration.ofMillis(50), node.retryInterval());
            assertEquals(Duration.ofSeconds(2), node.callTimeout());
        }
    }
}
