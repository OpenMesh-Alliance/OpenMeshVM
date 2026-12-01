package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class StoreOptionsTest {

    private static final int MIB = 1024 * 1024;

    @Test
    void defaultsMatchTheSpecification() {
        StoreOptions options = StoreOptions.builder().build();

        assertEquals(3, options.replicaFactor());
        assertEquals(1024, options.shardCount());
        assertEquals(256, options.indexBuckets());
        assertEquals(256L * MIB, options.memoryBytes());
        assertEquals(options.memoryBytes() / 10, options.mergeHeadroomBytes());
        assertEquals(MIB, options.maxValueBytes());
        assertEquals(MIB, options.maxEntryBytes());
        assertEquals(2 * MIB, options.maxMergedEntryBytes());
        assertEquals(4 * MIB, options.maxIndexEntryBytes());
        assertEquals(1_000_000, options.maxKeys());
        assertEquals(1_000_000, options.maxCollectionEntries());
        assertEquals(Duration.ofSeconds(10), options.antiEntropyInterval());
        assertEquals(Duration.ofMinutes(10), options.hintTtl());
        assertEquals(Duration.ofHours(1), options.tombstoneGrace());
        assertEquals(256, options.maxBatchKeys());
        assertEquals(4L * MIB, options.maxBatchBytes());
    }

    @Test
    void shardCountAndIndexBucketsMustBePowersOfTwo() {
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().shardCount(1000).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().shardCount(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().shardCount(-1024).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().indexBuckets(100).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().indexBuckets(0).build());

        assertEquals(512, StoreOptions.builder().shardCount(512).build().shardCount());
        assertEquals(64, StoreOptions.builder().indexBuckets(64).build().indexBuckets());
    }

    @Test
    void replicaFactorMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().replicaFactor(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().replicaFactor(-1).build());
        assertEquals(1, StoreOptions.builder().replicaFactor(1).build().replicaFactor());
    }

    @Test
    void memoryEntryBatchAndCountValuesMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().memoryBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().memoryBytes(-1).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxValueBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxEntryBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxMergedEntryBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxIndexEntryBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxKeys(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxCollectionEntries(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxBatchKeys(0).build());
        assertThrows(IllegalArgumentException.class, () -> StoreOptions.builder().maxBatchBytes(0).build());
    }

    @Test
    void maxMergedEntryBytesMustBeAtLeastMaxEntryBytes() {
        assertThrows(IllegalArgumentException.class,
                () -> StoreOptions.builder().maxEntryBytes(100).maxMergedEntryBytes(99).build());
        assertEquals(100,
                StoreOptions.builder().maxEntryBytes(100).maxMergedEntryBytes(100).build().maxMergedEntryBytes());
    }

    @Test
    void headroomDefaultsToTenPercentOfMemory() {
        StoreOptions defaults = StoreOptions.builder().memoryBytes(1_000L).build();
        assertEquals(100L, defaults.mergeHeadroomBytes());

        StoreOptions explicit = StoreOptions.builder().memoryBytes(1_000L).mergeHeadroomBytes(123L).build();
        assertEquals(123L, explicit.mergeHeadroomBytes());
    }

    @Test
    void maxMergedEntryBytesDefaultsToTwiceMaxEntryBytes() {
        StoreOptions defaults = StoreOptions.builder().maxEntryBytes(5_000).build();
        assertEquals(10_000, defaults.maxMergedEntryBytes());

        StoreOptions explicit = StoreOptions.builder().maxEntryBytes(5_000).maxMergedEntryBytes(7_500).build();
        assertEquals(7_500, explicit.maxMergedEntryBytes());
    }

    @Test
    void durationsOverrideDefaultsAndMustBePositive() {
        assertEquals(Duration.ofSeconds(30),
                StoreOptions.builder().hintTtl(Duration.ofSeconds(30)).build().hintTtl());

        assertThrows(IllegalArgumentException.class,
                () -> StoreOptions.builder().tombstoneGrace(Duration.ZERO).build());
        assertThrows(IllegalArgumentException.class,
                () -> StoreOptions.builder().antiEntropyInterval(Duration.ofSeconds(-1)).build());
    }

    @Test
    void builderIsImmutable() {
        StoreOptions.Builder base = StoreOptions.builder();
        StoreOptions.Builder modified = base.replicaFactor(5);

        assertNotSame(base, modified);
        assertEquals(3, base.build().replicaFactor());
        assertEquals(5, modified.build().replicaFactor());
        assertEquals(1024, base.build().shardCount());
        assertEquals(1024, modified.build().shardCount());
    }
}
