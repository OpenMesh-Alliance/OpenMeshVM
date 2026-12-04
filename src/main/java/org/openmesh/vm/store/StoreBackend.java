package org.openmesh.vm.store;

import java.time.Duration;
import java.util.List;

/**
 * The byte-array-keyed storage seam shared by the plain-key facade, collections, and the cluster
 * store.
 *
 * <p>Keys are fully-encoded internal keys (for example {@link CollectionKeys#plain(byte[])} for a
 * plain key); the backend treats them as opaque bytes. Values, set members, and register state
 * are raw bytes that the backend stores off-heap in each entry's {@link OffHeapBuffer}, decoding
 * and re-encoding the CRDT transiently on every operation.</p>
 *
 * <p>Implementations must be safe for concurrent use. The single-node {@link KeyspaceBackend}
 * serializes each key with a fixed stripe of locks; the cluster {@code Store} (a later task) adds
 * routing and replication on top.</p>
 */
interface StoreBackend {

    /**
     * Returns the current {@code BYTES} register value for {@code key}, or {@code null} when the
     * key is absent, expired, or tombstoned. A non-{@code BYTES} key is a type conflict.
     *
     * @param key the internal key
     * @return the value, or {@code null} when absent
     * @throws TypeMismatchException if the key holds a non-{@code BYTES} type
     */
    byte[] get(byte[] key);

    /**
     * Reads the {@code BYTES} register value for {@code key} under {@code mode}. The default
     * ignores the mode and behaves like {@link #get(byte[])}; the cluster backend overrides it
     * with routing.
     *
     * @param key the internal key
     * @param mode how the read is satisfied
     * @return the value, or {@code null} when absent
     * @throws TypeMismatchException if the key holds a non-{@code BYTES} type
     */
    default byte[] get(byte[] key, ReadMode mode) {
        return get(key);
    }

    /**
     * Reads the {@code BYTES} register value for each key, in order. Each element is the value
     * for the corresponding key, or {@code null} when that key is absent, expired, or tombstoned.
     *
     * @param keys the internal keys to read
     * @return one result per key, in the same order
     * @throws TypeMismatchException if any key holds a non-{@code BYTES} type
     */
    List<byte[]> getAll(List<byte[]> keys);

    /**
     * Reads the {@code BYTES} register value for each key under {@code mode}, in order. The
     * default ignores the mode and behaves like {@link #getAll(List)}; the cluster backend
     * overrides it with routing and batch reads.
     *
     * @param keys the internal keys to read
     * @param mode how each read is satisfied
     * @return one result per key, in the same order
     * @throws TypeMismatchException if any key holds a non-{@code BYTES} type
     */
    default List<byte[]> getAll(List<byte[]> keys, ReadMode mode) {
        return getAll(keys);
    }

    /**
     * Returns the current {@code COUNTER} value for {@code key}, or {@code 0} when the key is
     * absent, expired, or tombstoned (an empty counter). A non-{@code COUNTER} key is a type
     * conflict.
     *
     * @param key the internal key
     * @return the counter value, or {@code 0} when absent
     * @throws TypeMismatchException if the key holds a non-{@code COUNTER} type
     */
    long getCounter(byte[] key);

    /**
     * Returns the {@code COUNTER} value for {@code key} under {@code mode}. The default ignores
     * the mode and behaves like {@link #getCounter(byte[])}; the cluster backend overrides it
     * with routing.
     *
     * @param key the internal key
     * @param mode how the read is satisfied
     * @return the counter value, or {@code 0} when absent
     * @throws TypeMismatchException if the key holds a non-{@code COUNTER} type
     */
    default long getCounter(byte[] key, ReadMode mode) {
        return getCounter(key);
    }

    /**
     * Writes {@code value} to the {@code BYTES} register, clearing any existing deadline.
     *
     * @param key the internal key
     * @param value the value bytes
     */
    void put(byte[] key, byte[] value);

    /**
     * Writes {@code value} to the {@code BYTES} register. A {@code null} {@code ttl} clears any
     * existing deadline; a non-null {@code ttl} sets the deadline that far from now.
     *
     * @param key the internal key
     * @param value the value bytes
     * @param ttl the time to live, or {@code null} to clear the deadline
     */
    void put(byte[] key, byte[] value, Duration ttl);

    /**
     * Applies {@code delta} to the {@code COUNTER} key, creating it when absent, and returns the
     * new sum. The deadline, if any, is preserved.
     *
     * @param key the internal key
     * @param delta the signed increment
     * @return the new counter value
     */
    long incr(byte[] key, long delta);

    /**
     * Writes a key-level tombstone for {@code key}, regardless of its type, retaining the entry
     * for later anti-entropy and GC. An existing deadline is preserved; a delete of an absent key
     * writes a tombstone with no deadline so a concurrent older write cannot resurrect it.
     *
     * @param key the internal key
     */
    void delete(byte[] key);

    /**
     * Adds {@code member} to the {@code SET} key, creating it when absent. The deadline, if any,
     * is preserved.
     *
     * @param key the internal key
     * @param member the member bytes
     */
    void add(byte[] key, byte[] member);

    /**
     * Removes {@code member} from the {@code SET} key, a no-op when absent. The deadline, if any,
     * is preserved.
     *
     * @param key the internal key
     * @param member the member bytes
     */
    void removeMember(byte[] key, byte[] member);

    /**
     * Returns the members of the {@code SET} key, in unsigned lexicographic order.
     *
     * @param key the internal key
     * @return the members, or an empty list when the key is absent or expired
     */
    List<byte[]> members(byte[] key);

    /**
     * Returns the members of the {@code SET} key under {@code mode}. The default ignores the
     * mode and behaves like {@link #members(byte[])}; the cluster backend overrides it with
     * routing.
     *
     * @param key the internal key
     * @param mode how the read is satisfied
     * @return the members, or an empty list when the key is absent or expired
     * @throws TypeMismatchException if the key holds a non-{@code SET} type
     */
    default List<byte[]> members(byte[] key, ReadMode mode) {
        return members(key);
    }

    /**
     * Sets the deadline for {@code key} to now plus {@code ttl}.
     *
     * @param key the internal key
     * @param ttl the time to live
     */
    void expire(byte[] key, Duration ttl);

    /**
     * Clears the deadline for {@code key}, making it persistent.
     *
     * @param key the internal key
     */
    void persist(byte[] key);

    /**
     * Returns the remaining time to live of {@code key}, or {@code null} when the key is absent,
     * expired, or has no deadline.
     *
     * @param key the internal key
     * @return the remaining duration, or {@code null}
     */
    Duration ttl(byte[] key);

    /**
     * Returns when at least {@code replicas} replicas have acknowledged the key's last write.
     * A single-node backend satisfies at most one replica.
     *
     * @param key the internal key
     * @param replicas the required replica count
     * @param timeout the maximum time to wait
     * @throws StoreUnavailableException when more replicas are required than the backend can reach
     */
    void awaitReplication(byte[] key, int replicas, Duration timeout);

    /**
     * Returns a snapshot of the store's metrics.
     *
     * @return the metrics snapshot
     */
    StoreStats stats();
}
