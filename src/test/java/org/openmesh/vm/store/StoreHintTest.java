package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Hinted handoff: a replica that cannot be reached stores a bounded hint for the target, and the
 * hint is replayed (in order) when the target reconnects, unless the target was declared dead
 * (fenced), in which case its hints are discarded. Hints expire after {@code hintTtl} and are
 * bounded by count and bytes, dropping the oldest first. The end-to-end replay uses the
 * in-memory {@link StoreCluster} so a short, non-fencing disconnect can be produced
 * deterministically; the expiry and bound checks drive {@link HintStore} directly with a
 * controlled clock and a tiny budget.
 */
class StoreHintTest {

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

    private static WireMessage.StoreState state(String key) {
        return new WireMessage.StoreState(0L, bytes(key), CrdtType.BYTES.id(), new byte[0],
                new byte[0], new byte[0], StoreEntry.NO_DEADLINE);
    }

    @Test
    void hintRetainedAndReplayedOnShortDisconnect() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            // b is unreachable from a: the write succeeds on a and buffers a hint for b.
            cluster.down("a", "b");
            cluster.node("a").put(key, bytes("v"));
            assertEquals(1, cluster.node("a").hintCount(), "a must buffer a hint for unreachable b");
            assertFalse(cluster.node("b").isShardReady(shard), "b has not applied the write yet");

            // A short reconnect (never declared dead) replays the hint and b converges.
            cluster.up("a", "b");
            cluster.reconnect("a", "b");
            assertEquals(0, cluster.node("a").hintCount(), "the hint is drained on reconnect");
            assertTrue(cluster.node("b").isShardReady(shard), "b applied the replayed hint");
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL),
                    "b converges to the value through the replayed hint");
        }
    }

    @Test
    void fencedPeerHintsAreDiscarded() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            int shard = new Ring(1024, 2).shard(key);

            cluster.down("a", "b");
            cluster.node("a").put(key, bytes("v"));
            assertEquals(1, cluster.node("a").hintCount());

            // b is declared dead; a later reconnect discards the hints rather than replaying them.
            cluster.markDead("b");
            cluster.heartbeat("a", "b");
            cluster.reconnect("a", "b");

            assertEquals(0, cluster.node("a").hintCount(), "a fenced peer's hints are discarded");
            assertFalse(cluster.node("b").isShardReady(shard),
                    "the fenced peer must not receive the discarded hints");
        }
    }

    @Test
    void hintsExpireAfterTtl() {
        AtomicLong clock = new AtomicLong(1_000_000);
        LongSupplier now = clock::get;
        HintStore store = new HintStore(100L, 100, 1 << 20, now);

        store.add("b", state("k1"));
        assertEquals(1, store.size());

        clock.addAndGet(50);
        store.expire();
        assertEquals(1, store.size(), "not yet expired");

        clock.addAndGet(60); // 110ms elapsed: past the 100ms TTL
        store.expire();
        assertEquals(0, store.size(), "expired hints are dropped");
    }

    @Test
    void hintStoreIsBoundedByCountDroppingOldestFirst() {
        HintStore store = new HintStore(60_000L, 2, 1 << 20);
        store.add("b", state("k1"));
        store.add("b", state("k2"));
        store.add("b", state("k3"));

        assertEquals(2, store.size(), "the hint store never exceeds its count bound");
        java.util.List<WireMessage.StoreState> drained = store.drain("b");
        assertEquals(2, drained.size());
        assertArrayEquals(bytes("k2"), drained.get(0).key(), "the oldest hint (k1) is dropped");
        assertArrayEquals(bytes("k3"), drained.get(1).key(), "hints keep their insertion order");
    }

    @Test
    void hintStoreIsBoundedByBytesDroppingOldestFirst() {
        // Each hint costs 64 + 200 = 264 bytes, so a 300-byte budget holds exactly one of two.
        HintStore store = new HintStore(60_000L, 100, 300L);
        byte[] first = new byte[200];
        first[0] = 1;
        byte[] second = new byte[200];
        second[0] = 2;
        store.add("b", new WireMessage.StoreState(0L, first, CrdtType.BYTES.id(), new byte[0],
                new byte[0], new byte[0], StoreEntry.NO_DEADLINE));
        store.add("b", new WireMessage.StoreState(0L, second, CrdtType.BYTES.id(), new byte[0],
                new byte[0], new byte[0], StoreEntry.NO_DEADLINE));

        assertTrue(store.bytes() <= 300L, "the hint store never exceeds its byte budget");
        assertEquals(1, store.size(), "the oldest hint is dropped to respect the byte budget");
        assertArrayEquals(second, store.drain("b").get(0).key(),
                "the dropped hint is the oldest (first) one");
    }
}
