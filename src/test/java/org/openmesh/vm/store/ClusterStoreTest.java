package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/**
 * Single-node tests for the {@link ClusterStore} plain-key API and the {@link KeyspaceBackend}
 * it delegates to.
 *
 * <p>A mutable {@link TestClock} stands in for the wall clock so expiry is exercised
 * deterministically without sleeping, keeping this a unit test.</p>
 */
class ClusterStoreTest {

    /** A controllable monotonic millisecond clock. */
    private static final class TestClock implements LongSupplier {
        private long now;

        TestClock(long startMillis) {
            this.now = startMillis;
        }

        @Override
        public long getAsLong() {
            return now;
        }

        void advance(long millis) {
            now += millis;
        }
    }

    private static StoreOptions options() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static ClusterStore store(TestClock clock) {
        StoreOptions options = options();
        return new ClusterStore(new KeyspaceBackend("test-node", options, clock), options);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertMembers(List<byte[]> actual, String... expected) {
        assertEquals(expected.length, actual.size());
        for (int i = 0; i < expected.length; i++) {
            assertArrayEquals(bytes(expected[i]), actual.get(i));
        }
    }

    @Test
    void putGetDeleteRoundTrip() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.put("k", bytes("v1"));
        assertArrayEquals(bytes("v1"), store.get("k"));

        store.put("k", bytes("v2"));
        assertArrayEquals(bytes("v2"), store.get("k"));

        store.delete("k");
        assertNull(store.get("k"));
    }

    @Test
    void putOnCounterThrowsTypeMismatch() {
        ClusterStore store = store(new TestClock(1_000_000));

        assertEquals(1, store.incr("counter", 1));

        assertThrows(TypeMismatchException.class, () -> store.put("counter", bytes("x")));
        assertThrows(TypeMismatchException.class, () -> store.get("counter"));
    }

    @Test
    void incrCreatesCounterAndSums() {
        ClusterStore store = store(new TestClock(1_000_000));

        assertEquals(5, store.incr("c", 5));
        assertEquals(7, store.incr("c", 2));
        assertEquals(4, store.incr("c", -3));
    }

    @Test
    void addRemoveAndMembersOnASet() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.add("s", bytes("a"));
        store.add("s", bytes("b"));
        store.add("s", bytes("c"));
        assertMembers(store.members("s"), "a", "b", "c");

        store.removeMember("s", bytes("b"));
        assertMembers(store.members("s"), "a", "c");
    }

    @Test
    void readsRejectTheWrongType() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.put("bytes", bytes("v"));
        assertThrows(TypeMismatchException.class, () -> store.members("bytes"));
        assertThrows(TypeMismatchException.class, () -> store.add("bytes", bytes("m")));

        store.add("set", bytes("m"));
        assertThrows(TypeMismatchException.class, () -> store.get("set"));
        assertThrows(TypeMismatchException.class, () -> store.incr("set", 1));
    }

    @Test
    void expireTtlAndPersist() {
        TestClock clock = new TestClock(1_000_000);
        ClusterStore store = store(clock);

        store.put("k", bytes("v"));
        assertNull(store.ttl("k"));

        store.expire("k", Duration.ofMillis(500));
        assertEquals(Duration.ofMillis(500), store.ttl("k"));

        clock.advance(400);
        assertEquals(Duration.ofMillis(100), store.ttl("k"));

        store.persist("k");
        assertNull(store.ttl("k"));
        assertArrayEquals(bytes("v"), store.get("k"));
    }

    @Test
    void expiredKeyReadsAbsentButEntryRemainsAndIsResurrectedByNewerWrite() {
        TestClock clock = new TestClock(1_000_000);
        ClusterStore store = store(clock);

        store.put("k", bytes("v"));
        store.expire("k", Duration.ofMillis(100));
        clock.advance(101);

        assertNull(store.get("k"));
        assertNull(store.ttl("k"));
        assertEquals(1, store.stats().keys()); // entry remains until GC

        // A post-expiry write with a newer HLC resurrects the key.
        store.put("k", bytes("v2"));
        assertArrayEquals(bytes("v2"), store.get("k"));
        assertNull(store.ttl("k")); // put cleared the deadline
    }

    @Test
    void absentAndExpiredBothReadAbsent() {
        TestClock clock = new TestClock(1_000_000);
        ClusterStore store = store(clock);

        assertNull(store.get("absent"));

        store.put("k", bytes("v"));
        store.expire("k", Duration.ofMillis(100));
        clock.advance(101);

        assertNull(store.get("k"));
        assertEquals(1, store.stats().keys()); // expired key still counted, absent one is not
    }

    @Test
    void oversizeKeyThrows() {
        ClusterStore store = store(new TestClock(1_000_000));

        assertThrows(IllegalArgumentException.class, () -> store.put("", bytes("v")));
        assertThrows(IllegalArgumentException.class, () -> store.put("a".repeat(257), bytes("v")));

        store.put("a".repeat(256), bytes("v"));
        assertArrayEquals(bytes("v"), store.get("a".repeat(256)));
    }

    @Test
    void oversizeValueThrows() {
        ClusterStore store = store(new TestClock(1_000_000));
        int max = 1 << 16;

        store.put("k", new byte[max]);
        assertThrows(IllegalArgumentException.class, () -> store.put("k2", new byte[max + 1]));
        assertThrows(IllegalArgumentException.class, () -> store.add("s", new byte[max + 1]));
    }

    @Test
    void statsCountsKeysAndBytes() {
        ClusterStore store = store(new TestClock(1_000_000));

        assertEquals(0, store.stats().keys());
        assertEquals(0, store.stats().bytes());

        store.put("a", bytes("x"));
        store.put("b", bytes("y"));
        store.incr("c", 1);

        assertEquals(3, store.stats().keys());
        assertTrue(store.stats().bytes() > 0);
        assertEquals(1024, store.stats().shards());
    }

    @Test
    void awaitReplicationReturnsForOneReplicaAndThrowsForMore() {
        ClusterStore store = store(new TestClock(1_000_000));
        store.put("k", bytes("v"));

        assertDoesNotThrow(() -> store.awaitReplication("k", 1, Duration.ofSeconds(1)));
        assertThrows(StoreUnavailableException.class,
                () -> store.awaitReplication("k", 2, Duration.ofSeconds(1)));
    }

    @Test
    void deleteRetainsTombstoneAndLaterCreateReplacesIt() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.put("k", bytes("v"));
        store.delete("k");
        assertNull(store.get("k"));
        assertEquals(1, store.stats().keys()); // tombstone retained for anti-entropy/GC

        // A later create with the same type replaces the tombstone.
        store.put("k", bytes("v2"));
        assertArrayEquals(bytes("v2"), store.get("k"));

        // A later create with a new type replaces the tombstone as well.
        store.delete("k");
        assertEquals(1, store.incr("k", 1));
        assertEquals(1, store.stats().keys());
    }

    @Test
    void deleteTombstonesCounterAndAllowsTypeChange() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.incr("k", 5);
        assertEquals(5, store.getCounter("k"));

        store.delete("k");
        assertNull(store.get("k"));
        assertEquals(0, store.getCounter("k"));

        // A recreate with a new type (BYTES) replaces the tombstone.
        store.put("k", bytes("v"));
        assertArrayEquals(bytes("v"), store.get("k"));
    }

    @Test
    void deleteTombstonesSetAndAllowsRecreate() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.add("k", bytes("m"));
        assertMembers(store.members("k"), "m");

        store.delete("k");
        assertTrue(store.members("k").isEmpty());
        assertNull(store.get("k"));
        store.removeMember("k", bytes("m")); // no-op on a tombstoned key
        assertTrue(store.members("k").isEmpty());

        // A recreate with a new type (COUNTER) replaces the tombstone.
        assertEquals(1, store.incr("k", 1));
        assertEquals(1, store.getCounter("k"));
    }

    @Test
    void deleteAbsentKeyWritesTombstone() {
        ClusterStore store = store(new TestClock(1_000_000));

        store.delete("never-existed");
        assertNull(store.get("never-existed"));
        assertEquals(1, store.stats().keys()); // tombstone retained

        // A later put is not blocked by the tombstone.
        store.put("never-existed", bytes("v"));
        assertArrayEquals(bytes("v"), store.get("never-existed"));
    }

    @Test
    void incrAndAddPreserveAnExistingDeadline() {
        TestClock clock = new TestClock(1_000_000);
        ClusterStore store = store(clock);

        store.incr("c", 1);
        store.expire("c", Duration.ofMillis(100));
        store.incr("c", 1);
        assertEquals(Duration.ofMillis(100), store.ttl("c"));

        store.add("s", bytes("m"));
        store.expire("s", Duration.ofMillis(100));
        store.add("s", bytes("m2"));
        assertEquals(Duration.ofMillis(100), store.ttl("s"));
    }

    @Test
    void backendGetAllReadsMultipleKeys() {
        TestClock clock = new TestClock(1_000_000);
        StoreOptions options = options();
        StoreBackend backend = new KeyspaceBackend("test-node", options, clock);
        ClusterStore store = new ClusterStore(backend, options);

        store.put("a", bytes("1"));
        store.put("b", bytes("2"));

        List<byte[]> result = backend.getAll(List.of(
                CollectionKeys.plain(bytes("a")),
                CollectionKeys.plain(bytes("b")),
                CollectionKeys.plain(bytes("missing"))));

        assertArrayEquals(bytes("1"), result.get(0));
        assertArrayEquals(bytes("2"), result.get(1));
        assertNull(result.get(2));
    }

    @Test
    void keyLimitThrowsStoreFull() {
        TestClock clock = new TestClock(1_000_000);
        StoreOptions options = StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxKeys(2)
                .build();
        ClusterStore store = new ClusterStore(
                new KeyspaceBackend("test-node", options, clock), options);

        store.put("a", bytes("1"));
        store.put("b", bytes("2"));

        assertThrows(StoreFullException.class, () -> store.put("c", bytes("3")));
    }
}
