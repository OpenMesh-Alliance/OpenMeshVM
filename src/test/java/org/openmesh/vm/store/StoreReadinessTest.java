package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * Readiness gating and shard bootstrap. A cold shard (no {@code READY} replica) seeds on its first
 * write; a replica that newly enters a shard's replica set is {@code SYNCING} and does not serve
 * {@code LOCAL} reads until it fetches the shard from a ready donor; a replica that leaves the set
 * stops serving and keeps its data as a bootstrap donor; and a read never reports "not found" when
 * the real problem is that no ready replica is reachable.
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
    void enteringReplicaIsSyncingAndDoesNotServeLocalUntilItFetches() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            // Connect only a and b first; c is not part of the live set yet.
            cluster.hello("a", "b");
            cluster.hello("b", "a");
            cluster.heartbeat("a", "b");
            cluster.heartbeat("b", "a");

            Ring ring = new Ring(1024, 2);
            // Over {a,b,c} the shard ranks c > a > b, so b holds it now ({a,b}) but c replaces b
            // once c joins ({c,a}); b leaves the set and c enters it.
            String key = keyWhere(ring, reps -> reps.equals(List.of("c", "a")));
            byte[] plain = CollectionKeys.plain(bytes(key));
            int shard = ring.shard(plain);

            cluster.node("a").put(plain, bytes("v"));
            assertTrue(cluster.node("a").isShardReady(shard));
            assertTrue(cluster.node("b").isShardReady(shard));
            assertEquals(1, cluster.node("b").stats().keys(), "b holds the shard's data");

            // c joins with its path to the donor a blocked, so it stays SYNCING.
            cluster.down("c", "a");
            cluster.hello("c", "a");
            cluster.hello("c", "b");
            cluster.hello("a", "c");
            cluster.hello("b", "c");
            cluster.heartbeat("c", "a");
            cluster.heartbeat("c", "b");
            cluster.heartbeat("a", "c");
            cluster.heartbeat("b", "c");

            assertEquals(ShardReadiness.State.SYNCING, cluster.node("c").readinessState(shard),
                    "a replica newly entering the set is SYNCING");
            // SYNCING: c does not serve LOCALLY; it routes to a (unreachable) -> Unavailable, not
            // a silent "not found".
            assertThrows(StoreUnavailableException.class,
                    () -> cluster.node("c").get(plain, ReadMode.LOCAL));

            // b left the replica set: it stops serving but keeps its data as a donor.
            assertEquals(ShardReadiness.State.UNBOOTSTRAPPED,
                    cluster.node("b").readinessState(shard), "b stops serving the shard it left");
            assertEquals(1, cluster.node("b").stats().keys(), "b remains a donor and keeps its data");

            // Reconnect c's donor: the bootstrap completes and c serves locally.
            cluster.up("c", "a");
            cluster.reconnect("c", "a");
            assertEquals(ShardReadiness.State.READY, cluster.node("c").readinessState(shard),
                    "c becomes READY after fetching the shard");
            assertArrayEquals(bytes("v"), cluster.node("c").get(plain, ReadMode.LOCAL));
        }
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
}
