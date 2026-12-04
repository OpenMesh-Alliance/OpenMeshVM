package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Fencing of a node that resumes after being declared dead. A node that missed a delete (it still
 * holds the live value) and was out long enough for the tombstone to be collected must be fenced
 * on resume: it discards the shards it owns, resyncs from a live replica, and cannot push the
 * stale value back.
 */
class StoreFenceTest {

    private static final Set<String> NODES = Set.of("a", "b", "c");

    private static StoreOptions options() {
        return StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .tombstoneGrace(Duration.ofMillis(100))
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void fencedPeerDiscardsItsShardsAndDoesNotResurrectTheCollectedTombstone() throws Exception {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring); // replicas [a, b] over {a, b, c}
            byte[] key = CollectionKeys.plain(bytes(keyInShard(ring, shard)));

            cluster.node("a").put(key, bytes("v"));
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL));

            // b misses a's delete: it still holds the live value.
            cluster.block("a", "b");
            cluster.node("a").delete(key);
            assertNull(cluster.node("a").get(key, ReadMode.LOCAL), "a has the tombstone");
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL),
                    "b still holds the stale live value");

            // b dies; c enters the shard and bootstraps the tombstone from a.
            cluster.markDead("b");
            cluster.heartbeat("a", "c");
            cluster.heartbeat("c", "a");
            assertTrue(cluster.node("c").isShardReady(shard), "c bootstraps the tombstone");

            // While b is out (not a current replica), collect the tombstone on a.
            cluster.node("a").forceConverged(shard);
            Thread.sleep(150); // past the 100ms tombstone grace
            cluster.node("a").gcOnce(shard);
            assertFalse(cluster.node("a").hasEntry(key), "the tombstone is collected while b is out");

            // Resume b without restarting (same process, same epoch): peers fence it.
            long epoch = cluster.epochOf("b");
            cluster.unblock("a", "b");
            cluster.markAlive("b");
            cluster.helloActual("a", "b");

            assertEquals(epoch, cluster.epochOf("b"), "b was not restarted (same epoch)");
            assertTrue(cluster.node("b").isShardReady(shard), "the fenced peer resyncs and is ready");
            assertNull(cluster.node("b").get(key, ReadMode.ONE),
                    "the fenced peer discards its stale value and the deleted key stays gone");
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

    /** Finds a plain key in {@code shard}. */
    private static String keyInShard(Ring ring, int shard) {
        for (int i = 0; i < 100_000; i++) {
            String key = "k-" + i;
            if (ring.shard(CollectionKeys.plain(key.getBytes(StandardCharsets.UTF_8))) == shard) {
                return key;
            }
        }
        throw new AssertionError("no key found in shard " + shard);
    }
}
