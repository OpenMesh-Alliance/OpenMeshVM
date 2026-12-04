package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Tombstone GC: a tombstone is collected only when every current replica has acknowledged a
 * version vector that dominates it and it is older than the tombstone grace; after GC,
 * anti-entropy does not resurrect the deleted key; and a short, un-fenced disconnect does not
 * force a resync.
 */
class StoreTombstoneGcTest {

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
    void tombstoneNotCollectedUntilEveryCurrentReplicaAcknowledges() throws Exception {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            cluster.node("a").put(key, bytes("v"));
            cluster.node("a").delete(key); // tombstone on both a and b

            // Past the grace, but b has not acknowledged: the tombstone is not collected.
            Thread.sleep(150);
            cluster.node("a").gcOnce(shard);
            assertTrue(cluster.node("a").hasEntry(key),
                    "a tombstone is not collected until every current replica acknowledges");

            // Once every current replica acknowledges, the sweep collects it.
            cluster.node("a").forceConverged(shard);
            cluster.node("a").gcOnce(shard);
            assertFalse(cluster.node("a").hasEntry(key),
                    "the tombstone is collected once every current replica acknowledges");
        }
    }

    @Test
    void antiEntropyDoesNotResurrectACollectedTombstone() throws Exception {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            cluster.node("a").put(key, bytes("v"));
            cluster.node("a").delete(key);

            // Both replicas converge and collect the tombstone.
            cluster.node("a").forceConverged(shard);
            cluster.node("b").forceConverged(shard);
            Thread.sleep(150);
            cluster.node("a").gcOnce(shard);
            cluster.node("b").gcOnce(shard);
            assertFalse(cluster.node("a").hasEntry(key));
            assertFalse(cluster.node("b").hasEntry(key));

            // Anti-entropy after GC does not resurrect the deleted key.
            cluster.node("a").runAntiEntropyOnce("b");
            cluster.node("b").runAntiEntropyOnce("a");
            assertNull(cluster.node("a").get(key, ReadMode.ONE),
                    "the deleted key stays gone on a after anti-entropy");
            assertNull(cluster.node("b").get(key, ReadMode.ONE),
                    "the deleted key stays gone on b after anti-entropy");
            assertFalse(cluster.node("a").hasEntry(key),
                    "anti-entropy does not resurrect a collected tombstone");
        }
    }

    @Test
    void shortUnfencedDisconnectDoesNotForceResync() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            cluster.node("a").put(key, bytes("v1"));
            assertArrayEquals(bytes("v1"), cluster.node("b").get(key, ReadMode.LOCAL));

            // A short disconnect: b is unreachable but never declared dead.
            cluster.down("a", "b");
            cluster.node("a").put(key, bytes("v2"));
            assertEquals(1, cluster.node("a").hintCount(), "a buffers a hint for unreachable b");

            cluster.up("a", "b");
            cluster.reconnect("a", "b"); // not declared dead: hint replay, no fence

            assertArrayEquals(bytes("v2"), cluster.node("b").get(key, ReadMode.ONE),
                    "the hint replays and b catches up without a full resync");
            assertTrue(cluster.node("b").isShardReady(shard),
                    "b was not fenced and keeps its shard ready");
            // No FENCE range sync (reason == 2) was sent: the disconnect was short, not a death.
            assertTrue(cluster.frames(WireMessage.StoreRangeSync.class).stream()
                            .noneMatch(s -> s.reason() == 2),
                    "a short un-fenced disconnect does not send a FENCE resync");
        }
    }
}
