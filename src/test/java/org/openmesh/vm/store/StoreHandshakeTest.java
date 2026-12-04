package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;

/**
 * The store handshake: {@code STORE_HELLO} is exchanged once per session, a peer without the
 * store or with a mismatched topology is excluded from the ring, and nodes that agree on the
 * topology converge on the same replica count.
 */
class StoreHandshakeTest {

    private static StoreOptions options(int replicaFactor, int shardCount) {
        return StoreOptions.builder()
                .replicaFactor(replicaFactor)
                .shardCount(shardCount)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static StoreOptions options() {
        return options(3, 1024);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void twoStoreNodesExchangeHelloAndBothServe() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = OpenMeshNode.builder("a", portA)
                .peer("b", "127.0.0.1", portB)
                .store(options())
                .build();
             OpenMeshNode b = OpenMeshNode.builder("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .store(options())
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT,
                    () -> a.isAlive("b") && b.isAlive("a"), "peers to connect");

            // Replica factor 3 caps at the two live store nodes: both nodes see each other.
            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().store().replicas() == 2, "a to see both store nodes");
            TestSupport.await(TestSupport.WAIT,
                    () -> b.health().store().replicas() == 2, "b to see both store nodes");

            a.store().put("k", bytes("v"));
            assertEquals("v", new String(a.store().get("k"), StandardCharsets.UTF_8));
            b.store().incr("c", 1);
            assertEquals(1, b.store().getCounter("c"));
        }
    }

    @Test
    void aNodeWithoutAStoreIsExcludedFromTheRing() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = OpenMeshNode.builder("a", portA)
                .peer("b", "127.0.0.1", portB)
                .store(options())
                .build();
             OpenMeshNode b = OpenMeshNode.builder("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT,
                    () -> a.isAlive("b") && b.isAlive("a"), "peers to connect");

            // b is alive on the transport but never hellos, so a serves a ring of one.
            assertEquals(1, a.health().store().replicas());
            assertThrows(IllegalStateException.class, b::store);
        }
    }

    @Test
    void aMismatchedReplicaFactorIsExcludedAndLogged() {
        assertMismatchExcluded(options(3, 1024), options(5, 1024));
    }

    @Test
    void aMismatchedShardCountIsExcludedAndLogged() {
        assertMismatchExcluded(options(3, 1024), options(3, 2048));
    }

    private void assertMismatchExcluded(StoreOptions optionsA, StoreOptions optionsB) {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        Logger storeLogger = Logger.getLogger(Store.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = storeLogger.getLevel();
        storeLogger.setLevel(Level.ALL);
        storeLogger.addHandler(handler);
        try (OpenMeshNode a = OpenMeshNode.builder("a", portA)
                .peer("b", "127.0.0.1", portB)
                .store(optionsA)
                .build();
             OpenMeshNode b = OpenMeshNode.builder("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .store(optionsB)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT,
                    () -> a.isAlive("b") && b.isAlive("a"), "peers to connect");

            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().store().replicas() == 1, "a to exclude the mismatched peer");
            assertEquals(1, a.health().store().replicas());
            assertEquals(1, b.health().store().replicas());

            TestSupport.await(TestSupport.WAIT,
                    () -> handler.records.stream().anyMatch(record ->
                            record.getLevel() == Level.SEVERE
                                    && record.getMessage().contains("topology mismatch")),
                    "a topology mismatch to be logged at ERROR");
        } finally {
            storeLogger.removeHandler(handler);
            storeLogger.setLevel(previous);
        }
    }

    @Test
    void theRingAgreesForTheSameLiveSet() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        try (OpenMeshNode a = OpenMeshNode.builder("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("c", "127.0.0.1", portC)
                .store(options())
                .build();
             OpenMeshNode b = OpenMeshNode.builder("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .peer("c", "127.0.0.1", portC)
                     .store(options())
                     .build();
             OpenMeshNode c = OpenMeshNode.builder("c", portC)
                     .peer("a", "127.0.0.1", portA)
                     .peer("b", "127.0.0.1", portB)
                     .store(options())
                     .build()) {
            a.start();
            b.start();
            c.start();
            TestSupport.await(TestSupport.WAIT,
                    () -> a.isAlive("b") && a.isAlive("c")
                            && b.isAlive("a") && b.isAlive("c")
                            && c.isAlive("a") && c.isAlive("b"),
                    "all three nodes to connect");

            // Replica factor 3 over a three-node live set: every node agrees on the count.
            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().store().replicas() == 3
                            && b.health().store().replicas() == 3
                            && c.health().store().replicas() == 3,
                    "all three nodes to agree on the ring");
        }
    }
}
