package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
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
 * The multi-master write path on a three-node cluster with {@code R = 2}: a write on a
 * non-replica forwards and is acknowledged, the shard's replica set converges on the value, a
 * write on a replica replicates to the other replica, and {@code awaitReplication} both succeeds
 * for a reachable count and throws {@link StoreUnavailableException} for an impossible count or
 * when the replicas are dead.
 */
class StoreWritePathTest {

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

    /** Builds a node whose peer list is every other node in {@code ports}. */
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

    /** Returns a key whose replica set over {@code {a,b,c}} satisfies {@code predicate}. */
    private static String keyWhere(Ring ring, Predicate<List<String>> predicate) {
        for (int i = 0; i < 100_000; i++) {
            String key = "key-" + i;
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

    private static void putEventually(OpenMeshNode node, String key, byte[] value) {
        TestSupport.await(TestSupport.WAIT, () -> {
            try {
                node.store().put(key, value);
                return true;
            } catch (StoreUnavailableException notReadyYet) {
                return false;
            }
        }, "store write " + key + " to find a ready replica");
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

    @Test
    void writeOnNonReplicaForwardsAndConvergesOnTheReplicaSet() {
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

            // A write on the non-replica forwards to the first replica and is acknowledged.
            putEventually(a, key, value);

            // The shard's replica set (b and c) converges on the value. Reads route (Task 13),
            // so the non-replica a answers the read by forwarding to a replica rather than
            // returning null.
            TestSupport.await(TestSupport.WAIT,
                    () -> Arrays.equals(value, b.store().get(key))
                            && Arrays.equals(value, c.store().get(key)),
                    "replicas b and c to converge on the value");
            assertArrayEquals(value, a.store().get(key),
                    "a non-replica routes the read to a replica");
        }
    }

    @Test
    void awaitReplicationSucceedsForTwoReplicas() {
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
            List<String> replicas = ring.replicas(ring.shard(CollectionKeys.plain(key.getBytes(StandardCharsets.UTF_8))), NODES);
            String other = replicas.get(0).equals("a") ? replicas.get(1) : replicas.get(0);
            OpenMeshNode otherNode = other.equals("b") ? b : c;
            byte[] value = bytes("v2");

            a.store().put(key, value);
            // The local apply counts as one ack; the other replica's ack completes the barrier.
            a.store().awaitReplication(key, 2, Duration.ofSeconds(5));

            TestSupport.await(TestSupport.WAIT,
                    () -> Arrays.equals(value, otherNode.store().get(key)),
                    "the other replica to converge on the value");
        }
    }

    @Test
    void awaitReplicationImpossibleCountThrows() {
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

            a.store().put("impossible", bytes("v"));
            // R = 2: three replicas can never be satisfied.
            assertThrows(StoreUnavailableException.class,
                    () -> a.store().awaitReplication("impossible", 3, Duration.ofSeconds(5)));
        }
    }

    @Test
    void awaitReplicationThrowsWhenAllReplicasAreDead() {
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
            a.store().put(key, bytes("v"));

            // Kill the two peers; a is left alone, so the key can no longer reach two replicas.
            b.close();
            c.close();
            awaitStoreMembership(1, a);

            assertThrows(StoreUnavailableException.class,
                    () -> a.store().awaitReplication(key, 2, Duration.ofSeconds(5)));

            // The sole survivor still serves writes (R recomputes to one): no data-plane outage.
            a.store().put(key, bytes("v2"));
            assertArrayEquals(bytes("v2"), a.store().get(key));
        }
    }

    @Test
    void concurrentIncrementsFromTwoNodesConvergeToTheSum() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        Map<String, Integer> ports = Map.of("a", portA, "b", portB);
        try (OpenMeshNode a = node("a", portA, ports).build();
             OpenMeshNode b = node("b", portB, ports).build()) {
            a.start();
            b.start();
            awaitAllConnected(a, b);
            awaitStoreMembership(2, a, b);

            a.store().incr("counter", 3);
            b.store().incr("counter", 4);

            TestSupport.await(TestSupport.WAIT,
                    () -> a.store().getCounter("counter") == 7
                            && b.store().getCounter("counter") == 7,
                    "the two increments to converge to their sum");
            assertEquals(7, a.store().getCounter("counter"));
            assertEquals(7, b.store().getCounter("counter"));
        }
    }

    @Test
    void incrOnNonReplicaReturnsTheAppliedValue() {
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

            long value = a.store().incr(key, 7);
            assertEquals(7L, value, "a non-replica must read the applied value back, not 0");

            TestSupport.await(TestSupport.WAIT,
                    () -> b.store().getCounter(key) == 7 && c.store().getCounter(key) == 7,
                    "the replicas to converge on the incremented counter");
        }
    }

    @Test
    void writeThrowsWhenNoReplicaIsLive() {
        // A store whose peers are "live" in membership but unreachable (send drops): a forwarded
        // write for a key the accepting node does not own throws StoreUnavailableException.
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
            assertThrows(StoreUnavailableException.class,
                    () -> store.put(CollectionKeys.plain(bytes(key)), bytes("v")));
        } finally {
            store.close();
        }
    }

    @Test
    void ticketsAreReleased() {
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

            for (int i = 0; i < 200; i++) {
                putEventually(a, "k" + i, bytes("v" + i));
            }

            TestSupport.await(TestSupport.WAIT,
                    () -> a.store().pendingTicketCount() <= 5,
                    "pending replication tickets to be released after the writes settle");
            assertTrue(a.store().pendingTicketCount() <= 5,
                    "pending tickets must not grow with each write");
        }
    }

    @Test
    void absentKeyNoOpsDoNotFailOrLeak() {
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

            // No-ops on an absent key must not throw and must not leak replication tickets.
            assertDoesNotThrow(() -> a.store().expire("never-written", Duration.ofSeconds(60)));
            assertDoesNotThrow(() -> a.store().persist("never-written"));
            assertDoesNotThrow(() -> a.store().removeMember("never-written", bytes("m")));

            // removeMember on a tombstoned key is likewise a no-op (the key stays tombstoned).
            a.store().add("tombstoned-set", bytes("m"));
            a.store().delete("tombstoned-set");
            assertDoesNotThrow(() -> a.store().removeMember("tombstoned-set", bytes("m")));

            TestSupport.await(TestSupport.WAIT,
                    () -> a.store().pendingTicketCount() == 0,
                    "no-op writes to release their replication tickets");
            assertEquals(0, a.store().pendingTicketCount(),
                    "no-op writes must not leak replication tickets");
            assertNull(a.store().get("never-written"), "the absent key stays absent");
            assertTrue(b.store().members("tombstoned-set").isEmpty(),
                    "the tombstoned set stays absent on the replicas");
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
            return false; // unreachable: every forwarded write fails
        }

        @Override
        public ScheduledExecutorService maintenanceScheduler() {
            return scheduler;
        }
    }
}
