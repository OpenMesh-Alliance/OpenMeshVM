package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class FactoryLeakTest {

    @Test
    void aThrowingFactoryDoesNotLeakAnOffHeapBlock() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("bad", () -> {
                    throw new IllegalStateException("factory boom");
                })
                .build()) {
            node.start();
            for (int i = 0; i < 20; i++) {
                int index = i;
                assertThrows(IllegalStateException.class,
                        () -> node.createActor("bad-" + index, "bad", false));
            }
            assertEquals(0, node.health().allocatedBlocks());
        }
    }
}
