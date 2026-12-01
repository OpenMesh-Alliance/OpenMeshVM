package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RingTest {

    private static final Set<String> LIVE =
            Set.of("a", "b", "c", "d", "e", "f", "g", "h");

    @Test
    void shardMappingIsDeterministicAndInRange() {
        Ring ring = new Ring(1024, 3);
        byte[] key = "user:42:name".getBytes(StandardCharsets.UTF_8);
        int shard = ring.shard(key);
        assertTrue(shard >= 0 && shard < 1024);
        for (int i = 0; i < 100; i++) {
            assertEquals(shard, ring.shard(key));
        }
    }

    @Test
    void replicaSetsAreDeterministicAndOrdered() {
        Ring ring = new Ring(1024, 3);
        for (int shard = 0; shard < 1024; shard += 37) {
            List<String> first = ring.replicas(shard, LIVE);
            List<String> second = ring.replicas(shard, LIVE);
            assertEquals(first, second);
            assertEquals(3, first.size());
            assertEquals(new LinkedHashSet<>(first).size(), first.size(), "no duplicate replicas");
        }
    }

    @Test
    void replicaCountCapsAtTheLiveCount() {
        Ring ring = new Ring(1024, 3);
        assertEquals(3, ring.replicas(0, LIVE).size());
        assertEquals(2, ring.replicas(0, Set.of("a", "b")).size());
        assertEquals(1, ring.replicas(0, Set.of("a")).size());
        assertEquals(0, ring.replicas(0, Set.of()).size());
    }

    @Test
    void eachNodeServesAboutRShareOfKeys() {
        Ring ring = new Ring(1024, 3);
        int keyCount = 10_000;
        Map<String, Integer> counts = new HashMap<>();
        for (String node : LIVE) {
            counts.put(node, 0);
        }
        for (int i = 0; i < keyCount; i++) {
            byte[] key = ("key-" + i).getBytes(StandardCharsets.UTF_8);
            for (String node : ring.replicas(ring.shard(key), LIVE)) {
                counts.merge(node, 1, Integer::sum);
            }
        }
        double expected = 3.0 / LIVE.size();
        for (String node : LIVE) {
            double share = counts.get(node) / (double) keyCount;
            assertTrue(Math.abs(share - expected) <= 0.10 * expected,
                    () -> node + " share " + share + " is outside 10% of " + expected);
        }
    }

    @Test
    void removingANodeOnlyChangesThatNodesReplicas() {
        Ring ring = new Ring(1024, 3);
        String removed = "d";
        Set<String> remaining = new LinkedHashSet<>(LIVE);
        remaining.remove(removed);
        for (int shard = 0; shard < 1024; shard++) {
            List<String> before = ring.replicas(shard, LIVE);
            List<String> after = ring.replicas(shard, remaining);
            if (!before.contains(removed)) {
                assertEquals(before, after, "shard " + shard + " changed without losing its replica");
            } else {
                assertFalse(after.contains(removed));
                assertEquals(3, after.size());
                Set<String> others = new LinkedHashSet<>(before);
                others.remove(removed);
                assertTrue(after.containsAll(others), "shard " + shard + " lost a surviving replica");
            }
        }
    }

    @Test
    void isReplicaAgreesWithReplicas() {
        Ring ring = new Ring(1024, 3);
        for (int shard = 0; shard < 64; shard++) {
            List<String> replicas = ring.replicas(shard, LIVE);
            for (String node : LIVE) {
                assertEquals(replicas.contains(node), ring.isReplica(shard, node, LIVE),
                        "shard " + shard + " node " + node);
            }
        }
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Ring(0, 3));
        assertThrows(IllegalArgumentException.class, () -> new Ring(1024, 0));
        Ring ring = new Ring(1024, 3);
        assertThrows(IllegalArgumentException.class, () -> ring.replicas(-1, LIVE));
        assertThrows(IllegalArgumentException.class, () -> ring.replicas(1024, LIVE));
        assertThrows(NullPointerException.class, () -> ring.shard(null));
    }
}
