package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;

/**
 * Wiring tests for the store as a component of {@link OpenMeshNode}: the opt-in accessor, the
 * health snapshot, and the node-owned lifecycle (start and close).
 */
class StoreWiringTest {

    private static StoreOptions storeOptions() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void disabledStoreThrowsAndReportsNullHealth() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0).build()) {
            node.start();

            IllegalStateException thrown = assertThrows(IllegalStateException.class, node::store);
            assertEquals("store is not enabled", thrown.getMessage());
            assertNull(node.health().store(), "disabled store reports null store stats");
        }
    }

    @Test
    void enabledNodeStartsClosesAndReportsStore() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .store(storeOptions())
                .build()) {
            node.start();

            ClusterStore store = node.store();
            assertNotNull(store, "enabled node serves a store");
            assertNotNull(node.health().store(), "enabled node reports store stats");

            store.put("k", bytes("v"));
            assertEquals("v", new String(store.get("k"), StandardCharsets.UTF_8));
        }
    }

    @Test
    void storeIsClosedByTheNodeShutdown() {
        OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .store(storeOptions())
                .build();
        node.start();
        node.store().put("k", bytes("v"));
        node.close();

        assertTrue(node.health().closed(), "node reports closed after close()");
        // The node closes the store before tearing down the transport; after close the local
        // backend is shut and further writes fail rather than leak off-heap state.
        assertThrows(StoreException.class, () -> node.store().put("k2", bytes("v")));
    }
}
