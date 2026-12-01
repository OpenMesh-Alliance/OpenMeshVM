package org.openmesh.vm.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The OR-Set index over one collection generation.
 *
 * <p>An index is a fixed set of buckets (see {@link StoreOptions#indexBuckets()}). Each bucket
 * is a {@code SET} key at {@link CollectionKeys#indexBucket(byte[], long, int)} holding the
 * member identities whose stable hash maps to that bucket. {@link #add(byte[])} adds a member
 * to its bucket with {@link StoreBackend#add}, {@link #remove(byte[])} removes it with
 * {@link StoreBackend#removeMember}, {@link #members()} unions the live members across every
 * bucket, and {@link #size()} sums the per-bucket set sizes.</p>
 *
 * <p>The index is bound to one generation; a collection that bumps its generation (for example
 * on {@code clear()}) constructs a fresh index for the new generation, so the old generation's
 * members are never mixed in.</p>
 */
final class CollectionIndex {

    private final StoreBackend backend;
    private final StoreOptions options;
    private final byte[] collection;
    private final long generation;

    /**
     * Creates an index over the given collection generation.
     *
     * @param backend the storage seam
     * @param options the store configuration, supplying the bucket count
     * @param collection the collection key bytes
     * @param generation the collection generation this index reads and writes
     */
    CollectionIndex(StoreBackend backend, StoreOptions options, byte[] collection, long generation) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.options = Objects.requireNonNull(options, "options");
        this.collection = Objects.requireNonNull(collection, "collection");
        this.generation = generation;
    }

    /** Adds {@code member} to its bucket. Adding a member already present is idempotent. */
    void add(byte[] member) {
        Objects.requireNonNull(member, "member");
        backend.add(bucketKey(member), member);
    }

    /**
     * Removes {@code member} from its bucket. Removing a member that is not present is a no-op
     * for the set; the entry itself is tombstoned separately by the collection.
     */
    void remove(byte[] member) {
        Objects.requireNonNull(member, "member");
        backend.removeMember(bucketKey(member), member);
    }

    /** Returns the live members across every bucket, in bucket-major order. */
    List<byte[]> members() {
        List<byte[]> members = new ArrayList<>();
        for (int bucket = 0; bucket < options.indexBuckets(); bucket++) {
            members.addAll(backend.members(bucketKey(bucket)));
        }
        return members;
    }

    /** Returns the number of live members across every bucket. */
    int size() {
        int size = 0;
        for (int bucket = 0; bucket < options.indexBuckets(); bucket++) {
            size += backend.members(bucketKey(bucket)).size();
        }
        return size;
    }

    private byte[] bucketKey(byte[] member) {
        return bucketKey(CollectionKeys.bucket(member, options.indexBuckets()));
    }

    private byte[] bucketKey(int bucket) {
        return CollectionKeys.indexBucket(collection, generation, bucket);
    }
}
