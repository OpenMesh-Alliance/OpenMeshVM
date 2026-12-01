package org.openmesh.vm.store;

import java.time.Duration;
import java.util.Objects;

/**
 * Immutable configuration for a store instance.
 *
 * <p>Every field is final and validated on construction, so a {@code StoreOptions} that exists
 * always satisfies its invariants. Build instances with {@link #builder()}; the builder is
 * immutable, so each setter returns a new builder and {@link Builder#build()} resolves the
 * defaults that depend on other fields ({@code mergeHeadroomBytes} and
 * {@code maxMergedEntryBytes}) before constructing a validated instance.</p>
 *
 * <p>Defaults: {@code replicaFactor = 3}, {@code shardCount = 1024},
 * {@code indexBuckets = 256}, {@code memoryBytes = 256 MiB},
 * {@code mergeHeadroomBytes = 10% of memoryBytes}, {@code maxValueBytes = 1 MiB},
 * {@code maxEntryBytes = 1 MiB}, {@code maxMergedEntryBytes = 2 * maxEntryBytes},
 * {@code maxIndexEntryBytes = 4 MiB}, {@code maxKeys = 1_000_000},
 * {@code maxCollectionEntries = 1_000_000}, {@code antiEntropyInterval = 10s},
 * {@code hintTtl = 10m}, {@code tombstoneGrace = 1h}, {@code maxBatchKeys = 256},
 * {@code maxBatchBytes = 4 MiB}.</p>
 *
 * @param replicaFactor number of replicas per key
 * @param shardCount number of key shards, a positive power of two
 * @param memoryBytes total memory budget in bytes
 * @param mergeHeadroomBytes bytes reserved for transient merge headroom
 * @param maxValueBytes maximum encoded value size in bytes
 * @param maxEntryBytes maximum encoded entry size in bytes
 * @param maxMergedEntryBytes maximum encoded entry size during a merge
 * @param maxIndexEntryBytes maximum encoded index entry size in bytes
 * @param maxKeys maximum number of keys
 * @param maxCollectionEntries maximum entries in a single collection value
 * @param indexBuckets number of index buckets, a positive power of two
 * @param antiEntropyInterval interval between anti-entropy rounds
 * @param hintTtl how long an anti-entropy hint is retained
 * @param tombstoneGrace how long a tombstone is retained before compaction
 * @param maxBatchKeys maximum keys per anti-entropy batch
 * @param maxBatchBytes maximum bytes per anti-entropy batch
 */
public record StoreOptions(
        int replicaFactor,
        int shardCount,
        long memoryBytes,
        long mergeHeadroomBytes,
        int maxValueBytes,
        int maxEntryBytes,
        int maxMergedEntryBytes,
        int maxIndexEntryBytes,
        int maxKeys,
        int maxCollectionEntries,
        int indexBuckets,
        Duration antiEntropyInterval,
        Duration hintTtl,
        Duration tombstoneGrace,
        int maxBatchKeys,
        long maxBatchBytes) {

    private static final int MIB = 1024 * 1024;

    private static final int DEFAULT_REPLICA_FACTOR = 3;
    private static final int DEFAULT_SHARD_COUNT = 1024;
    private static final int DEFAULT_INDEX_BUCKETS = 256;
    private static final long DEFAULT_MEMORY_BYTES = 256L * MIB;
    private static final int DEFAULT_MAX_VALUE_BYTES = MIB;
    private static final int DEFAULT_MAX_ENTRY_BYTES = MIB;
    private static final int DEFAULT_MAX_INDEX_ENTRY_BYTES = 4 * MIB;
    private static final int DEFAULT_MAX_KEYS = 1_000_000;
    private static final int DEFAULT_MAX_COLLECTION_ENTRIES = 1_000_000;
    private static final Duration DEFAULT_ANTI_ENTROPY_INTERVAL = Duration.ofSeconds(10);
    private static final Duration DEFAULT_HINT_TTL = Duration.ofMinutes(10);
    private static final Duration DEFAULT_TOMBSTONE_GRACE = Duration.ofHours(1);
    private static final int DEFAULT_MAX_BATCH_KEYS = 256;
    private static final long DEFAULT_MAX_BATCH_BYTES = 4L * MIB;

    public StoreOptions {
        requirePositivePowerOfTwo(shardCount, "shardCount");
        requirePositivePowerOfTwo(indexBuckets, "indexBuckets");
        if (replicaFactor < 1) {
            throw new IllegalArgumentException("replicaFactor must be at least 1: " + replicaFactor);
        }
        requirePositive(memoryBytes, "memoryBytes");
        requirePositive(mergeHeadroomBytes, "mergeHeadroomBytes");
        requirePositive(maxValueBytes, "maxValueBytes");
        requirePositive(maxEntryBytes, "maxEntryBytes");
        requirePositive(maxMergedEntryBytes, "maxMergedEntryBytes");
        requirePositive(maxIndexEntryBytes, "maxIndexEntryBytes");
        requirePositive(maxKeys, "maxKeys");
        requirePositive(maxCollectionEntries, "maxCollectionEntries");
        requirePositive(maxBatchKeys, "maxBatchKeys");
        requirePositive(maxBatchBytes, "maxBatchBytes");
        if (maxMergedEntryBytes < maxEntryBytes) {
            throw new IllegalArgumentException(
                    "maxMergedEntryBytes must be at least maxEntryBytes: "
                            + maxMergedEntryBytes + " < " + maxEntryBytes);
        }
        requirePositiveDuration(antiEntropyInterval, "antiEntropyInterval");
        requirePositiveDuration(hintTtl, "hintTtl");
        requirePositiveDuration(tombstoneGrace, "tombstoneGrace");
    }

    /** Returns a new builder, initialized with the defaults. */
    public static Builder builder() {
        return new Builder();
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    private static void requirePositivePowerOfTwo(int value, String name) {
        if (value <= 0 || Integer.bitCount(value) != 1) {
            throw new IllegalArgumentException(name + " must be a positive power of two: " + value);
        }
    }

    private static void requirePositiveDuration(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    /**
     * Immutable builder for {@link StoreOptions}. Every setter returns a new builder, leaving
     * the receiver unchanged; {@link #build()} resolves dependent defaults and validates.
     */
    public static final class Builder {

        private final Integer replicaFactor;
        private final Integer shardCount;
        private final Long memoryBytes;
        private final Long mergeHeadroomBytes;
        private final Integer maxValueBytes;
        private final Integer maxEntryBytes;
        private final Integer maxMergedEntryBytes;
        private final Integer maxIndexEntryBytes;
        private final Integer maxKeys;
        private final Integer maxCollectionEntries;
        private final Integer indexBuckets;
        private final Duration antiEntropyInterval;
        private final Duration hintTtl;
        private final Duration tombstoneGrace;
        private final Integer maxBatchKeys;
        private final Long maxBatchBytes;

        private Builder() {
            this(null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null);
        }

        private Builder(Integer replicaFactor, Integer shardCount, Long memoryBytes,
                Long mergeHeadroomBytes, Integer maxValueBytes, Integer maxEntryBytes,
                Integer maxMergedEntryBytes, Integer maxIndexEntryBytes, Integer maxKeys,
                Integer maxCollectionEntries, Integer indexBuckets, Duration antiEntropyInterval,
                Duration hintTtl, Duration tombstoneGrace, Integer maxBatchKeys,
                Long maxBatchBytes) {
            this.replicaFactor = replicaFactor;
            this.shardCount = shardCount;
            this.memoryBytes = memoryBytes;
            this.mergeHeadroomBytes = mergeHeadroomBytes;
            this.maxValueBytes = maxValueBytes;
            this.maxEntryBytes = maxEntryBytes;
            this.maxMergedEntryBytes = maxMergedEntryBytes;
            this.maxIndexEntryBytes = maxIndexEntryBytes;
            this.maxKeys = maxKeys;
            this.maxCollectionEntries = maxCollectionEntries;
            this.indexBuckets = indexBuckets;
            this.antiEntropyInterval = antiEntropyInterval;
            this.hintTtl = hintTtl;
            this.tombstoneGrace = tombstoneGrace;
            this.maxBatchKeys = maxBatchKeys;
            this.maxBatchBytes = maxBatchBytes;
        }

        /** Sets the number of replicas per key. */
        public Builder replicaFactor(int replicaFactor) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the number of key shards, a positive power of two. */
        public Builder shardCount(int shardCount) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the total memory budget in bytes. */
        public Builder memoryBytes(long memoryBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the bytes reserved for transient merge headroom. */
        public Builder mergeHeadroomBytes(long mergeHeadroomBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum encoded value size in bytes. */
        public Builder maxValueBytes(int maxValueBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum encoded entry size in bytes. */
        public Builder maxEntryBytes(int maxEntryBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum encoded entry size during a merge. */
        public Builder maxMergedEntryBytes(int maxMergedEntryBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum encoded index entry size in bytes. */
        public Builder maxIndexEntryBytes(int maxIndexEntryBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum number of keys. */
        public Builder maxKeys(int maxKeys) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum number of entries in a single collection value. */
        public Builder maxCollectionEntries(int maxCollectionEntries) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the number of index buckets, a positive power of two. */
        public Builder indexBuckets(int indexBuckets) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the interval between anti-entropy rounds. */
        public Builder antiEntropyInterval(Duration antiEntropyInterval) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets how long an anti-entropy hint is retained. */
        public Builder hintTtl(Duration hintTtl) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets how long a tombstone is retained before compaction. */
        public Builder tombstoneGrace(Duration tombstoneGrace) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum number of keys per anti-entropy batch. */
        public Builder maxBatchKeys(int maxBatchKeys) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /** Sets the maximum number of bytes per anti-entropy batch. */
        public Builder maxBatchBytes(long maxBatchBytes) {
            return new Builder(replicaFactor, shardCount, memoryBytes, mergeHeadroomBytes,
                    maxValueBytes, maxEntryBytes, maxMergedEntryBytes, maxIndexEntryBytes,
                    maxKeys, maxCollectionEntries, indexBuckets, antiEntropyInterval, hintTtl,
                    tombstoneGrace, maxBatchKeys, maxBatchBytes);
        }

        /**
         * Resolves dependent defaults and constructs a validated {@link StoreOptions}.
         *
         * @return the built options
         * @throws IllegalArgumentException if the resolved options violate an invariant
         */
        public StoreOptions build() {
            long memory = memoryBytes == null ? DEFAULT_MEMORY_BYTES : memoryBytes;
            int maxEntry = maxEntryBytes == null ? DEFAULT_MAX_ENTRY_BYTES : maxEntryBytes;
            long headroom = mergeHeadroomBytes == null ? memory / 10 : mergeHeadroomBytes;
            int maxMerged = maxMergedEntryBytes == null ? maxEntry * 2 : maxMergedEntryBytes;
            return new StoreOptions(
                    replicaFactor == null ? DEFAULT_REPLICA_FACTOR : replicaFactor,
                    shardCount == null ? DEFAULT_SHARD_COUNT : shardCount,
                    memory,
                    headroom,
                    maxValueBytes == null ? DEFAULT_MAX_VALUE_BYTES : maxValueBytes,
                    maxEntry,
                    maxMerged,
                    maxIndexEntryBytes == null ? DEFAULT_MAX_INDEX_ENTRY_BYTES : maxIndexEntryBytes,
                    maxKeys == null ? DEFAULT_MAX_KEYS : maxKeys,
                    maxCollectionEntries == null
                            ? DEFAULT_MAX_COLLECTION_ENTRIES : maxCollectionEntries,
                    indexBuckets == null ? DEFAULT_INDEX_BUCKETS : indexBuckets,
                    antiEntropyInterval == null
                            ? DEFAULT_ANTI_ENTROPY_INTERVAL : antiEntropyInterval,
                    hintTtl == null ? DEFAULT_HINT_TTL : hintTtl,
                    tombstoneGrace == null ? DEFAULT_TOMBSTONE_GRACE : tombstoneGrace,
                    maxBatchKeys == null ? DEFAULT_MAX_BATCH_KEYS : maxBatchKeys,
                    maxBatchBytes == null ? DEFAULT_MAX_BATCH_BYTES : maxBatchBytes);
        }
    }
}
