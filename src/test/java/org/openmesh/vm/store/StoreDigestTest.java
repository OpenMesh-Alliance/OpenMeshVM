package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.WireMessage;

/**
 * Digest hashing and the digest exchange's bounded, resumable key comparison.
 *
 * <p>The digest is a pure function of an entry's full {@link EntryState}, so two replicas that
 * converge produce identical shard and root hashes, and any one difference (a value, a version
 * vector, or a tombstone) changes them. The key digest is paged by {@code maxBatchKeys} and
 * terminated by a {@code cursor == -1} page, and an exchange whose roots match sends no repair.</p>
 */
class StoreDigestTest {

    private static StoreOptions options() {
        return StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(16)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** Builds the key-level digest entries of {@code shard} from a backend, in scan order. */
    private static List<WireMessage.StoreKeyDigestEntry> digestOf(KeyspaceBackend backend, int shard) {
        List<WireMessage.StoreKeyDigestEntry> entries = new ArrayList<>();
        for (byte[] key : backend.shardKeys(shard)) {
            EntryState state = backend.snapshotFull(key);
            if (state != null) {
                entries.add(new WireMessage.StoreKeyDigestEntry(key, StoreDigest.stateHash(state)));
            }
        }
        return entries;
    }

    @Test
    void convergedReplicasProduceEqualHashesAndRoots() {
        AtomicLong clock = new AtomicLong(1_000_000);
        KeyspaceBackend a = new KeyspaceBackend("a", 1L, options(), clock::get);
        KeyspaceBackend b = new KeyspaceBackend("b", 1L, options(), clock::get);
        byte[] key = CollectionKeys.plain(bytes("k"));
        int shard = new Ring(16, 2).shard(key);

        a.put(key, bytes("v"));
        b.merge(a.snapshot(key)); // b converges to a through the state envelope

        assertEquals(StoreDigest.stateHash(a.snapshotFull(key)),
                StoreDigest.stateHash(b.snapshotFull(key)),
                "converged entries carry identical state hashes");
        assertEquals(StoreDigest.shardHash(digestOf(a, shard)),
                StoreDigest.shardHash(digestOf(b, shard)),
                "converged shards carry identical shard hashes");

        long[] hashesA = new long[16];
        long[] hashesB = new long[16];
        hashesA[shard] = StoreDigest.shardHash(digestOf(a, shard));
        hashesB[shard] = StoreDigest.shardHash(digestOf(b, shard));
        assertEquals(StoreDigest.rootHash(hashesA), StoreDigest.rootHash(hashesB),
                "equal shards produce equal roots");
    }

    @Test
    void oneDifferingKeyChangesTheShardHash() {
        AtomicLong clock = new AtomicLong(1_000_000);
        KeyspaceBackend a = new KeyspaceBackend("a", 1L, options(), clock::get);
        KeyspaceBackend b = new KeyspaceBackend("b", 1L, options(), clock::get);
        byte[] key = CollectionKeys.plain(bytes("k"));
        int shard = new Ring(16, 2).shard(key);

        a.put(key, bytes("v1"));
        b.merge(a.snapshot(key)); // b converges to v1
        assertEquals(StoreDigest.shardHash(digestOf(a, shard)),
                StoreDigest.shardHash(digestOf(b, shard)));

        clock.incrementAndGet();
        b.put(key, bytes("v2")); // b diverges: v2 wins by a later HLC

        assertNotEquals(StoreDigest.shardHash(digestOf(a, shard)),
                StoreDigest.shardHash(digestOf(b, shard)),
                "one differing key changes the shard hash");
    }

    @Test
    void stateHashDistinguishesTombstoneFromLiveValue() {
        KeyspaceBackend backend = new KeyspaceBackend("a", 1L, options(), () -> 1_000_000L);
        byte[] key = CollectionKeys.plain(bytes("k"));

        backend.put(key, bytes("v"));
        long liveHash = StoreDigest.stateHash(backend.snapshotFull(key));
        backend.delete(key); // tombstone retains the last value bytes, so state alone cannot tell
        long tombstoneHash = StoreDigest.stateHash(backend.snapshotFull(key));

        assertNotEquals(liveHash, tombstoneHash,
                "a tombstone must hash differently from a live entry with the same value");
    }

    @Test
    void keyDigestIsBoundedChunkedAndResumable() {
        StoreOptions smallPages = StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(16)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .maxBatchKeys(2)
                .build();
        try (StoreCluster cluster = new StoreCluster(smallPages, "a", "b")) {
            cluster.connect();
            Ring ring = new Ring(16, 2);
            // Five keys in one shard (a and b are both replicas of every shard with R = 2).
            List<byte[]> keys = new ArrayList<>();
            for (int i = 0; i < 100_000 && keys.size() < 5; i++) {
                byte[] plain = CollectionKeys.plain(("p-" + i).getBytes(StandardCharsets.UTF_8));
                if (ring.shard(plain) == 0) {
                    keys.add(plain);
                }
            }
            assertEquals(5, keys.size());

            cluster.block("a", "b");
            for (byte[] key : keys) {
                cluster.node("a").put(key, bytes("v"));
            }
            cluster.unblock("a", "b");

            cluster.node("a").runAntiEntropyOnce("b");

            TestSupport.await(Duration.ofSeconds(2),
                    () -> keys.stream().allMatch(
                            k -> Arrays.equals(bytes("v"), cluster.node("b").get(k, ReadMode.LOCAL))),
                    "the chunked exchange repairs every key, so it is resumable to completion");

            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.frames(WireMessage.StoreKeyDigest.class).stream()
                            .anyMatch(digest -> digest.cursor() == -1),
                    "the key digest terminator to be sent");

            Set<ByteKey> seen = new HashSet<>();
            boolean sawTerminator = false;
            for (WireMessage.StoreKeyDigest digest : cluster.frames(WireMessage.StoreKeyDigest.class)) {
                if (digest.cursor() == -1) {
                    sawTerminator = true;
                    continue;
                }
                assertTrue(digest.entries().size() <= smallPages.maxBatchKeys(),
                        "a key-digest page is bounded by maxBatchKeys");
                for (WireMessage.StoreKeyDigestEntry entry : digest.entries()) {
                    seen.add(new ByteKey(entry.key()));
                }
            }
            assertTrue(sawTerminator, "the key digest is terminated by a cursor == -1 page");
            assertEquals(5, seen.size(), "the chunked pages together cover every key exactly once");

            for (byte[] key : keys) {
                assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL),
                        "the chunked exchange repairs every key, so it is resumable to completion");
            }
        }
    }

    @Test
    void equalRootExchangeSendsNoRepair() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b")) {
            cluster.connect();
            byte[] key = CollectionKeys.plain(bytes("k"));
            cluster.node("a").put(key, bytes("v"));
            assertArrayEquals(bytes("v"), cluster.node("b").get(key, ReadMode.LOCAL));

            long before = cluster.frames(WireMessage.StoreState.class).stream()
                    .filter(state -> state.syncId() != 0).count();
            cluster.node("a").runAntiEntropyOnce("b");
            TestSupport.await(Duration.ofSeconds(2),
                    () -> cluster.node("a").antiEntropyPendingCount() == 0,
                    "the equal-root exchange completes");
            long after = cluster.frames(WireMessage.StoreState.class).stream()
                    .filter(state -> state.syncId() != 0).count();

            assertEquals(before, after, "an equal-root exchange sends no repair state");
            assertEquals(0, cluster.node("a").antiEntropyPendingCount(),
                    "an equal-root exchange leaves no pending work behind");
        }
    }
}
