package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;

/**
 * A distributed list whose elements are individually sharded CRDT entries.
 *
 * <p>A {@code CrdtList} is a handle on a logical collection named by one user key, not a single
 * store entry. Every element is a {@code BYTES} entry keyed by {@code (collection, generation,
 * position, id)}, where {@code position} is a sortable fractional index (see
 * {@link LseqPosition}) and {@code id} is a stable per-element tie-break for elements that share
 * a position; a metadata entry holds the collection's {@link CrdtType#LIST} type, its
 * generation, and its head/tail position hints; an OR-Set index over a fixed number of buckets
 * (see {@link StoreOptions#indexBuckets()}) serves {@link #size()} and iteration without a full
 * keyspace scan.</p>
 *
 * <p>Semantics follow {@link List}, with these documented limits:</p>
 *
 * <ul>
 *   <li>{@link #add(Object)} appends after the tail position; {@link #add(int, Object)} resolves a
 *       sorted snapshot and inserts between the neighbouring positions, updating the head/tail
 *       hints when the insert lands at an end. {@link #get(int)}, {@link #set(int, Object)}, and
 *       {@link #remove(int)} resolve {@code i} against a sorted snapshot of {@code (position,
 *       id)}.</li>
 *   <li>{@link #size()}, {@link #isEmpty()}, {@link #contains(Object)}, {@link #indexOf(Object)},
 *       {@link #lastIndexOf(Object)}, and {@link #toArray()} operate on a snapshot built from the
 *       index and live entries. {@link #iterator()} and {@link #listIterator()} materialize one
 *       sorted snapshot and never re-read the index per element.</li>
 *   <li>{@link #subList(int, int)} returns a read-only snapshot view; mutating through it throws
 *       {@link UnsupportedOperationException}. {@link #sort(Comparator)} throws
 *       {@link UnsupportedOperationException} because a cluster-wide reorder cannot be atomic.
 *       {@link #addAll}, {@link #removeAll}, and {@link #retainAll} are non-atomic loops.</li>
 *   <li>{@link #clear} bumps the generation in the metadata entry, making every
 *       previous-generation entry invisible in O(1) without deleting them. Old entries are
 *       reclaimed later by a background sweep.</li>
 * </ul>
 *
 * <p>{@code null} elements are rejected. A collection whose metadata type is not
 * {@link CrdtType#LIST} (for example a {@code CrdtMap} created first) throws
 * {@link TypeMismatchException}. Invalid collection names are rejected by {@link CollectionKeys}
 * bounds.</p>
 *
 * <p>A handle is stateless between calls: it re-reads the metadata generation at the start of
 * every operation, so a {@code clear()} performed through one handle is immediately observed by
 * another handle on the same node. Instances are created by {@link ClusterStore}, not user code;
 * the constructor is therefore package-private.</p>
 *
 * @param <E> the element type
 */
public class CrdtList<E> extends AbstractList<E> implements List<E> {

    /** Longest accepted collection name, in UTF-8 bytes. */
    static final int MAX_KEY_BYTES = ClusterStore.MAX_KEY_BYTES;

    private final StoreBackend backend;
    private final StoreOptions options;
    private final byte[] collection;
    private final long initialGeneration;
    private final ValueCodec<E> codec;
    private final byte[] metaKey;

    CrdtList(StoreBackend backend, String collection, long generation,
            ValueCodec<E> codec, StoreOptions options) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.options = Objects.requireNonNull(options, "options");
        this.collection = encodeCollection(collection);
        this.initialGeneration = generation;
        this.codec = Objects.requireNonNull(codec, "codec");
        this.metaKey = CollectionKeys.meta(this.collection);
    }

    /**
     * Appends {@code element} after the current tail position and returns {@code true}.
     *
     * @throws NullPointerException if {@code element} is {@code null}
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public boolean add(E element) {
        Objects.requireNonNull(element, "element");
        byte[] encoded = encodeValue(element);
        CollectionMeta meta = ensureMeta();
        byte[] position = meta.tail() == null
                ? LseqPosition.initial()
                : LseqPosition.between(meta.tail(), null);
        byte[] head = meta.head() == null ? position : meta.head();
        writeElement(meta.generation(), position, newId(), encoded, head, position);
        return true;
    }

    /**
     * Inserts {@code element} at {@code index}, between the neighbouring positions.
     *
     * @throws NullPointerException if {@code element} is {@code null}
     * @throws IndexOutOfBoundsException if {@code index} is negative or greater than {@link #size()}
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public void add(int index, E element) {
        Objects.requireNonNull(element, "element");
        byte[] encoded = encodeValue(element);
        long generation = currentGeneration();
        List<Identity> identities = liveIdentities(generation);
        if (index < 0 || index > identities.size()) {
            throw new IndexOutOfBoundsException("index: " + index + ", size: " + identities.size());
        }
        CollectionMeta meta = ensureMeta();
        byte[] left = index == 0 ? null : identities.get(index - 1).position();
        byte[] right = index == identities.size() ? null : identities.get(index).position();
        byte[] position = LseqPosition.between(left, right);
        byte[] head = index == 0 ? position : meta.head();
        byte[] tail = index == identities.size() ? position : meta.tail();
        writeElement(generation, position, newId(), encoded, head, tail);
    }

    /**
     * Returns the element at {@code index}, resolving it against a sorted snapshot.
     *
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public E get(int index) {
        long generation = currentGeneration();
        List<Identity> identities = liveIdentities(generation);
        Objects.checkIndex(index, identities.size());
        Identity identity = identities.get(index);
        byte[] value = backend.get(elementKey(generation, identity));
        return decode(value);
    }

    /**
     * Replaces the element at {@code index} with {@code element} and returns the previous value.
     * The element keeps its identity, so its position in the list does not change.
     *
     * @throws NullPointerException if {@code element} is {@code null}
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public E set(int index, E element) {
        Objects.requireNonNull(element, "element");
        byte[] encoded = encodeValue(element);
        long generation = currentGeneration();
        List<Identity> identities = liveIdentities(generation);
        Objects.checkIndex(index, identities.size());
        Identity identity = identities.get(index);
        byte[] key = elementKey(generation, identity);
        byte[] previous = backend.get(key);
        backend.put(key, encoded);
        return decode(previous);
    }

    /**
     * Tombstones the element at {@code index}, removes its index member, refreshes the head/tail
     * hints, and returns the previous value.
     *
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public E remove(int index) {
        long generation = currentGeneration();
        List<Identity> identities = liveIdentities(generation);
        Objects.checkIndex(index, identities.size());
        Identity identity = identities.get(index);
        byte[] previous = backend.get(elementKey(generation, identity));
        removeIdentity(generation, identity);
        return decode(previous);
    }

    /** Returns the number of live elements, read from the index. */
    @Override
    public int size() {
        return liveIdentities(currentGeneration()).size();
    }

    /** Returns whether the collection has no live elements. */
    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    /**
     * Bumps the generation in the metadata entry, making every previous-generation element
     * invisible without deleting it. Old entries are reclaimed later by a background sweep.
     *
     * @throws TypeMismatchException if the collection is not a {@code LIST}
     */
    @Override
    public void clear() {
        long current = ensureMeta().generation();
        backend.put(metaKey, new CollectionMeta(CrdtType.LIST, current + 1, null, null).encode());
    }

    @Override
    public boolean contains(Object o) {
        return valuesSnapshot().contains(o);
    }

    @Override
    public int indexOf(Object o) {
        return valuesSnapshot().indexOf(o);
    }

    @Override
    public int lastIndexOf(Object o) {
        return valuesSnapshot().lastIndexOf(o);
    }

    @Override
    public Object[] toArray() {
        return valuesSnapshot().toArray();
    }

    @Override
    public <T> T[] toArray(T[] a) {
        return valuesSnapshot().toArray(a);
    }

    /**
     * Returns a snapshot iterator over the sorted live elements. The snapshot is materialized
     * once; the iterator supports {@link Iterator#remove()}, which deletes the element from the
     * store.
     */
    @Override
    public Iterator<E> iterator() {
        return listIterator(0);
    }

    /** Returns a snapshot {@link ListIterator} starting at the first element. */
    @Override
    public ListIterator<E> listIterator() {
        return listIterator(0);
    }

    /**
     * Returns a snapshot {@link ListIterator} starting at {@code index}. One sorted snapshot is
     * materialized up front; it is not re-read per element.
     *
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     */
    @Override
    public ListIterator<E> listIterator(int index) {
        long generation = currentGeneration();
        List<Identity> identities = liveIdentities(generation);
        if (index < 0 || index > identities.size()) {
            throw new IndexOutOfBoundsException("index: " + index + ", size: " + identities.size());
        }
        List<E> values = new ArrayList<>(identities.size());
        for (Identity identity : identities) {
            values.add(decode(backend.get(elementKey(generation, identity))));
        }
        return new SnapshotListIterator(generation, identities, values, index);
    }

    /**
     * Returns a read-only snapshot view of the range {@code [fromIndex, toIndex)}. Mutating
     * through the returned list throws {@link UnsupportedOperationException}.
     *
     * @throws IndexOutOfBoundsException if the range is out of bounds
     * @throws IllegalArgumentException if {@code fromIndex > toIndex}
     */
    @Override
    public List<E> subList(int fromIndex, int toIndex) {
        List<E> snapshot = new ArrayList<>(valuesSnapshot());
        return Collections.unmodifiableList(snapshot.subList(fromIndex, toIndex));
    }

    /**
     * Rejected: a cluster-wide reorder cannot be atomic. Rebuild the list instead.
     *
     * @throws UnsupportedOperationException always
     */
    @Override
    public void sort(Comparator<? super E> c) {
        throw new UnsupportedOperationException(
                "sort is not supported: a cluster-wide reorder cannot be atomic; rebuild the list");
    }

    // ------------------------------------------------------------------ internals

    /** One element's identity: its sortable position and its stable tie-break id. */
    private record Identity(byte[] position, byte[] id) {
    }

    private static final Comparator<Identity> BY_POSITION_THEN_ID = (a, b) -> {
        int byPosition = LseqPosition.compare(a.position(), b.position());
        return byPosition != 0 ? byPosition : Arrays.compareUnsigned(a.id(), b.id());
    };

    /** A stable, effectively-unique id for a new element (a fresh random 128-bit UUID). */
    private static byte[] newId() {
        UUID uuid = UUID.randomUUID();
        return ByteBuffer.allocate(Long.BYTES * 2)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    /** Writes the element entry, adds the index member, and stores the new head/tail hints. */
    private void writeElement(long generation, byte[] position, byte[] id, byte[] encoded,
            byte[] head, byte[] tail) {
        backend.put(elementKey(generation, position, id), encoded);
        index(generation).add(CollectionKeys.encodeMember(position, id));
        backend.put(metaKey, new CollectionMeta(CrdtType.LIST, generation, head, tail).encode());
    }

    /** Tombstones the element, removes its index member, and refreshes the head/tail hints. */
    private void removeIdentity(long generation, Identity identity) {
        backend.delete(elementKey(generation, identity));
        index(generation).remove(CollectionKeys.encodeMember(identity.position(), identity.id()));
        refreshHeadTail(generation);
    }

    /** Recomputes head/tail from the remaining sorted live members, so the next add finds the edge. */
    private void refreshHeadTail(long generation) {
        List<Identity> remaining = liveIdentities(generation);
        byte[] head = remaining.isEmpty() ? null : remaining.get(0).position();
        byte[] tail = remaining.isEmpty() ? null : remaining.get(remaining.size() - 1).position();
        backend.put(metaKey, new CollectionMeta(CrdtType.LIST, generation, head, tail).encode());
    }

    /** Returns the sorted member identities of the current generation, including stale members. */
    private List<Identity> sortedIdentities(long generation) {
        List<byte[]> members = index(generation).members();
        List<Identity> identities = new ArrayList<>(members.size());
        for (byte[] member : members) {
            byte[][] decoded = CollectionKeys.decodeMember(member);
            identities.add(new Identity(decoded[0], decoded[1]));
        }
        identities.sort(BY_POSITION_THEN_ID);
        return identities;
    }

    /**
     * Returns the sorted identities whose element entry is currently present, filtering out stale
     * index members whose element has been tombstoned or never written. This is the single "live
     * member" definition shared by {@link #get}, {@link #size}, {@link #toArray}, iteration, and
     * the other snapshot operations, so {@code size()} always equals {@code toArray().length} and
     * {@code get(i)} never yields {@code null} at a valid index.
     */
    private List<Identity> liveIdentities(long generation) {
        List<Identity> identities = sortedIdentities(generation);
        List<Identity> live = new ArrayList<>(identities.size());
        for (Identity identity : identities) {
            if (backend.get(elementKey(generation, identity)) != null) {
                live.add(identity);
            }
        }
        return live;
    }

    /** Materializes a fresh list of live values in sorted order. */
    private List<E> valuesSnapshot() {
        long generation = currentGeneration();
        List<E> values = new ArrayList<>();
        for (Identity identity : liveIdentities(generation)) {
            values.add(decode(backend.get(elementKey(generation, identity))));
        }
        return values;
    }

    private byte[] elementKey(long generation, Identity identity) {
        return elementKey(generation, identity.position(), identity.id());
    }

    private byte[] elementKey(long generation, byte[] position, byte[] id) {
        return CollectionKeys.listElement(collection, generation, position, id);
    }

    private CollectionIndex index(long generation) {
        return new CollectionIndex(backend, options, collection, generation);
    }

    /** Reads the metadata generation, defaulting to the initial generation when absent. */
    private long currentGeneration() {
        CollectionMeta meta = readMeta();
        return meta == null ? initialGeneration : meta.generation();
    }

    /** Reads the metadata, creating a LIST metadata entry when absent. */
    private CollectionMeta ensureMeta() {
        CollectionMeta meta = readMeta();
        if (meta == null) {
            CollectionMeta created = new CollectionMeta(CrdtType.LIST, initialGeneration, null, null);
            backend.put(metaKey, created.encode());
            return created;
        }
        return meta;
    }

    private CollectionMeta readMeta() {
        byte[] metaBytes = backend.get(metaKey);
        if (metaBytes == null) {
            return null;
        }
        CollectionMeta meta = CollectionMeta.decode(metaBytes);
        requireListType(meta);
        return meta;
    }

    private static void requireListType(CollectionMeta meta) {
        if (meta.type() != CrdtType.LIST) {
            throw new TypeMismatchException("collection is a " + meta.type() + ", not a LIST");
        }
    }

    private byte[] encodeValue(E value) {
        Objects.requireNonNull(value, "value");
        byte[] bytes = codec.encode(value);
        if (bytes.length > options.maxValueBytes()) {
            throw new IllegalArgumentException(
                    "value must be at most " + options.maxValueBytes() + " bytes, got "
                            + bytes.length);
        }
        return bytes;
    }

    private E decode(byte[] value) {
        return value == null ? null : codec.decode(value);
    }

    private static byte[] encodeCollection(String collection) {
        Objects.requireNonNull(collection, "collection");
        byte[] bytes = collection.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "collection must be 1.." + MAX_KEY_BYTES + " UTF-8 bytes, got " + bytes.length);
        }
        return bytes;
    }

    /** A snapshot {@link ListIterator} over one sorted materialization of the live elements. */
    private final class SnapshotListIterator implements ListIterator<E> {

        private final long generation;
        private final List<Identity> identities;
        private final List<E> values;
        private int cursor;
        private int lastRet = -1;

        SnapshotListIterator(long generation, List<Identity> identities, List<E> values,
                int index) {
            this.generation = generation;
            this.identities = new ArrayList<>(identities);
            this.values = new ArrayList<>(values);
            this.cursor = index;
        }

        @Override
        public boolean hasNext() {
            return cursor < identities.size();
        }

        @Override
        public boolean hasPrevious() {
            return cursor > 0;
        }

        @Override
        public int nextIndex() {
            return cursor;
        }

        @Override
        public int previousIndex() {
            return cursor - 1;
        }

        @Override
        public E next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            E value = values.get(cursor);
            lastRet = cursor;
            cursor++;
            return value;
        }

        @Override
        public E previous() {
            if (!hasPrevious()) {
                throw new NoSuchElementException();
            }
            int i = cursor - 1;
            E value = values.get(i);
            lastRet = i;
            cursor = i;
            return value;
        }

        @Override
        public void remove() {
            if (lastRet < 0) {
                throw new IllegalStateException();
            }
            checkGeneration();
            CrdtList.this.removeIdentity(generation, identities.get(lastRet));
            identities.remove(lastRet);
            values.remove(lastRet);
            cursor = lastRet;
            lastRet = -1;
        }

        @Override
        public void set(E element) {
            if (lastRet < 0) {
                throw new IllegalStateException();
            }
            checkGeneration();
            Identity identity = identities.get(lastRet);
            backend.put(elementKey(generation, identity), encodeValue(element));
            values.set(lastRet, element);
        }

        @Override
        public void add(E element) {
            Objects.requireNonNull(element, "element");
            checkGeneration();
            List<Identity> remaining = identities;
            byte[] left = cursor == 0 ? null : remaining.get(cursor - 1).position();
            byte[] right = cursor == remaining.size() ? null : remaining.get(cursor).position();
            byte[] position = LseqPosition.between(left, right);
            byte[] id = newId();
            byte[] head = cursor == 0 ? position : readHead();
            byte[] tail = cursor == remaining.size() ? position : readTail();
            writeElement(generation, position, id, encodeValue(element), head, tail);
            identities.add(cursor, new Identity(position, id));
            values.add(cursor, element);
            cursor++;
            lastRet = -1;
        }

        /**
         * Guards mutations against a generation bump since the iterator snapshot was taken. A
         * {@code clear()} after construction would otherwise let a stale mutation rewrite the
         * metadata generation back, resurrecting every cleared element.
         */
        private void checkGeneration() {
            if (generation != CrdtList.this.currentGeneration()) {
                throw new ConcurrentModificationException(
                        "collection generation changed since the iterator snapshot");
            }
        }

        private byte[] readHead() {
            CollectionMeta meta = readMeta();
            return meta == null ? null : meta.head();
        }

        private byte[] readTail() {
            CollectionMeta meta = readMeta();
            return meta == null ? null : meta.tail();
        }
    }
}
