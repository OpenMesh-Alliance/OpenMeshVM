package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.WireMessage;

/**
 * Shard anti-entropy repairs what delta replication misses.
 *
 * <p>A dropped delta (or a short partition) leaves two replicas diverged; a single anti-entropy
 * exchange reconciles them. A delete is repaired as a tombstone — never resurrected — because the
 * digest covers the liveness stamp and the merge resolves it by HLC. A repair delivered to an
 * {@code UNBOOTSTRAPPED} shard marks it {@code READY} only after the state is merged, while a
 * {@code SYNCING} shard is left to finish its bootstrap. The periodic round converges without any
 * manual trigger, and a lost digest reply is retried once the exchange times out.</p>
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

            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.node("a").getCounter(key, ReadMode.LOCAL) == 3
                            && cluster.node("b").getCounter(key, ReadMode.LOCAL) == 3,
                    "the PN-counter converges to the sum through anti-entropy");
            assertEquals(3, cluster.node("a").getCounter(key, ReadMode.LOCAL));
            assertEquals(3, cluster.node("b").getCounter(key, ReadMode.LOCAL));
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

            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.node("b").get(key, ReadMode.LOCAL) == null,
                    "b converges to the tombstone, not the resurrected value");
            assertNull(cluster.node("b").get(key, ReadMode.LOCAL));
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

            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.node("b").isShardReady(shard),
                    "b becomes READY only after merging the repaired state");
            assertTrue(cluster.node("b").isShardReady(shard));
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

    @Test
    void scheduledAntiEntropyConvergesWithoutManualRun() {
        StoreOptions fast = StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .antiEntropyInterval(Duration.ofMillis(150))
                .build();
        try (StoreCluster cluster = new StoreCluster(fast, "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));

            // b misses a's write; the scheduled round (no manual hook) must repair it.
            cluster.block("a", "b");
            cluster.node("a").put(key, bytes("v"));
            cluster.unblock("a", "b");

            TestSupport.await(Duration.ofSeconds(5),
                    () -> Arrays.equals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL)),
                    "the scheduled anti-entropy round converges b without a manual run");
        }
    }

    @Test
    void lostDigestReplyIsRetriedAfterTimeout() throws Exception {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));

            // a holds data b lacks, so their digests differ.
            cluster.block("a", "b");
            cluster.node("a").put(key, bytes("v"));
            cluster.unblock("a", "b");
            // Drop b's reply so a's exchange never completes.
            cluster.block("b", "a");
            cluster.node("a").setAntiEntropyExchangeTimeoutMillis(1);

            cluster.node("a").runAntiEntropyRound();
            assertEquals(1, cluster.node("a").antiEntropyPendingCount(),
                    "the exchange stays pending while its reply is lost");

            // Let the timeout lapse, then run another round: expire() drops the stale exchange and
            // the round re-initiates with a fresh sync id.
            Thread.sleep(20);
            cluster.node("a").runAntiEntropyRound();

            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.frames(WireMessage.StoreShardDigest.class).stream()
                            .map(WireMessage.StoreShardDigest::syncId).distinct().count() >= 2,
                    "the lost digest reply is retried after the exchange timeout");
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
