package org.openmesh.vm.store;

import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A distributed map whose fields are individually sharded CRDT entries.
 *
 * <p>A {@code CrdtMap} is a handle on a logical collection named by one user key, not a single
 * store entry. Every field is a {@code BYTES} entry keyed by {@code (collection, generation,
 * field)} and is independently replicated; a metadata entry holds the collection's
 * {@link CrdtType#MAP} type and its current generation; an OR-Set index over a fixed number of
 * buckets (see {@link StoreOptions#indexBuckets()}) serves {@link #size()} and iteration without
 * a full keyspace scan.</p>
 *
 * <p>Semantics follow {@link Map}, with these documented limits:</p>
 *
 * <ul>
 *   <li>{@link #put} writes one entry and one index member and returns the previous value (one
 *       extra read). {@link #remove} tombstones the entry and removes the index member.
 *       {@link #get} and {@link #containsKey} read the field entry directly.</li>
 *   <li>{@link #keySet()}, {@link #values()}, and {@link #entrySet()} return
 *       <strong>snapshots</strong> materialized from the index and live entries; later writes do
 *       not change a snapshot already returned. {@link #equals}, {@link #hashCode}, and
 *       {@link #toString} operate on a snapshot.</li>
 *   <li>{@link #putAll} is a non-atomic loop over {@link #put}. {@link #clear} bumps the
 *       generation in the metadata entry, making all previous-generation entries invisible in
 *       O(1) without deleting them.</li>
 *   <li>{@link #putIfAbsent}, {@link #replace}, and the {@code compute*}/{@code merge} methods
 *       use the {@link Map} defaults over {@link #get}, {@link #put}, and {@link #remove}; they
 *       are atomic only on this single node, never cluster-atomic across replicas.</li>
 * </ul>
 *
 * <p>{@code null} keys and values are rejected. A collection whose metadata type is not
 * {@link CrdtType#MAP} (for example a {@code CrdtList} created first) throws
 * {@link TypeMismatchException}. Invalid collection names and fields are rejected by
 * {@link CollectionKeys} bounds.</p>
 *
 * <p>A handle is stateless between calls: it re-reads the metadata generation at the start of
 * every operation, so a {@code clear()} performed through one handle is immediately observed by
 * another handle on the same node. Instances are created by {@link ClusterStore}, not user code;
 * the constructor is therefore package-private.</p>
 *
 * @param <K> the field key type
 * @param <V> the field value type
 */
public class CrdtMap<K, V> extends AbstractMap<K, V> {

    /** Longest accepted collection name, in UTF-8 bytes. */
    static final int MAX_KEY_BYTES = ClusterStore.MAX_KEY_BYTES;

    private final StoreBackend backend;
    private final StoreOptions options;
    private final byte[] collection;
    private final long initialGeneration;
    private final KeyCodec<K> keys;
    private final ValueCodec<V> codec;
    private final byte[] metaKey;

    CrdtMap(StoreBackend backend, String collection, long generation,
            KeyCodec<K> keys, ValueCodec<V> codec, StoreOptions options) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.options = Objects.requireNonNull(options, "options");
        this.collection = encodeCollection(collection);
        this.initialGeneration = generation;
        this.keys = Objects.requireNonNull(keys, "keys");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.metaKey = CollectionKeys.meta(this.collection);
    }

    /**
     * Writes {@code value} for {@code key}, adds the index member, and returns the previous
     * value, or {@code null} when the field was absent.
     *
     * @throws NullPointerException if {@code key} or {@code value} is {@code null}
     * @throws TypeMismatchException if the collection is not a {@code MAP}
     */
    @Override
    public V put(K key, V value) {
        Objects.requireNonNull(key, "key");
        byte[] field = encodeField(key);
        byte[] encoded = encodeValue(value);
        long generation = ensureMeta();
        byte[] entryKey = CollectionKeys.mapEntry(collection, generation, field);
        byte[] previous = backend.get(entryKey);
        backend.put(entryKey, encoded);
        index(generation).add(field);
        return decode(previous);
    }

    /**
     * Returns the value for {@code key}, or {@code null} when the field is absent.
     *
     * @throws NullPointerException if {@code key} is {@code null}
     * @throws TypeMismatchException if the collection is not a {@code MAP}
     */
    @Override
    public V get(Object key) {
        byte[] field = encodeField(key);
        byte[] value = backend.get(CollectionKeys.mapEntry(collection, currentGeneration(), field));
        return decode(value);
    }

    /**
     * Tombstones the entry for {@code key}, removes the index member, and returns the previous
     * value, or {@code null} when the field was absent.
     *
     * @throws NullPointerException if {@code key} is {@code null}
     * @throws TypeMismatchException if the collection is not a {@code MAP}
     */
    @Override
    public V remove(Object key) {
        byte[] field = encodeField(key);
        long generation = currentGeneration();
        byte[] entryKey = CollectionKeys.mapEntry(collection, generation, field);
        byte[] previous = backend.get(entryKey);
        backend.delete(entryKey);
        index(generation).remove(field);
        return decode(previous);
    }

    /**
     * Returns whether {@code key} maps to a live value. A tombstoned or absent field is
     * {@code false}.
     *
     * @throws NullPointerException if {@code key} is {@code null}
     * @throws TypeMismatchException if the collection is not a {@code MAP}
     */
    @Override
    public boolean containsKey(Object key) {
        return get(key) != null;
    }

    /** Returns the number of live fields, read from the index. */
    @Override
    public int size() {
        return index(currentGeneration()).size();
    }

    /** Returns whether the collection has no live fields. */
    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    /**
     * Bumps the generation in the metadata entry, making every previous-generation entry
     * invisible without deleting it. Old entries are reclaimed later by a background sweep.
     *
     * @throws TypeMismatchException if the collection is not a {@code MAP}
     */
    @Override
    public void clear() {
        long current = ensureMeta();
        long next = current + 1;
        backend.put(metaKey, new CollectionMeta(CrdtType.MAP, next, null, null).encode());
    }

    /**
     * Returns a snapshot of the map's entries. The returned set is unmodifiable and reflects the
     * collection's state at call time; later writes do not change it.
     */
    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return Collections.unmodifiableMap(snapshot()).entrySet();
    }

    /** Returns a snapshot of the map's keys, unaffected by later writes. */
    @Override
    public Set<K> keySet() {
        return Collections.unmodifiableMap(snapshot()).keySet();
    }

    /** Returns a snapshot of the map's values, unaffected by later writes. */
    @Override
    public Collection<V> values() {
        return Collections.unmodifiableMap(snapshot()).values();
    }

    /** Materializes a fresh {@link LinkedHashMap} snapshot from the index and live entries. */
    private Map<K, V> snapshot() {
        long generation = currentGeneration();
        LinkedHashMap<K, V> snapshot = new LinkedHashMap<>();
        for (byte[] field : index(generation).members()) {
            byte[] value = backend.get(CollectionKeys.mapEntry(collection, generation, field));
            if (value != null) {
                snapshot.put(keys.decode(field), codec.decode(value));
            }
        }
        return snapshot;
    }

    private CollectionIndex index(long generation) {
        return new CollectionIndex(backend, options, collection, generation);
    }

    /** Reads the metadata generation, defaulting to the initial generation when absent. */
    private long currentGeneration() {
        CollectionMeta meta = readMeta();
        return meta == null ? initialGeneration : meta.generation();
    }

    /** Reads the metadata generation, creating the metadata entry when absent. */
    private long ensureMeta() {
        CollectionMeta meta = readMeta();
        if (meta == null) {
            backend.put(metaKey, new CollectionMeta(CrdtType.MAP, initialGeneration, null, null).encode());
            return initialGeneration;
        }
        return meta.generation();
    }

    private CollectionMeta readMeta() {
        byte[] metaBytes = backend.get(metaKey);
        if (metaBytes == null) {
            return null;
        }
        CollectionMeta meta = CollectionMeta.decode(metaBytes);
        requireMapType(meta);
        return meta;
    }

    private static void requireMapType(CollectionMeta meta) {
        if (meta.type() != CrdtType.MAP) {
            throw new TypeMismatchException("collection is a " + meta.type() + ", not a MAP");
        }
    }

    @SuppressWarnings("unchecked")
    private byte[] encodeField(Object key) {
        Objects.requireNonNull(key, "key");
        return keys.encode((K) key);
    }

    private byte[] encodeValue(V value) {
        Objects.requireNonNull(value, "value");
        byte[] bytes = codec.encode(value);
        if (bytes.length > options.maxValueBytes()) {
            throw new IllegalArgumentException(
                    "value must be at most " + options.maxValueBytes() + " bytes, got "
                            + bytes.length);
        }
        return bytes;
    }

    private V decode(byte[] value) {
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
}
