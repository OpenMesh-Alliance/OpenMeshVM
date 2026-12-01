package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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

        StoreEntry removed = keyspace.remove(new byte[] {1});

        assertSame(entry, removed);
        assertEquals(0, keyspace.size());
        assertEquals(0, keyspace.bytes());
        assertEquals(0, allocator.usedBytes());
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
