package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Readiness gating and shard bootstrap. A cold shard (no {@code READY} replica) seeds on its first
 * write; a replica that newly enters a shard's replica set (a live-set change) is {@code SYNCING}
 * and does not serve {@code LOCAL} reads until it fetches the shard from a ready donor; a replica
 * that leaves the set stops serving and keeps its data as a bootstrap donor; and a read never
 * reports "not found" when the real problem is that no ready replica is reachable.
 */
class StoreReadinessTest {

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

    /** Finds a plain key whose replica set over {@code NODES} satisfies {@code predicate}. */
    private static String keyWhere(Ring ring, Predicate<List<String>> predicate) {
        for (int i = 0; i < 100_000; i++) {
            String key = "k-" + i;
            byte[] plain = CollectionKeys.plain(key.getBytes(StandardCharsets.UTF_8));
            if (predicate.test(ring.replicas(ring.shard(plain), NODES))) {
                return key;
            }
        }
        throw new AssertionError("no key found with the requested replica set");
    }

    /** Finds a shard ranked a &gt; b &gt; c: over {a,b,c} its replicas are [a,b], so b's death makes c enter. */
    private static int shardRankedAbc(Ring ring) {
        for (int s = 0; s < 1024; s++) {
            if (ring.replicas(s, NODES).equals(List.of("a", "b"))) {
                return s;
            }
        }
        throw new AssertionError("no shard ranked a > b > c");
    }

    @Test
    void coldShardSeedsOnFirstWriteAndBecomesReady() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            // A freshly connected cluster is cold: neither replica has bootstrapped or seeded.
            assertFalse(cluster.node("a").isShardReady(shard), "a is cold before the first write");
            assertFalse(cluster.node("b").isShardReady(shard), "b is cold before the first write");

            cluster.node("a").put(key, bytes("v"));

            // The first write seeds the accepting replica and replicates to the other.
            assertTrue(cluster.node("a").isShardReady(shard), "a seeds the shard on the first write");
            assertTrue(cluster.node("b").isShardReady(shard), "b applies the replicated state");
            assertArrayEquals(bytes("v"), cluster.node("a").get(key, ReadMode.LOCAL));
        }
    }

    @Test
    void survivorStaysReadyWhenPeerDiesAndReturns() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            // a holds the value; b never receives it (a -> b unreachable), so b is cold.
            cluster.down("a", "b");
            cluster.node("a").put(key, bytes("v"));
            assertTrue(cluster.node("a").isShardReady(shard));
            assertFalse(cluster.node("b").isShardReady(shard));
            cluster.up("a", "b");

            // b dies: a is briefly alone, which resets its entering bookkeeping.
            cluster.markDead("b");
            cluster.heartbeat("a", "b");

            // b returns cold (restarted, so it would NAK a bootstrap): a re-enters the shard but
            // must stay READY rather than being dropped to UNBOOTSTRAPPED by a re-bootstrap.
            cluster.markAlive("b");
            cluster.hello("a", "b", 2L);
            cluster.heartbeat("a", "b");

            assertTrue(cluster.node("a").isShardReady(shard),
                    "the survivor stays READY when the cold peer returns");
            assertArrayEquals(bytes("v"), cluster.node("a").get(key, ReadMode.ONE),
                    "the survivor still serves the value without a new write");
        }
    }

    @Test
    void enteringReplicaIsSyncingAndDoesNotServeLocalUntilItFetches() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring);
            byte[] plain = CollectionKeys.plain(bytes(keyInShard(ring, shard)));

            cluster.node("a").put(plain, bytes("v"));
            assertTrue(cluster.node("a").isShardReady(shard));
            assertTrue(cluster.node("b").isShardReady(shard));
            assertEquals(1, cluster.node("b").stats().keys(), "b holds the shard's data");

            // b dies: c enters the shard. Block c's path to the donor a so c stays SYNCING.
            cluster.down("c", "a");
            cluster.markDead("b");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("a", "c");

            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard),
                    "a replica newly entering the set is SYNCING");
            // SYNCING: c does not serve LOCALLY; it routes to a (unreachable) -> Unavailable, not
            // a silent "not found".
            assertThrows(StoreUnavailableException.class,
                    () -> cluster.node("c").get(plain, ReadMode.LOCAL));

            // b left the replica set: it keeps its data and stays READY as a bootstrap donor.
            assertTrue(cluster.node("b").isShardReady(shard), "b stays READY as a donor");
            assertEquals(1, cluster.node("b").stats().keys(), "b remains a donor and keeps its data");

            // Reconnect c's donor: the bootstrap completes and c serves locally.
            cluster.up("c", "a");
            cluster.reconnect("c", "a");
            assertEquals(ShardReadiness.State.READY, cluster.node("c").readinessState(shard),
                    "c becomes READY after fetching the shard");
            assertArrayEquals(bytes("v"), cluster.node("c").get(plain, ReadMode.LOCAL));
        }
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

    @Test
    void readRoutesToReadyReplicaAndUnavailableIsNotNotFound() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            // A key a is not a replica of: a routes its read to the ready replica set {b,c}.
            String key = keyWhere(ring, reps -> !reps.contains("a"));
            byte[] plain = CollectionKeys.plain(bytes(key));
            cluster.node("b").put(plain, bytes("v"));

            assertArrayEquals(bytes("v"), cluster.node("a").get(plain, ReadMode.ONE),
                    "a non-replica routes the read to a ready replica");

            // With every ready replica unreachable, the read throws Unavailable — never "not found".
            cluster.down("a", "b");
            cluster.down("a", "c");
            assertThrows(StoreUnavailableException.class,
                    () -> cluster.node("a").get(plain, ReadMode.ONE));
        }
    }

    @Test
    void syncingReplicaDoesNotServeAfterAForwardedWrite() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring);
            byte[] plain = CollectionKeys.plain(bytes(keyInShard(ring, shard)));
            cluster.node("a").put(plain, bytes("v1"));

            // b dies: c enters the shard, with its path to the donor blocked, so it is SYNCING.
            cluster.down("c", "a");
            cluster.markDead("b");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("a", "c");
            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard));

            // A forwarded raw write to the SYNCING replica is refused, not applied: it must not
            // become READY and must not serve the shard's data.
            cluster.node("c").onMessage("b", new WireMessage.StoreOp(
                    new WireMessage.StoreOpId("b", 1L, 1L), plain, StoreOpcode.PUT, bytes("v2")));
            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard),
                    "a SYNCING replica refuses a forwarded write and stays SYNCING");
            assertThrows(StoreUnavailableException.class,
                    () -> cluster.node("c").get(plain, ReadMode.LOCAL));
        }
    }

    @Test
    void batchReadSkipsNonReadyFirstReplica() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            // K's replicas over {a,b,c} are [b,c]: b is the first replica, c the second.
            String key = keyWhere(ring, reps -> reps.equals(List.of("b", "c")));
            byte[] plain = CollectionKeys.plain(bytes(key));
            int shard = ring.shard(plain);

            // Isolate b so the first write seeds only c; b stays cold (not ready).
            cluster.down("a", "b");
            cluster.down("c", "b");
            cluster.node("a").put(plain, bytes("v")); // a forwards to c (b unreachable); c seeds
            cluster.up("a", "b");
            cluster.up("c", "b");

            assertFalse(cluster.node("b").isShardReady(shard), "b is still not ready");
            assertTrue(cluster.node("c").isShardReady(shard), "c is ready");

            // a's batch read routes to b first, gets NOT_READY, and falls through to c.
            List<byte[]> results = cluster.node("a").getAll(List.of(plain), ReadMode.ONE);
            assertEquals(1, results.size());
            assertArrayEquals(bytes("v"), results.get(0),
                    "the batch read falls through to the ready replica");
        }
    }

    @Test
    void leavingNodeDonatesHeldShard() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.hello("a", "b");
            cluster.hello("b", "a");
            cluster.heartbeat("a", "b");
            cluster.heartbeat("b", "a");

            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, reps -> reps.equals(List.of("c", "a")));
            byte[] plain = CollectionKeys.plain(bytes(key));
            int shard = ring.shard(plain);
            cluster.node("a").put(plain, bytes("v"));
            assertTrue(cluster.node("b").isShardReady(shard));

            // c joins; over {a,b,c} the shard ranks c > a > b, so b leaves the set.
            cluster.hello("c", "a");
            cluster.hello("c", "b");
            cluster.hello("a", "c");
            cluster.hello("b", "c");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("c", "b");
            cluster.heartbeat("a", "c");
            cluster.heartbeat("b", "c");

            assertTrue(cluster.node("b").isShardReady(shard), "b keeps its held shard as a donor");

            // A bootstrap request to the departed b is served (streams ENTRIES), not refused.
            cluster.node("b").onMessage("c",
                    new WireMessage.StoreRangeSync(1_000_000L, 1, shard, 1, 1, List.of()));
            assertTrue(cluster.frames(WireMessage.StoreRangeSync.class).stream()
                            .anyMatch(s -> s.syncId() == 1_000_000L && s.phase() == 2),
                    "b donates its held shard");
            assertTrue(cluster.frames(WireMessage.StoreRangeSyncAck.class).stream()
                            .noneMatch(a -> a.syncId() == 1_000_000L),
                    "b does not refuse the bootstrap");
        }
    }

    @Test
    void bootstrapSnapshotStreamsEveryKeyAcrossPages() {
        StoreOptions smallPages = StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .maxBatchKeys(2)
                .build();
        try (StoreCluster cluster = new StoreCluster(smallPages, "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            int shard = shardRankedAbc(ring);

            // Five keys in that shard, all written on a (a and b hold them).
            List<byte[]> keys = new ArrayList<>();
            for (int i = 0; i < 100_000 && keys.size() < 5; i++) {
                byte[] plain = CollectionKeys.plain(("p-" + i).getBytes(StandardCharsets.UTF_8));
                if (ring.shard(plain) == shard) {
                    keys.add(plain);
                }
            }
            assertEquals(5, keys.size());
            for (byte[] k : keys) {
                cluster.node("a").put(k, bytes("v"));
            }
            assertTrue(cluster.node("a").isShardReady(shard));

            // b dies: c enters the shard and fetches it across pages (maxBatchKeys = 2).
            cluster.markDead("b");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("a", "c");

            assertEquals(ShardReadiness.State.READY, cluster.node("c").readinessState(shard),
                    "c fetches the shard from the ready donor");
            for (byte[] k : keys) {
                assertArrayEquals(bytes("v"), cluster.node("c").get(k, ReadMode.LOCAL),
                        "every key of the snapshot reaches c across the pages");
            }
        }
    }
}
