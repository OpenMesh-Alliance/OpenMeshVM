package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/**
 * Single-node tests for {@link CrdtList}.
 *
 * <p>A mutable {@link TestClock} stands in for the wall clock; the store is a single
 * {@link KeyspaceBackend}, so every list element and index bucket lives in one keyspace.</p>
 */
class CrdtListTest {

    private static final class TestClock implements LongSupplier {
        private long now;

        TestClock(long startMillis) {
            this.now = startMillis;
        }

        @Override
        public long getAsLong() {
            return now;
        }
    }

    private static StoreOptions options() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static StoreBackend backend(StoreOptions options) {
        return new KeyspaceBackend("test-node", options, new TestClock(1_000_000));
    }

    private static ClusterStore store(StoreOptions options) {
        return new ClusterStore(backend(options), options);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ CrdtList

    @Test
    void addAppendsInOrder() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        assertTrue(list.isEmpty());
        assertEquals(0, list.size());

        assertTrue(list.add("a"));
        assertTrue(list.add("b"));
        assertTrue(list.add("c"));
        assertEquals(3, list.size());
        assertFalse(list.isEmpty());
        assertEquals(List.of("a", "b", "c"), List.copyOf(list));
    }

    @Test
    void prependAndIndexInsertPlaceElementsByPosition() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("b");
        list.add(0, "a");   // prepend -> [a, b]
        list.add(1, "x");   // insert -> [a, x, b]
        assertEquals(List.of("a", "x", "b"), List.copyOf(list));

        list.add(list.size(), "c"); // append via add(i, e) -> [a, x, b, c]
        assertEquals(List.of("a", "x", "b", "c"), List.copyOf(list));
    }

    @Test
    void getSetAndRemoveResolveBySortedSnapshot() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");
        list.add("c");

        assertEquals("a", list.get(0));
        assertEquals("b", list.get(1));
        assertEquals("c", list.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> list.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> list.get(3));

        assertEquals("b", list.set(1, "B"));
        assertEquals("B", list.get(1));
        assertEquals(List.of("a", "B", "c"), List.copyOf(list));

        assertEquals("a", list.remove(0));
        assertEquals(List.of("B", "c"), List.copyOf(list));
        assertEquals("c", list.remove(1));
        assertEquals(List.of("B"), List.copyOf(list));
        assertThrows(IndexOutOfBoundsException.class, () -> list.remove(1));
    }

    @Test
    void sizeContainsIndexOfLastIndexOfAndToArrayAreSnapshotBased() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");
        list.add("a");

        assertEquals(3, list.size());
        assertTrue(list.contains("b"));
        assertFalse(list.contains("z"));
        assertFalse(list.contains(null));

        assertEquals(0, list.indexOf("a"));
        assertEquals(1, list.indexOf("b"));
        assertEquals(-1, list.indexOf("z"));

        assertEquals(2, list.lastIndexOf("a"));
        assertEquals(-1, list.lastIndexOf("z"));

        assertArrayEquals(new Object[] {"a", "b", "a"}, list.toArray());
        assertArrayEquals(new String[] {"a", "b", "a"}, list.toArray(new String[0]));
        String[] padded = list.toArray(new String[5]);
        assertEquals("a", padded[0]);
        assertEquals("b", padded[1]);
        assertEquals("a", padded[2]);
        assertEquals(null, padded[3]);
    }

    @Test
    void iteratorWalksSortedOrderAndSupportsRemove() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");
        list.add("c");

        Iterator<String> it = list.iterator();
        assertTrue(it.hasNext());
        assertEquals("a", it.next());
        it.remove(); // removes "a" from the store
        assertEquals("b", it.next());
        assertEquals("c", it.next());
        assertFalse(it.hasNext());
        assertEquals(List.of("b", "c"), List.copyOf(list));
    }

    @Test
    void listIteratorWalksForwardAndBackward() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");
        list.add("c");

        ListIterator<String> it = list.listIterator();
        assertEquals("a", it.next());
        assertEquals("b", it.next());
        assertEquals("b", it.previous());
        assertTrue(it.hasPrevious());
        assertEquals(1, it.nextIndex());
        assertEquals(0, it.previousIndex());
    }

    @Test
    void oneHundredConsecutivePrependsRemainOrdered() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        for (int i = 0; i < 100; i++) {
            list.add(0, "e" + i);
        }
        assertEquals(100, list.size());
        // Prepending reverses the insertion order.
        for (int i = 0; i < 100; i++) {
            assertEquals("e" + (99 - i), list.get(i));
        }
    }

    @Test
    void subListIsAReadOnlySnapshot() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");
        list.add("c");

        List<String> sub = list.subList(1, 3);
        assertEquals(List.of("b", "c"), sub);

        assertThrows(UnsupportedOperationException.class, () -> sub.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> sub.set(0, "y"));
        assertThrows(UnsupportedOperationException.class, () -> sub.remove(0));

        // A snapshot: later writes to the list do not change the view already returned.
        list.add("d");
        assertEquals(List.of("b", "c"), sub);
    }

    @Test
    void sortThrows() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("b");
        list.add("a");

        assertThrows(UnsupportedOperationException.class,
                () -> list.sort(Comparator.naturalOrder()));
    }

    @Test
    void clearBumpsGenerationAndSecondHandleObservesIt() {
        ClusterStore store = store(options());
        CrdtList<String> first = store.list("coll", Codecs.utf8());
        CrdtList<String> second = store.list("coll", Codecs.utf8());

        first.add("a");
        first.add("b");
        assertEquals(2, first.size());
        assertEquals("a", second.get(0));

        second.clear();

        assertTrue(first.isEmpty());
        assertEquals(0, first.size());
        assertThrows(IndexOutOfBoundsException.class, () -> first.get(0));

        // The collection is reusable after clear; old-generation entries stay invisible.
        first.add("c");
        assertEquals(List.of("c"), List.copyOf(second));
        assertEquals(1, first.size());
    }

    @Test
    void nullElementsThrow() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        assertThrows(NullPointerException.class, () -> list.add(null));
        assertThrows(NullPointerException.class, () -> list.add(0, null));
        assertThrows(NullPointerException.class, () -> list.set(0, null));
    }

    @Test
    void typeConflictThrows() {
        StoreOptions options = options();
        StoreBackend backend = backend(options);
        byte[] collection = bytes("coll");
        // Seed the collection as a MAP, then open it as a list.
        backend.put(CollectionKeys.meta(collection),
                new CollectionMeta(CrdtType.MAP, 0, null, null).encode());
        ClusterStore store = new ClusterStore(backend, options);
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        assertThrows(TypeMismatchException.class, () -> list.add("x"));
        assertThrows(TypeMismatchException.class, () -> list.get(0));
        assertThrows(TypeMismatchException.class, () -> list.size());
        assertThrows(TypeMismatchException.class, () -> list.iterator());
    }

    @Test
    void invalidCollectionNameThrows() {
        ClusterStore store = store(options());
        assertThrows(IllegalArgumentException.class, () -> store.list("", Codecs.utf8()));
        assertThrows(IllegalArgumentException.class,
                () -> store.list("x".repeat(257), Codecs.utf8()));
    }

    @Test
    void metadataHeadAndTailTrackTheBoundaries() {
        StoreOptions options = options();
        StoreBackend backend = backend(options);
        ClusterStore store = new ClusterStore(backend, options);
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        byte[] single = metaHead(backend, "coll");
        assertArrayEquals(single, metaTail(backend, "coll"));

        list.add("b");
        assertTrue(LseqPosition.compare(metaHead(backend, "coll"), metaTail(backend, "coll")) < 0);

        // Removing the head moves the head to the next element's position.
        byte[] headBeforeRemove = metaHead(backend, "coll");
        list.remove(0);
        assertTrue(LseqPosition.compare(headBeforeRemove, metaHead(backend, "coll")) < 0);
        assertArrayEquals(metaHead(backend, "coll"), metaTail(backend, "coll")); // one element left

        // Removing the tail leaves the metadata head/tail cleared for an empty list.
        list.remove(0);
        assertNull(metaHead(backend, "coll"));
        assertNull(metaTail(backend, "coll"));

        // The next append anchors on the cleared tail and becomes both head and tail.
        list.add("z");
        assertArrayEquals(metaHead(backend, "coll"), metaTail(backend, "coll"));
    }

    @Test
    void addAllRemoveAllAndRetainAllAreNonAtomicLoops() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.addAll(List.of("a", "b", "c"));
        assertEquals(List.of("a", "b", "c"), List.copyOf(list));

        list.removeAll(List.of("a", "c"));
        assertEquals(List.of("b"), List.copyOf(list));

        list.addAll(List.of("x", "y"));
        list.retainAll(List.of("b", "y"));
        assertEquals(List.of("b", "y"), List.copyOf(list));
    }

    @Test
    void clearInvalidatesOlderSnapshotIterators() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        list.add("b");

        ListIterator<String> it = list.listIterator();
        assertEquals("a", it.next()); // lastRet = 0

        list.clear(); // generation 0 -> 1
        assertEquals(0, list.size());

        // A stale snapshot iterator must not rewrite the old generation back, which would
        // resurrect every cleared element.
        assertThrows(ConcurrentModificationException.class, it::remove);
        assertThrows(ConcurrentModificationException.class, () -> it.set("x"));
        assertThrows(ConcurrentModificationException.class, () -> it.add("y"));

        // No resurrection: the list is still empty.
        assertEquals(0, list.size());
        assertTrue(list.isEmpty());

        // A fresh iterator observes the empty list.
        assertFalse(list.iterator().hasNext());
    }

    @Test
    void staleIndexMemberIsNotVisible() {
        StoreOptions options = options();
        StoreBackend backend = backend(options);
        ClusterStore store = new ClusterStore(backend, options);
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a"); // live element at position [0x80]

        // Add a stale index member for generation 0 with no backing element entry; it sorts
        // before the live element, so it would be resolved at index 0 if it were visible.
        byte[] stalePosition = new byte[] {(byte) 0x7f};
        byte[] staleId = new byte[16];
        new CollectionIndex(backend, options, bytes("coll"), 0L)
                .add(CollectionKeys.encodeMember(stalePosition, staleId));

        // size(), toArray(), get(), contains(), and the iterator all share one "live member"
        // definition and therefore ignore the stale member.
        assertEquals(1, list.size());
        assertEquals(1, list.toArray().length);
        assertEquals("a", list.get(0));
        assertThrows(IndexOutOfBoundsException.class, () -> list.get(1));
        assertFalse(list.isEmpty());
        assertTrue(list.contains("a"));
        assertFalse(list.contains("z"));
        assertEquals(0, list.indexOf("a"));
        assertEquals(0, list.lastIndexOf("a"));
        assertEquals(List.of("a"), List.copyOf(list));

        Iterator<String> it = list.iterator();
        assertEquals("a", it.next());
        assertFalse(it.hasNext());
    }

    @Test
    void iteratorAddRejectsNull() {
        ClusterStore store = store(options());
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        list.add("a");
        ListIterator<String> it = list.listIterator();
        assertThrows(NullPointerException.class, () -> it.add(null));
    }

    @Test
    void addIntElementRejectsBadIndexWithoutCreatingMeta() {
        StoreOptions options = options();
        StoreBackend backend = backend(options);
        ClusterStore store = new ClusterStore(backend, options);
        CrdtList<String> list = store.list("coll", Codecs.utf8());

        assertThrows(IndexOutOfBoundsException.class, () -> list.add(5, "x"));
        // The failed insert must not have created the collection metadata.
        assertNull(backend.get(CollectionKeys.meta(bytes("coll"))));
    }

    private static byte[] metaHead(StoreBackend backend, String coll) {
        byte[] metaBytes = backend.get(CollectionKeys.meta(bytes(coll)));
        return metaBytes == null ? null : CollectionMeta.decode(metaBytes).head();
    }

    private static byte[] metaTail(StoreBackend backend, String coll) {
        byte[] metaBytes = backend.get(CollectionKeys.meta(bytes(coll)));
        return metaBytes == null ? null : CollectionMeta.decode(metaBytes).tail();
    }
}
