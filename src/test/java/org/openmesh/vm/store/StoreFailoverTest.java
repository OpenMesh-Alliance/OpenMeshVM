package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * Failure of a replica holder. A write survives the death of one replica holder: the live set
 * shrinks, the shard's replica set recomputes (the dead node is replaced), survivors keep serving,
 * and both a pre-death and a post-death write converge.
 */
class StoreFailoverTest {

    private static final Set<String> NODES = Set.of("a", "b", "c", "d", "e");

    private static StoreOptions options() {
        return StoreOptions.builder()
                .replicaFactor(3)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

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
    void bothWritesSurviveReplicaHolderDeathAndReplicaSetRecomputes() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c", "d", "e")) {
            cluster.connect();
            Ring ring = new Ring(1024, 3);
            // A counter key whose shard has "b" as a replica holder; we kill b.
            String key = keyWhere(ring, reps -> reps.contains("b"));
            byte[] plain = CollectionKeys.plain(bytes(key));
            int shard = ring.shard(plain);

            // First write: counter +1, replicated to the shard's three replicas.
            cluster.node("a").incr(plain, 1);
            assertEquals(1, cluster.node("a").getCounter(plain, ReadMode.ONE));

            // Kill one replica holder.
            cluster.markDead("b");
            cluster.heartbeat("a", "b");
            cluster.heartbeat("c", "b");
            cluster.heartbeat("d", "b");
            cluster.heartbeat("e", "b");

            // Second write after the death: still accepted and applied.
            cluster.node("a").incr(plain, 2);

            // Read on another node: both increments survive (the PN-counter sums to 3).
            assertEquals(3, cluster.node("c").getCounter(plain, ReadMode.ONE),
                    "both writes survive the replica-holder death");

            // The replica set recomputed over the live nodes: it excludes the dead holder and keeps
            // R = 3 replicas, capped at the live count.
            List<String> recomputed = ring.replicas(shard, Set.of("a", "c", "d", "e"));
            assertEquals(3, recomputed.size(), "R stays 3 over four live nodes");
            assertFalse(recomputed.contains("b"), "the dead replica holder is replaced");
        }
    }
}
