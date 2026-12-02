package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Shard anti-entropy repairs what delta replication misses.
 *
 * <p>A dropped delta (or a short partition) leaves two replicas diverged; a single anti-entropy
 * exchange reconciles them. A delete is repaired as a tombstone — never resurrected — because the
 * digest covers the liveness stamp and the merge resolves it by HLC. A repair delivered to an
 * {@code UNBOOTSTRAPPED} shard marks it {@code READY} only after the state is merged, while a
 * {@code SYNCING} shard is left to finish its bootstrap.</p>
 */
class StoreAntiEntropyTest {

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
    void droppedDeltasConvergeThroughAntiEntropy() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));

            // Partition: neither replica sees the other's delta, so they diverge on one counter.
            cluster.block("a", "b");
            cluster.block("b", "a");
            cluster.node("a").incr(key, 1);
            cluster.node("b").incr(key, 2);
            assertEquals(1, cluster.node("a").getCounter(key, ReadMode.LOCAL));
            assertEquals(2, cluster.node("b").getCounter(key, ReadMode.LOCAL));

            cluster.unblock("a", "b");
            cluster.unblock("b", "a");

            cluster.node("a").runAntiEntropyOnce("b");

            assertEquals(3, cluster.node("a").getCounter(key, ReadMode.LOCAL),
                    "the PN-counter sums the two origins on a");
            assertEquals(3, cluster.node("b").getCounter(key, ReadMode.LOCAL),
                    "the PN-counter sums the two origins on b");
        }
    }

    @Test
    void deletedKeyIsRepairedAsTombstoneNotResurrected() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));

            cluster.node("a").put(key, bytes("v"));
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL));

            // b misses a's delete: a holds a tombstone, b still holds the live value.
            cluster.block("a", "b");
            cluster.node("a").delete(key);
            assertNull(cluster.node("a").get(key, ReadMode.LOCAL), "a has tombstoned the key");
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL));
            cluster.unblock("a", "b");

            cluster.node("a").runAntiEntropyOnce("b");

            assertNull(cluster.node("b").get(key, ReadMode.LOCAL),
                    "b converges to the tombstone, not the resurrected value");
            assertNull(cluster.node("a").get(key, ReadMode.LOCAL));
        }
    }

    @Test
    void unbootstrappedShardBecomesReadyAfterRepair() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            cluster.block("a", "b");
            cluster.node("a").put(key, bytes("v")); // a seeds; b never receives the write
            assertTrue(cluster.node("a").isShardReady(shard));
            assertFalse(cluster.node("b").isShardReady(shard), "b is still UNBOOTSTRAPPED");
            cluster.unblock("a", "b");

            cluster.node("a").runAntiEntropyOnce("b");

            assertTrue(cluster.node("b").isShardReady(shard),
                    "b becomes READY only after merging the repaired state");
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL));
        }
    }

    @Test
    void syncingShardIsNotMarkedReadyByRepair() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring);
            byte[] key = CollectionKeys.plain(bytes(keyInShard(ring, shard)));

            cluster.node("a").put(key, bytes("v"));
            // b dies: c enters the shard but its path to the donor is blocked, so it is SYNCING.
            cluster.down("c", "a");
            cluster.markDead("b");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("a", "c");
            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard));

            // A full-state repair arrives while c is still bootstrapping.
            KeyspaceBackend scratch = new KeyspaceBackend("a", 1L, options(), System::currentTimeMillis);
            scratch.put(key, bytes("v2"));
            WireMessage.StoreState snapshot = scratch.snapshot(key);
            cluster.node("c").onMessage("a", new WireMessage.StoreState(42L, snapshot.key(),
                    snapshot.type(), snapshot.typeHlc(), snapshot.state(), snapshot.versions(),
                    snapshot.deadline()));

            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard),
                    "a SYNCING shard is not marked READY before its bootstrap completes");
        }
    }

    /** Finds a shard ranked a &gt; b &gt; c over {@code NODES}. */
    private static int shardRankedAbc(Ring ring) {
        for (int s = 0; s < 1024; s++) {
            if (ring.replicas(s, NODES).equals(List.of("a", "b"))) {
                return s;
            }
        }
        throw new AssertionError("no shard ranked a > b > c");
    }

    /** Finds a plain key whose shard is {@code shard}. */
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
