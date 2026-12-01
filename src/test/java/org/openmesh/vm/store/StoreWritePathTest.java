package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;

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
            a.store().put(key, value);

            // The shard's replica set (b and c) converges on the value; a, the non-replica, holds
            // nothing.
            TestSupport.await(TestSupport.WAIT,
                    () -> Arrays.equals(value, b.store().get(key))
                            && Arrays.equals(value, c.store().get(key)),
                    "replicas b and c to converge on the value");
            assertNull(a.store().get(key), "the non-replica must not hold the key");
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
}
