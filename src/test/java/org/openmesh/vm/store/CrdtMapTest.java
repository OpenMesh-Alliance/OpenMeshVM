package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Single-node tests for {@link CollectionIndex} and {@link CrdtMap}.
 *
 * <p>A mutable {@link TestClock} stands in for the wall clock; the store is a single
 * {@link KeyspaceBackend}, so every map field and index bucket lives in one keyspace.</p>
 */
class CrdtMapTest {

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

    private static StoreOptions smallIndexOptions() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .indexBuckets(4)
                .build();
    }

    private static ClusterStore store(StoreOptions options) {
        return new ClusterStore(new KeyspaceBackend("test-node", options, new TestClock(1_000_000)),
                options);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static Set<String> memberSet(List<byte[]> members) {
        return members.stream()
                .map(m -> new String(m, StandardCharsets.UTF_8))
                .collect(Collectors.toCollection(HashSet::new));
    }

    private static Set<String> keySet(Set<String> keys) {
        return new HashSet<>(keys);
    }

    // ------------------------------------------------------------------ CollectionIndex

    @Test
    void collectionIndexAddRemoveSizeAndMembersAcrossBuckets() {
        StoreOptions options = smallIndexOptions();
        StoreBackend backend = new KeyspaceBackend("test-node", options, new TestClock(1_000_000));
        CollectionIndex index = new CollectionIndex(backend, options, bytes("coll"), 0);

        index.add(bytes("a"));
        index.add(bytes("b"));
        index.add(bytes("c"));
        assertEquals(3, index.size());
        assertEquals(Set.of("a", "b", "c"), memberSet(index.members()));

        // duplicate add is idempotent
        index.add(bytes("a"));
        assertEquals(3, index.size());
        assertEquals(Set.of("a", "b", "c"), memberSet(index.members()));

        index.remove(bytes("b"));
        assertEquals(2, index.size());
        assertEquals(Set.of("a", "c"), memberSet(index.members()));

        // remove of an unobserved member is a no-op for the set
        index.remove(bytes("never-added"));
        assertEquals(2, index.size());
        assertEquals(Set.of("a", "c"), memberSet(index.members()));
    }

    @Test
    void collectionIndexMembersSpanBucketsDeterministically() {
        StoreOptions options = smallIndexOptions();
        StoreBackend backend = new KeyspaceBackend("test-node", options, new TestClock(1_000_000));
        CollectionIndex index = new CollectionIndex(backend, options, bytes("coll"), 0);

        // Enough distinct members that, with 4 buckets, more than one bucket is non-empty.
        for (int i = 0; i < 32; i++) {
            index.add(bytes("member-" + i));
        }
        assertEquals(32, index.size());
        assertEquals(32, index.members().size());

        // Each bucket key is a SET holding the members whose hash lands there; union across all
        // buckets equals the full membership.
        assertEquals(32, memberSet(index.members()).size());
    }

    // ------------------------------------------------------------------ CrdtMap

    @Test
    void putGetRemoveContainsKeySizeIsEmpty() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        assertTrue(map.isEmpty());
        assertEquals(0, map.size());

        assertNull(map.put("name", "Ada"));
        assertEquals("Ada", map.get("name"));
        assertTrue(map.containsKey("name"));
        assertFalse(map.containsKey("missing"));
        assertFalse(map.isEmpty());
        assertEquals(1, map.size());

        assertEquals("Ada", map.put("name", "Grace"));
        assertEquals("Grace", map.get("name"));
        assertEquals(1, map.size());

        assertEquals("Grace", map.remove("name"));
        assertNull(map.get("name"));
        assertFalse(map.containsKey("name"));
        assertNull(map.remove("name")); // removing an absent field is a no-op returning null
        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
    }

    @Test
    void entrySetIsASnapshotUnaffectedByLaterWrites() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        map.put("a", "1");
        map.put("b", "2");

        Set<Map.Entry<String, String>> snapshot = map.entrySet();
        assertEquals(2, snapshot.size());

        map.put("c", "3");
        map.remove("a");

        assertEquals(2, snapshot.size()); // snapshot unchanged by later writes
        assertEquals(2, map.entrySet().size()); // a fresh snapshot reflects current state
        assertTrue(map.entrySet().stream().anyMatch(e -> e.getKey().equals("b")));
        assertTrue(map.entrySet().stream().anyMatch(e -> e.getKey().equals("c")));
        assertFalse(map.entrySet().stream().anyMatch(e -> e.getKey().equals("a")));
    }

    @Test
    void keySetAndValuesFollowTheSnapshot() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        map.put("a", "1");
        map.put("b", "2");

        Set<String> keys = map.keySet();
        Collection<String> values = map.values();
        assertEquals(Set.of("a", "b"), keySet(keys));
        assertEquals(Set.of("1", "2"), new HashSet<>(values));

        map.put("c", "3");

        assertEquals(Set.of("a", "b"), keySet(keys)); // snapshot
        assertEquals(Set.of("1", "2"), new HashSet<>(values)); // snapshot
        assertEquals(Set.of("a", "b", "c"), map.keySet()); // fresh snapshot
    }

    @Test
    void putIfAbsentReplaceComputeAndMerge() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        map.put("a", "1");

        assertEquals("1", map.putIfAbsent("a", "9"));
        assertEquals("1", map.get("a"));
        assertNull(map.putIfAbsent("b", "2"));
        assertEquals("2", map.get("b"));

        assertEquals("1", map.replace("a", "10"));
        assertEquals("10", map.get("a"));
        assertNull(map.replace("missing", "x"));
        assertFalse(map.containsKey("missing"));

        map.compute("visits", (k, v) -> v == null ? "1" : String.valueOf(Long.parseLong(v) + 1));
        assertEquals("1", map.get("visits"));
        map.compute("visits", (k, v) -> String.valueOf(Long.parseLong(v) + 1));
        assertEquals("2", map.get("visits"));
        map.compute("visits", (k, v) -> null);
        assertFalse(map.containsKey("visits"));

        map.merge("k", "1", (old, nv) -> old + nv);
        assertEquals("1", map.get("k"));
        map.merge("k", "2", (old, nv) -> old + nv);
        assertEquals("12", map.get("k"));
        map.merge("k", "x", (old, nv) -> null);
        assertFalse(map.containsKey("k"));
    }

    @Test
    void clearBumpsGenerationAndSecondHandleObservesIt() {
        ClusterStore store = store(options());
        CrdtMap<String, String> first = store.map("coll", Codecs.utf8());
        CrdtMap<String, String> second = store.map("coll", Codecs.utf8());

        first.put("k1", "v1");
        first.put("k2", "v2");
        assertEquals(2, first.size());
        assertEquals("v1", second.get("k1")); // second handle reads the same state

        second.clear();

        // The first handle re-reads the generation and sees the cleared collection.
        assertTrue(first.isEmpty());
        assertEquals(0, first.size());
        assertNull(first.get("k1"));
        assertNull(first.get("k2"));
        assertFalse(first.containsKey("k1"));

        // The collection is reusable after clear.
        first.put("k3", "v3");
        assertEquals("v3", second.get("k3"));
        assertEquals(1, first.size());
        assertNull(first.get("k1")); // old-generation entry stays invisible
    }

    @Test
    void nullKeyAndValueThrow() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        assertThrows(NullPointerException.class, () -> map.put(null, "v"));
        assertThrows(NullPointerException.class, () -> map.put("k", null));
        assertThrows(NullPointerException.class, () -> map.get(null));
        assertThrows(NullPointerException.class, () -> map.remove(null));
        assertThrows(NullPointerException.class, () -> map.containsKey(null));
    }

    @Test
    void typeConflictThrows() {
        StoreOptions options = options();
        StoreBackend backend = new KeyspaceBackend("test-node", options, new TestClock(1_000_000));
        byte[] collection = bytes("coll");
        // Seed the collection as a LIST, then open it as a map.
        backend.put(CollectionKeys.meta(collection),
                new CollectionMeta(CrdtType.LIST, 0, null, null).encode());
        ClusterStore store = new ClusterStore(backend, options);
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        assertThrows(TypeMismatchException.class, () -> map.put("k", "v"));
        assertThrows(TypeMismatchException.class, () -> map.get("k"));
        assertThrows(TypeMismatchException.class, () -> map.size());
        assertThrows(TypeMismatchException.class, () -> map.entrySet());
    }

    @Test
    void putAllIsANonAtomicLoop() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        map.putAll(Map.of("a", "1", "b", "2", "c", "3"));
        assertEquals(3, map.size());
        assertEquals("2", map.get("b"));
    }

    @Test
    void equalsHashCodeAndToStringUseASnapshot() {
        ClusterStore store = store(options());
        CrdtMap<String, String> map = store.map("coll", Codecs.utf8());

        map.put("a", "1");
        map.put("b", "2");

        assertEquals(Map.of("a", "1", "b", "2"), map);
        assertEquals(Map.of("a", "1", "b", "2").hashCode(), map.hashCode());
        assertTrue(map.toString().contains("a"));
        assertTrue(map.toString().contains("b"));
    }

    @Test
    void invalidCollectionNameThrows() {
        ClusterStore store = store(options());
        assertThrows(IllegalArgumentException.class, () -> store.map("", Codecs.utf8()));
        assertThrows(IllegalArgumentException.class,
                () -> store.map("x".repeat(257), Codecs.utf8()));
    }

    @Test
    void mapWithExplicitKeyCodec() {
        ClusterStore store = store(options());
        CrdtMap<Long, String> map = store.map("longs", Codecs.longKeys(), Codecs.utf8());

        map.put(1L, "one");
        map.put(2L, "two");
        assertEquals("one", map.get(1L));
        assertEquals(2, map.size());
        assertTrue(map.keySet().containsAll(Set.of(1L, 2L)));
    }
}
