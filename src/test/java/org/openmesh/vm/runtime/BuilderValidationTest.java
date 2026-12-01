package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.demo.CounterActor;

class BuilderValidationTest {

    @Test
    void peerConfigurationFailsFast() {
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).peer("a", "127.0.0.1", 7000));
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).peer("", "127.0.0.1", 7000));
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).peer("b", "", 7000));
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).peer("b", "127.0.0.1", 0));
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0)
                        .peer("b", "127.0.0.1", 7000)
                        .peer("b", "127.0.0.2", 7001));
    }

    @Test
    void actorTypeConfigurationFailsFast() {
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).actorType("", CounterActor::new));
        assertThrows(IllegalArgumentException.class,
                () -> OpenMeshNode.builder("a", 0).actorType("counter", null));
    }

    @Test
    void runtimeActorTypeRegistrationValidatesLikeTheBuilder() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0).build()) {
            assertThrows(IllegalArgumentException.class,
                    () -> node.registerActorType("", CounterActor::new));
            assertThrows(IllegalArgumentException.class,
                    () -> node.registerActorType("x".repeat(129), CounterActor::new));
            assertThrows(IllegalArgumentException.class,
                    () -> node.registerActorType("counter", null));
        }
    }
}
