package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;
import org.openmesh.vm.transport.WireMessage;

/**
 * The routed read path on a three-node cluster with {@code R = 2}: a {@code LOCAL} read serves
 * from a ready replica and falls back to {@code ONE}; {@code ONE} on a non-replica routes;
 * {@code MERGED} returns the newest LWW value and a merged OR-Set and repairs a lagging replica
 * (no anti-entropy); a deleted key is absent; an unavailable key throws; and {@code getCounter}/
 * {@code members} route like {@code ONE}.
 *
 * <p>The routing scenarios use real TCP and {@link TestSupport#await}; the merged/repair
 * scenarios use {@link StoreCluster} so a test can drop a replication frame and produce a
 * deterministically lagging replica.
 */
class StoreReadPathTest {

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

    private static OpenMeshNode.Builder node(String id, int port, Map<String, Integer> ports) {
        OpenMeshNode.Builder builder = OpenMeshNode.builder(id, port)
                .heartbeatInterval(Duration.ofMillis(50))
                .failureTimeout(Duration.ofMillis(500))
                .callTimeout(Duration.ofSeconds(5))
                .store(options());
        for (Map.Entry<String, Integer> entry : ports.entrySet()) {
            if (!entry.getKey().equals(id)) {
                builder = builder.peer(entry.getKey(), "127.0.0.1", entry.getValue());
            }
        }
        return builder;
    }

    private static String keyWhere(Ring ring, Predicate<List<String>> predicate) {
        return keyWhere(ring, "key", predicate);
    }

    private static String keyWhere(Ring ring, String prefix, Predicate<List<String>> predicate) {
        for (int i = 0; i < 100_000; i++) {
            String key = prefix + "-" + i;
            byte[] plain = CollectionKeys.plain(key.getBytes(StandardCharsets.UTF_8));
            List<String> replicas = ring.replicas(ring.shard(plain), NODES);
            if (predicate.test(replicas)) {
                return key;
            }
        }
        throw new AssertionError("no key found with the requested replica set");
    }

    private static void awaitAllConnected(OpenMeshNode... nodes) {
        TestSupport.await(TestSupport.WAIT, () -> {
            for (OpenMeshNode node : nodes) {
                for (OpenMeshNode other : nodes) {
                    if (other != node && !node.isAlive(other.nodeId())) {
                        return false;
                    }
                }
            }
            return true;
        }, "all nodes to connect");
    }

    private static void awaitStoreMembership(int liveNodes, OpenMeshNode... nodes) {
        TestSupport.await(TestSupport.WAIT, () -> {
            for (OpenMeshNode node : nodes) {
                if (node.health().store().liveNodes() != liveNodes) {
                    return false;
                }
            }
            return true;
        }, "store membership to reach " + liveNodes + " live nodes");
    }

    // ---- Real-TCP routing scenarios ----

    @Test
    void localOnReplicaReturnsLocalValue() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        Map<String, Integer> ports = Map.of("a", portA, "b", portB, "c", portC);
        try (OpenMeshNode a = node("a", portA, ports).build();
             OpenMeshNode b = node("b", portB, ports).build();
             OpenMeshNode c = node("c", portC, ports).build()) {
            a.start();
            b.start();
            c.start();
            awaitAllConnected(a, b, c);
            awaitStoreMembership(3, a, b, c);

            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> replicas.contains("a"));
            byte[] value = bytes("v1");
            a.store().put(key, value);

            assertArrayEquals(value, a.store().get(key, ReadMode.LOCAL),
                    "a is a ready replica and serves LOCAL locally");
        }
    }

    @Test
    void oneOnNonReplicaRoutes() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        Map<String, Integer> ports = Map.of("a", portA, "b", portB, "c", portC);
        try (OpenMeshNode a = node("a", portA, ports).build();
             OpenMeshNode b = node("b", portB, ports).build();
             OpenMeshNode c = node("c", portC, ports).build()) {
            a.start();
            b.start();
            c.start();
            awaitAllConnected(a, b, c);
            awaitStoreMembership(3, a, b, c);

            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> !replicas.contains("a"));
            byte[] value = bytes("v1");
            a.store().put(key, value); // a forwards to the first replica

            assertArrayEquals(value, a.store().get(key, ReadMode.ONE),
                    "ONE on a non-replica routes to the first replica");
        }
    }

    @Test
    void deletedKeyIsAbsent() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        Map<String, Integer> ports = Map.of("a", portA, "b", portB, "c", portC);
        try (OpenMeshNode a = node("a", portA, ports).build();
             OpenMeshNode b = node("b", portB, ports).build();
             OpenMeshNode c = node("c", portC, ports).build()) {
            a.start();
            b.start();
            c.start();
            awaitAllConnected(a, b, c);
            awaitStoreMembership(3, a, b, c);

            a.store().put("doomed", bytes("v1"));
            a.store().delete("doomed");

            TestSupport.await(TestSupport.WAIT,
                    () -> a.store().get("doomed") == null && b.store().get("doomed") == null,
                    "the delete to converge");
            assertNull(a.store().get("doomed", ReadMode.MERGED), "a deleted key reads absent");
        }
    }

    @Test
    void unavailableKeyThrows() {
        // A store whose peers are "live" but whose send always drops: a ONE read on a non-replica
        // key cannot reach a replica, so it throws instead of reporting "not found".
        FakeNodeServices services = new FakeNodeServices("a", Set.of("b", "c"));
        Store store = new Store(options(), services);
        store.start();
        try {
            store.onMessage("b", new WireMessage.StoreHello("b", 1L, 2, 1024, List.of()));
            store.onMessage("c", new WireMessage.StoreHello("c", 1L, 2, 1024, List.of()));
            store.onHeartbeat("b");
            store.onHeartbeat("c");

            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> !replicas.contains("a"));
            byte[] plain = CollectionKeys.plain(bytes(key));
            assertThrows(StoreUnavailableException.class, () -> store.get(plain, ReadMode.ONE));
        } finally {
            store.close();
        }
    }

    @Test
    void closedStoreReadsFailFastBeforeSending() {
        RecordingServices services = new RecordingServices("a", Set.of("b", "c"));
        Store store = new Store(options(), services);
        store.start();
        store.onMessage("b", new WireMessage.StoreHello("b", 1L, 2, 1024, List.of()));
        store.onMessage("c", new WireMessage.StoreHello("c", 1L, 2, 1024, List.of()));
        store.onHeartbeat("b");
        store.onHeartbeat("c");

        Ring ring = new Ring(1024, 2);
        byte[] key = CollectionKeys.plain(bytes(keyWhere(ring, replicas -> !replicas.contains("a"))));

        store.close();
        services.clear();

        StoreException exception = assertThrows(StoreException.class,
                () -> store.get(key, ReadMode.ONE));
        assertTrue(exception.getMessage().contains("closed"), "the read fails fast on a closed store");
        assertThrows(StoreException.class, () -> store.getCounter(key, ReadMode.ONE));
        assertThrows(StoreException.class, () -> store.members(key, ReadMode.ONE));
        assertThrows(StoreException.class, () -> store.getAll(List.of(key), ReadMode.ONE));
        assertEquals(0, services.sentCount(), "no read may be sent once the store is closed");
    }

    @Test
    void getCounterAndMembersRouteFromNonReplica() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        Map<String, Integer> ports = Map.of("a", portA, "b", portB, "c", portC);
        try (OpenMeshNode a = node("a", portA, ports).build();
             OpenMeshNode b = node("b", portB, ports).build();
             OpenMeshNode c = node("c", portC, ports).build()) {
            a.start();
            b.start();
            c.start();
            awaitAllConnected(a, b, c);
            awaitStoreMembership(3, a, b, c);

            Ring ring = new Ring(1024, 2);
            String counterKey = keyWhere(ring, "counter", replicas -> !replicas.contains("a"));
            String setKey = keyWhere(ring, "set", replicas -> !replicas.contains("a"));

            b.store().incr(counterKey, 5);
            b.store().add(setKey, bytes("m"));
            TestSupport.await(TestSupport.WAIT,
                    () -> c.store().getCounter(counterKey) == 5, "the counter to converge");

            assertEquals(5L, a.store().getCounter(counterKey),
                    "getCounter routes like ONE from a non-replica");
            List<byte[]> members = a.store().members(setKey);
            assertEquals(1, members.size(), "members routes like ONE from a non-replica");
            assertArrayEquals(bytes("m"), members.get(0), "the routed member is returned");
        }
    }

    // ---- In-memory merged/repair scenarios ----

    @Test
    void mergedReturnsNewestLwwValue() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> replicas.contains("a") && replicas.contains("b"));

            cluster.node("a").store().put(key, bytes("v1"));
            cluster.block("a", "b");
            cluster.node("a").store().put(key, bytes("v2")); // b never receives v2

            assertArrayEquals(bytes("v2"), cluster.node("c").store().get(key, ReadMode.MERGED),
                    "MERGED returns the newest LWW value");
        }
    }

    @Test
    void mergedReturnsMergedOrSet() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> replicas.contains("a") && replicas.contains("b"));

            cluster.block("a", "b");
            cluster.node("a").store().add(key, bytes("m1"));
            cluster.unblock("a", "b");
            cluster.block("b", "a");
            cluster.node("b").store().add(key, bytes("m2")); // a never receives m2

            List<byte[]> members = cluster.node("c").store().members(key, ReadMode.MERGED);
            assertEquals(2, members.size(), "the merged OR-Set unions both replicas");
            assertTrue(contains(members, bytes("m1")), "the merged set has m1");
            assertTrue(contains(members, bytes("m2")), "the merged set has m2");
        }
    }

    @Test
    void mergedReadRepairsLaggingReplica() {
        try (StoreCluster cluster = new StoreCluster(options(), "a", "b", "c")) {
            cluster.connect();
            Ring ring = new Ring(1024, 2);
            String key = keyWhere(ring, replicas -> replicas.contains("a") && replicas.contains("b"));

            cluster.node("a").store().put(key, bytes("v1"));
            // Both replicas converge on v1.
            assertArrayEquals(bytes("v1"), cluster.node("b").store().get(key, ReadMode.LOCAL));

            cluster.block("a", "b");
            cluster.node("a").store().put(key, bytes("v2")); // b lags at v1
            assertArrayEquals(bytes("v1"), cluster.node("b").store().get(key, ReadMode.LOCAL));

            // A merged read on the non-replica merges v2 (from a) and v1 (from b), and repairs b.
            assertArrayEquals(bytes("v2"), cluster.node("c").store().get(key, ReadMode.MERGED));

            // No anti-entropy runs in this cluster; only the read repair can converge b.
            assertArrayEquals(bytes("v2"), cluster.node("b").store().get(key, ReadMode.LOCAL),
                    "the lagging replica converges via read repair, not anti-entropy");
        }
    }

    private static boolean contains(List<byte[]> members, byte[] member) {
        for (byte[] m : members) {
            if (java.util.Arrays.equals(m, member)) {
                return true;
            }
        }
        return false;
    }

    /** A {@link NodeServices} whose peers are always "alive", whose {@code send} succeeds and records. */
    private static final class RecordingServices implements NodeServices {
        private final String selfId;
        private final Set<String> peers;
        private final List<WireMessage> sent = new ArrayList<>();
        private final ScheduledExecutorService scheduler =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "recording-store-timer");
                    thread.setDaemon(true);
                    return thread;
                });

        RecordingServices(String selfId, Set<String> peers) {
            this.selfId = selfId;
            this.peers = peers;
        }

        @Override
        public String selfId() {
            return selfId;
        }

        @Override
        public Set<String> configuredPeers() {
            return peers;
        }

        @Override
        public Set<String> alivePeers() {
            return peers;
        }

        @Override
        public Set<String> deadPeers() {
            return Set.of();
        }

        @Override
        public boolean send(String peer, WireMessage message) {
            sent.add(message);
            return true; // "reachable": a frame would be sent, but no reply is ever delivered
        }

        @Override
        public ScheduledExecutorService maintenanceScheduler() {
            return scheduler;
        }

        void clear() {
            sent.clear();
        }

        int sentCount() {
            return sent.size();
        }
    }

    /** A {@link NodeServices} whose peers are always "alive" but whose {@code send} drops frames. */
    private static final class FakeNodeServices implements NodeServices {
        private final String selfId;
        private final Set<String> peers;
        private final ScheduledExecutorService scheduler =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "fake-store-timer");
                    thread.setDaemon(true);
                    return thread;
                });

        FakeNodeServices(String selfId, Set<String> peers) {
            this.selfId = selfId;
            this.peers = peers;
        }

        @Override
        public String selfId() {
            return selfId;
        }

        @Override
        public Set<String> configuredPeers() {
            return peers;
        }

        @Override
        public Set<String> alivePeers() {
            return peers;
        }

        @Override
        public Set<String> deadPeers() {
            return Set.of();
        }

        @Override
        public boolean send(String peer, WireMessage message) {
            return false;
        }

        @Override
        public ScheduledExecutorService maintenanceScheduler() {
            return scheduler;
        }
    }
}
