package org.openmesh.vm.store;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * The String-keyed facade over the store's plain keys.
 *
 * <p>A {@code ClusterStore} exposes the Redis-like plain-key operations over a
 * {@link StoreBackend}: {@code BYTES} registers ({@link #put}, {@link #get}, {@link #delete}),
 * {@code COUNTER}s ({@link #incr}), and {@code SET}s ({@link #add}, {@link #removeMember},
 * {@link #members}), plus expiry ({@link #expire}, {@link #persist}, {@link #ttl}) and a
 * replication barrier ({@link #awaitReplication}).</p>
 *
 * <p>Keys are {@code String}s encoded as UTF-8 and must be 1 to 256 bytes. Values and set
 * members are raw {@code byte[]} bounded by {@link StoreOptions#maxValueBytes()}. A key's type
 * is fixed while it is live; using the wrong operation on a live key throws
 * {@link TypeMismatchException}.</p>
 *
 * <p>Instances are created by the runtime (see {@code OpenMeshNode#store()}), not by user code;
 * the constructor is therefore package-private. Every call delegates to the backend and is
 * synchronous.</p>
 */
public final class ClusterStore {

    /** Longest accepted user key, in UTF-8 bytes. */
    static final int MAX_KEY_BYTES = 256;

    private final StoreBackend backend;
    private final StoreOptions options;

    ClusterStore(StoreBackend backend, StoreOptions options) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.options = Objects.requireNonNull(options, "options");
    }

    /**
     * Writes {@code value} to the {@code BYTES} register at {@code key}, clearing any existing
     * deadline.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param value the value, at most {@link StoreOptions#maxValueBytes()} bytes
     * @throws TypeMismatchException if {@code key} is a live {@code COUNTER} or {@code SET}
     */
    public void put(String key, byte[] value) {
        put(key, value, null);
    }

    /**
     * Writes {@code value} to the {@code BYTES} register at {@code key}. A {@code null}
     * {@code ttl} clears any existing deadline; a non-null {@code ttl} sets the deadline that far
     * from now.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param value the value, at most {@link StoreOptions#maxValueBytes()} bytes
     * @param ttl the time to live, or {@code null} to clear the deadline
     * @throws TypeMismatchException if {@code key} is a live {@code COUNTER} or {@code SET}
     */
    public void put(String key, byte[] value, Duration ttl) {
        backend.put(encodeKey(key), requireValue(value), ttl);
    }

    /**
     * Returns the current {@code BYTES} register value at {@code key}, or {@code null} when the
     * key is absent, expired, or tombstoned.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @return the value, or {@code null} when absent
     * @throws TypeMismatchException if {@code key} holds a {@code COUNTER} or {@code SET}
     */
    public byte[] get(String key) {
        return backend.get(encodeKey(key));
    }

    /**
     * Returns the current {@code BYTES} register value at {@code key} under {@code mode}. A
     * {@code LOCAL} read serves from a local ready replica and otherwise falls back to
     * {@code ONE}; {@code MERGED} merges every reachable replica.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param mode how the read is satisfied
     * @return the value, or {@code null} when absent
     * @throws TypeMismatchException if {@code key} holds a {@code COUNTER} or {@code SET}
     */
    public byte[] get(String key, ReadMode mode) {
        return backend.get(encodeKey(key), Objects.requireNonNull(mode, "mode"));
    }

    /**
     * Applies {@code delta} to the {@code COUNTER} at {@code key}, creating it when absent, and
     * returns the new sum.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param delta the signed increment
     * @return the new counter value
     * @throws TypeMismatchException if {@code key} is a live {@code BYTES} or {@code SET}
     */
    public long incr(String key, long delta) {
        return backend.incr(encodeKey(key), delta);
    }

    /**
     * Returns the current {@code COUNTER} value at {@code key}, or {@code 0} when the key is
     * absent, expired, or tombstoned (an empty counter).
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @return the counter value, or {@code 0} when absent
     * @throws TypeMismatchException if {@code key} holds a {@code BYTES} or {@code SET}
     */
    public long getCounter(String key) {
        return backend.getCounter(encodeKey(key));
    }

    /**
     * Returns the current {@code COUNTER} value at {@code key} under {@code mode}. The default
     * {@link #getCounter(String)} routes like {@code ONE} on a cluster.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param mode how the read is satisfied
     * @return the counter value, or {@code 0} when absent
     * @throws TypeMismatchException if {@code key} holds a {@code BYTES} or {@code SET}
     */
    public long getCounter(String key, ReadMode mode) {
        return backend.getCounter(encodeKey(key), Objects.requireNonNull(mode, "mode"));
    }

    /**
     * Adds {@code member} to the {@code SET} at {@code key}, creating it when absent.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param member the member, at most {@link StoreOptions#maxValueBytes()} bytes
     * @throws TypeMismatchException if {@code key} is a live {@code BYTES} or {@code COUNTER}
     */
    public void add(String key, byte[] member) {
        backend.add(encodeKey(key), requireMember(member));
    }

    /**
     * Removes {@code member} from the {@code SET} at {@code key}; a no-op when the key or member
     * is absent.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param member the member, at most {@link StoreOptions#maxValueBytes()} bytes
     * @throws TypeMismatchException if {@code key} is a live {@code BYTES} or {@code COUNTER}
     */
    public void removeMember(String key, byte[] member) {
        backend.removeMember(encodeKey(key), requireMember(member));
    }

    /**
     * Returns the members of the {@code SET} at {@code key} in unsigned lexicographic order.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @return the members, or an empty list when the key is absent or expired
     * @throws TypeMismatchException if {@code key} holds a {@code BYTES} or {@code COUNTER}
     */
    public List<byte[]> members(String key) {
        return backend.members(encodeKey(key));
    }

    /**
     * Returns the members of the {@code SET} at {@code key} under {@code mode}. The default
     * {@link #members(String)} routes like {@code ONE} on a cluster.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param mode how the read is satisfied
     * @return the members, or an empty list when the key is absent or expired
     * @throws TypeMismatchException if {@code key} holds a {@code BYTES} or {@code COUNTER}
     */
    public List<byte[]> members(String key, ReadMode mode) {
        return backend.members(encodeKey(key), Objects.requireNonNull(mode, "mode"));
    }

    /**
     * Deletes {@code key} by writing a key-level tombstone, regardless of its type; the entry is
     * retained for later anti-entropy and GC. A later create with a newer clock may replace the
     * tombstone.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     */
    public void delete(String key) {
        backend.delete(encodeKey(key));
    }

    /**
     * Sets the deadline for {@code key} to now plus {@code ttl}. After the deadline, reads treat
     * the key as absent; the entry remains until GC.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param ttl the time to live
     */
    public void expire(String key, Duration ttl) {
        backend.expire(encodeKey(key), Objects.requireNonNull(ttl, "ttl"));
    }

    /**
     * Clears the deadline for {@code key}, making it persistent.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     */
    public void persist(String key) {
        backend.persist(encodeKey(key));
    }

    /**
     * Returns the remaining time to live of {@code key}, or {@code null} when the key is absent,
     * expired, or has no deadline.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @return the remaining duration, or {@code null}
     */
    public Duration ttl(String key) {
        return backend.ttl(encodeKey(key));
    }

    /**
     * Returns once at least {@code replicas} replicas have acknowledged {@code key}'s last write.
     * With {@code replicas <= 1} this returns immediately; a single-node backend cannot satisfy
     * more than one replica.
     *
     * @param key the key, 1 to 256 UTF-8 bytes
     * @param replicas the required replica count
     * @param timeout the maximum time to wait
     * @throws StoreUnavailableException when more replicas are required than the backend can reach
     */
    public void awaitReplication(String key, int replicas, Duration timeout) {
        backend.awaitReplication(encodeKey(key), replicas, Objects.requireNonNull(timeout, "timeout"));
    }

    /**
     * Returns a snapshot of the store's metrics.
     *
     * @return the metrics snapshot
     */
    public StoreStats stats() {
        return backend.stats();
    }

    /** Test/observability hook: the number of pending replication tickets on the cluster store. */
    int pendingTicketCount() {
        return backend instanceof Store store ? store.pendingTicketCount() : 0;
    }

    /**
     * Returns a {@link CrdtMap} over the collection named {@code collection}, with {@link String}
     * keys and values encoded by {@code codec}.
     *
     * @param collection the collection name, 1 to 256 UTF-8 bytes
     * @param codec the value codec
     * @param <V> the value type
     * @return a map handle
     */
    <V> CrdtMap<String, V> map(String collection, ValueCodec<V> codec) {
        return map(collection, Codecs.utf8Keys(), codec);
    }

    /**
     * Returns a {@link CrdtMap} over the collection named {@code collection}, with keys encoded
     * by {@code keys} and values by {@code codec}.
     *
     * @param collection the collection name, 1 to 256 UTF-8 bytes
     * @param keys the key codec
     * @param codec the value codec
     * @param <K> the key type
     * @param <V> the value type
     * @return a map handle
     */
    <K, V> CrdtMap<K, V> map(String collection, KeyCodec<K> keys, ValueCodec<V> codec) {
        return new CrdtMap<>(backend, collection, 0L, keys, codec, options);
    }

    /**
     * Returns a {@link CrdtList} over the collection named {@code collection}, with elements
     * encoded by {@code codec}.
     *
     * @param collection the collection name, 1 to 256 UTF-8 bytes
     * @param codec the value codec
     * @param <E> the element type
     * @return a list handle
     */
    <E> CrdtList<E> list(String collection, ValueCodec<E> codec) {
        return new CrdtList<>(backend, collection, 0L, codec, options);
    }

    private static byte[] encodeKey(String key) {
        Objects.requireNonNull(key, "key");
        byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "key must be 1.." + MAX_KEY_BYTES + " UTF-8 bytes, got " + bytes.length);
        }
        return CollectionKeys.plain(bytes);
    }

    private byte[] requireValue(byte[] value) {
        Objects.requireNonNull(value, "value");
        if (value.length > options.maxValueBytes()) {
            throw new IllegalArgumentException(
                    "value must be at most " + options.maxValueBytes() + " bytes, got "
                            + value.length);
        }
        return value;
    }

    private byte[] requireMember(byte[] member) {
        Objects.requireNonNull(member, "member");
        if (member.length > options.maxValueBytes()) {
            throw new IllegalArgumentException(
                    "member must be at most " + options.maxValueBytes() + " bytes, got "
                            + member.length);
        }
        return member;
    }
}
