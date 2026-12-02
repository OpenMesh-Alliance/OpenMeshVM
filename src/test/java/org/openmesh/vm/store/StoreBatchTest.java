package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Batch reads: a requester splits a large key set at {@code maxBatchKeys}, a replica truncates a
 * reply that would exceed {@code maxBatchBytes} and the requester fetches the remainder, every
 * returned entry maps back to a requested key exactly once, and an absent key reports
 * {@code found=false}.
 *
 * <p>Batch reads are an internal {@link Store} seam (the {@code ClusterStore} facade has no
 * batch API), so these tests drive the {@code Store} directly over an in-memory {@link StoreCluster}
 * router, which lets the test observe the split and truncation deterministically.
 */
class StoreBatchTest {

    private static final Set<String> NODES = Set.of("a", "b", "c");

    private static StoreOptions options(long maxBatchBytes) {
        return StoreOptions.builder()
                .replicaFactor(2)
                .shardCount(1024)
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .maxBatchBytes(maxBatchBytes)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** Collects {@code count} plain keys whose replica set over {@code {a,b,c}} satisfies {@code p}. */
    private static List<byte[]> collectKeys(Ring ring, int count, Predicate<List<String>> p) {
        List<byte[]> keys = new ArrayList<>();
        for (int i = 0; i < 100_000 && keys.size() < count; i++) {
            byte[] plain = CollectionKeys.plain(("batch-" + i).getBytes(StandardCharsets.UTF_8));
            if (p.test(ring.replicas(ring.shard(plain), NODES))) {
                keys.add(plain);
            }
        }
        if (keys.size() < count) {
            throw new AssertionError("only found " + keys.size() + " keys with the requested set");
        }
        return keys;
    }

    @Test
    void threeHundredKeyBatchIsSplitAtMaxBatchKeys() {
        try (StoreCluster cluster = new StoreCluster(options(4L << 20), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            // Keys whose replica set is {b, c} with b first, so a (the requester) is not a
            // replica and every key routes to the single replica b.
            List<byte[]> keys = collectKeys(ring, 300,
                    replicas -> !replicas.contains("a") && replicas.get(0).equals("b"));

            for (int i = 0; i < keys.size(); i++) {
                cluster.node("b").put(keys.get(i), bytes("value-" + i));
            }

            List<byte[]> results = cluster.node("a").getAll(keys, ReadMode.ONE);

            assertEquals(300, results.size(), "one result per requested key");
            for (int i = 0; i < keys.size(); i++) {
                assertArrayEquals(bytes("value-" + i), results.get(i),
                        "results must stay in request order without loss or duplication");
            }
            // 300 keys route to one replica and split at maxBatchKeys = 256: two batches.
            assertEquals(2, cluster.framesOf(WireMessage.StoreReadBatch.class),
                    "300 keys are split into two batches at maxBatchKeys");
        }
    }

    @Test
    void truncatedReplyFetchesRemainder() {
        // A reply with 600-byte values exceeds maxBatchBytes = 1024 after the first entry, so the
        // replica truncates and the requester re-requests the remainder.
        try (StoreCluster cluster = new StoreCluster(options(1024), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            List<byte[]> keys = collectKeys(ring, 20,
                    replicas -> !replicas.contains("a") && replicas.get(0).equals("b"));

            byte[] large = new byte[600];
            java.util.Arrays.fill(large, (byte) 0x5a);
            for (int i = 0; i < keys.size(); i++) {
                cluster.node("b").put(keys.get(i), large);
            }

            List<byte[]> results = cluster.node("a").getAll(keys, ReadMode.ONE);

            assertEquals(20, results.size(), "the truncated remainder must still be fetched");
            for (byte[] result : results) {
                assertArrayEquals(large, result, "no key may be lost or duplicated");
            }
            assertTrue(cluster.frames(WireMessage.StoreReadBatchReply.class).stream()
                            .anyMatch(WireMessage.StoreReadBatchReply::truncated),
                    "at least one reply must be truncated at maxBatchBytes");
        }
    }

    @Test
    void absentKeyInBatchReportsNotFound() {
        CapturingServices services = new CapturingServices("b");
        Store store = new Store(options(1 << 20), services);
        store.start();
        try {
            byte[] present = CollectionKeys.plain(bytes("present"));
            byte[] absent = CollectionKeys.plain(bytes("absent"));
            store.put(present, bytes("v"));

            store.onMessage("a", new WireMessage.StoreReadBatch(7L, ReadMode.ONE.id(),
                    List.of(present, absent), 1 << 20));

            WireMessage.StoreReadBatchReply reply = services.lastBatchReply();
            assertEquals(2, reply.entries().size(), "one reply entry per requested key");
            assertTrue(reply.entries().get(0).found(), "the present key is found");
            assertFalse(reply.entries().get(1).found(), "the absent key reports found=false");
            assertNull(store.get(absent, ReadMode.LOCAL), "an absent key reads as not found");
        } finally {
            store.close();
        }
    }

    /** A {@link NodeServices} that records the batch reply its store sends. */
    private static final class CapturingServices implements NodeServices {
        private final String selfId;
        private volatile WireMessage.StoreReadBatchReply lastBatchReply;
        private final ScheduledExecutorService scheduler =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "capturing-store-timer");
                    thread.setDaemon(true);
                    return thread;
                });

        CapturingServices(String selfId) {
            this.selfId = selfId;
        }

        @Override
        public String selfId() {
            return selfId;
        }

        @Override
        public Set<String> configuredPeers() {
            return Set.of();
        }

        @Override
        public Set<String> alivePeers() {
            return Set.of();
        }

        @Override
        public Set<String> deadPeers() {
            return Set.of();
        }

        @Override
        public boolean send(String peer, WireMessage message) {
            if (message instanceof WireMessage.StoreReadBatchReply reply) {
                lastBatchReply = reply;
            }
            return true;
        }

        @Override
        public ScheduledExecutorService maintenanceScheduler() {
            return scheduler;
        }

        WireMessage.StoreReadBatchReply lastBatchReply() {
            return lastBatchReply;
        }
    }
}
