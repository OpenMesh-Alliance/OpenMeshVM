package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Restart of a node. A restarted node starts empty (a new {@code storeEpoch}), resyncs the shards
 * it owns from a live replica, and serves the current values; data from its previous life is not
 * resurrected (a key deleted before the restart stays deleted).
 */
class StoreRestartTest {

    private static final Set<String> NODES = Set.of("a", "b", "c");

    private static StoreOptions options() {
        return StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void restartedNodeResyncsItsShardsAndServesCurrentValues() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring); // replicas [a, b] over {a, b, c}
            byte[] live = CollectionKeys.plain(bytes(keyInShard(ring, shard, "live-")));
            byte[] gone = CollectionKeys.plain(bytes(keyInShard(ring, shard, "gone-")));

            cluster.node("a").put(live, bytes("v"));
            cluster.node("a").put(gone, bytes("old"));
            cluster.node("a").delete(gone); // tombstone replicated to b before the restart
            assertArrayEquals(bytes("v"), cluster.node("b").get(live, ReadMode.LOCAL));
            assertNull(cluster.node("b").get(gone, ReadMode.LOCAL));

            // Restart b: a fresh store with a new epoch and an empty keyspace.
            long oldEpoch = cluster.epochOf("b");
            cluster.restart("b");
            assertNotEquals(oldEpoch, cluster.epochOf("b"), "a restart yields a new store epoch");

            // Reconnect: peers open fresh sessions (clearing the per-session hello flag so they
            // re-hello the fresh b), then b advertises its new epoch, which peers classify as a
            // restart. b bootstraps the shards it owns from a ready replica.
            cluster.reconnect("a", "b");
            cluster.reconnect("c", "b");
            cluster.helloActual("a", "b");
            cluster.helloActual("c", "b");

            // b resynced its shard from a ready replica and serves the current values.
            assertTrue(cluster.node("b").isShardReady(shard), "b resyncs the shard before serving");
            assertArrayEquals(bytes("v"), cluster.node("b").get(live, ReadMode.LOCAL),
                    "b serves the current live value after resync");
            assertNull(cluster.node("b").get(gone, ReadMode.LOCAL),
                    "the key deleted before the restart stays deleted (no old-epoch resurrection)");
        }
    }

    /** Finds a shard ranked a &gt; b &gt; c: over {@code NODES} its replicas are [a, b]. */
    private static int shardRankedAbc(Ring ring) {
        for (int s = 0; s < 1024; s++) {
            if (ring.replicas(s, NODES).equals(List.of("a", "b"))) {
                return s;
            }
        }
        throw new AssertionError("no shard ranked a > b > c");
    }

    /** Finds a plain key in {@code shard} whose prefix is {@code prefix}. */
    private static String keyInShard(Ring ring, int shard, String prefix) {
        for (int i = 0; i < 100_000; i++) {
            String key = prefix + i;
            if (ring.shard(CollectionKeys.plain(key.getBytes(StandardCharsets.UTF_8))) == shard) {
                return key;
            }
        }
        throw new AssertionError("no key found in shard " + shard + " with prefix " + prefix);
    }
}
