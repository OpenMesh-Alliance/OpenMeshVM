package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class KeyspaceTest {

    private static final CrdtType TYPE = CrdtType.BYTES;
    private static final Hlc HLC = new Hlc(1_000L, 0, "node-a");

    @Test
    void getOrCreateReturnsTheSameEntryForEqualByteKeys() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, 100, 8);

        StoreEntry first = keyspace.getOrCreate(new byte[] {1, 2, 3}, TYPE, HLC);
        StoreEntry second = keyspace.getOrCreate(new byte[] {1, 2, 3}, TYPE, HLC);

        assertSame(first, second);
        assertEquals(1, keyspace.size());
        assertSame(first, keyspace.get(new byte[] {1, 2, 3}));
        assertNull(keyspace.get(new byte[] {1, 2, 4}));
    }

    @Test
    void removeFreesTheEntryState() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, 100, 8);

        StoreEntry entry = keyspace.getOrCreate(new byte[] {1}, TYPE, HLC);
        entry.replaceState(new byte[10], allocator);
        assertEquals(64, keyspace.bytes());

        assertTrue(keyspace.remove(new byte[] {1}));

        assertEquals(0, keyspace.size());
        assertEquals(0, keyspace.bytes());
        assertEquals(0, allocator.usedBytes());
    }

    @Test
    void removeReportsPresenceAndFreesState() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, 100, 8);

        long before = allocator.usedBytes();

        keyspace.getOrCreate(new byte[] {1}, TYPE, HLC).replaceState(new byte[10], allocator);
        assertEquals(before + 64, allocator.usedBytes());

        assertTrue(keyspace.remove(new byte[] {1}));
        assertFalse(keyspace.remove(new byte[] {1}));
        assertFalse(keyspace.remove(new byte[] {9}));

        assertEquals(before, allocator.usedBytes());
        assertEquals(0, keyspace.size());
    }

    @Test
    void entriesReturnOnlyThatShardOrderedAndBounded() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        int shardCount = 4;
        Keyspace keyspace = new Keyspace(allocator, 1_000, shardCount);

        int total = 40;
        for (int i = 0; i < total; i++) {
            byte[] key = {(byte) i, (byte) (i * 7)};
            keyspace.getOrCreate(key, TYPE, HLC);
        }

        int seen = 0;
        for (int shard = 0; shard < shardCount; shard++) {
            List<StoreEntry> all = keyspace.entries(shard, 0, total);
            seen += all.size();

            for (int i = 0; i < all.size(); i++) {
                assertEquals(shard,
                        Math.floorMod(Hashes.hash64(all.get(i).key().bytes()), shardCount));
                if (i > 0) {
                    assertTrue(all.get(i - 1).key().compareTo(all.get(i).key()) < 0);
                }
            }

            for (int offset = 0; offset < all.size(); offset += 3) {
                List<StoreEntry> page = keyspace.entries(shard, offset, 3);
                assertEquals(Math.min(3, all.size() - offset), page.size());
                for (int i = 0; i < page.size(); i++) {
                    assertSame(all.get(offset + i), page.get(i));
                }
            }
            assertTrue(keyspace.entries(shard, all.size(), 10).isEmpty());
        }
        assertEquals(total, seen);
    }

    @Test
    void maxKeysRejectsNewKeys() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, 2, 8);

        keyspace.getOrCreate(new byte[] {1}, TYPE, HLC);
        keyspace.getOrCreate(new byte[] {2}, TYPE, HLC);

        assertThrows(IllegalStateException.class,
                () -> keyspace.getOrCreate(new byte[] {3}, TYPE, HLC));
        assertEquals(2, keyspace.size());
    }

    @Test
    void concurrentCreatesRespectMaxKeys() throws Exception {
        int maxKeys = 16;
        int creators = 32;
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, maxKeys, 8);

        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(creators)) {
            for (int i = 0; i < creators; i++) {
                final int id = i;
                futures.add(pool.submit(() -> {
                    try {
                        keyspace.getOrCreate(new byte[] {(byte) id}, TYPE, HLC);
                    } catch (IllegalStateException expected) {
                        // Exactly maxKeys distinct creators can succeed; the rest are rejected.
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertTrue(keyspace.size() >= 0);
        assertTrue(keyspace.size() <= maxKeys);
        assertEquals(maxKeys, keyspace.size());

        // Releasing one key's capacity makes room for a new distinct key.
        boolean removed = false;
        for (int i = 0; i < creators && !removed; i++) {
            if (keyspace.get(new byte[] {(byte) i}) != null) {
                assertTrue(keyspace.remove(new byte[] {(byte) i}));
                removed = true;
            }
        }
        assertTrue(removed);
        assertEquals(maxKeys - 1, keyspace.size());
        keyspace.getOrCreate(new byte[] {(byte) 100}, TYPE, HLC);
        assertEquals(maxKeys, keyspace.size());
    }

    @Test
    void sameKeyCreatesAtCapacityReturnExisting() throws Exception {
        int maxKeys = 1;
        int creators = 32;
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, maxKeys, 8);

        byte[] key = {42};
        List<Future<StoreEntry>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(creators)) {
            for (int i = 0; i < creators; i++) {
                futures.add(pool.submit(() -> keyspace.getOrCreate(key, TYPE, HLC)));
            }
            StoreEntry first = null;
            for (Future<StoreEntry> future : futures) {
                StoreEntry entry = future.get(); // must not throw, even at capacity
                if (first == null) {
                    first = entry;
                }
                assertSame(first, entry);
            }
        }

        assertTrue(keyspace.size() >= 0);
        assertEquals(1, keyspace.size());
    }

    @Test
    void bytesTracksRetainedState() {
        StoreAllocator allocator = new StoreAllocator(1 << 20);
        Keyspace keyspace = new Keyspace(allocator, 100, 8);

        StoreEntry small = keyspace.getOrCreate(new byte[] {1}, TYPE, HLC);
        small.replaceState(new byte[10], allocator);
        assertEquals(64, keyspace.bytes());

        StoreEntry large = keyspace.getOrCreate(new byte[] {2}, TYPE, HLC);
        large.replaceState(new byte[100], allocator);
        assertEquals(64 + 128, keyspace.bytes());

        large.replaceState(new byte[200], allocator);
        assertEquals(64 + 256, keyspace.bytes());

        keyspace.remove(new byte[] {1});
        assertEquals(256, keyspace.bytes());
    }
}
