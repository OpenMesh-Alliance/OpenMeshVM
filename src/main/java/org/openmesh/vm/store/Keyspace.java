package org.openmesh.vm.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The key index: shard to key to {@link StoreEntry}, backed by a shared {@link StoreAllocator}.
 *
 * <p>A key is mapped to a shard with {@code Math.floorMod(Hashes.hash64(key), shardCount)} so a
 * negative hash still lands in {@code [0, shardCount)}. Shards are independent
 * {@link ConcurrentHashMap}s, so distinct keys never contend on the same bin. The index enforces
 * a {@code maxKeys} bound and owns the lifecycle of entry state: {@link #remove} frees an
 * entry's off-heap buffer, and {@link #close} frees every remaining entry and closes the
 * allocator.</p>
 */
final class Keyspace {

    private final StoreAllocator allocator;
    private final int maxKeys;
    private final int shardCount;
    private final ConcurrentHashMap<Integer, ConcurrentHashMap<ByteKey, StoreEntry>> shards;
    private final AtomicInteger size;
    private volatile boolean closed;

    Keyspace(StoreAllocator allocator, int maxKeys, int shardCount) {
        this.allocator = Objects.requireNonNull(allocator, "allocator");
        if (maxKeys <= 0) {
            throw new IllegalArgumentException("maxKeys must be positive");
        }
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive");
        }
        this.maxKeys = maxKeys;
        this.shardCount = shardCount;
        this.shards = new ConcurrentHashMap<>();
        this.size = new AtomicInteger();
    }

    /** Returns the entry for {@code key}, or {@code null} if absent. */
    StoreEntry get(byte[] key) {
        Objects.requireNonNull(key, "key");
        ConcurrentHashMap<ByteKey, StoreEntry> shard = shards.get(shardFor(key));
        return shard == null ? null : shard.get(new ByteKey(key));
    }

    /**
     * Returns the existing entry for {@code key}, creating one with the given type envelope if
     * absent. Capacity is reserved atomically before the entry is created, so {@code maxKeys} is
     * an exact bound even under concurrent creators of distinct keys; a reservation is rolled
     * back when a concurrent creator wins the same key. Creating beyond {@code maxKeys} throws
     * {@link IllegalStateException}.
     */
    StoreEntry getOrCreate(byte[] key, CrdtType type, Hlc typeHlc) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(typeHlc, "typeHlc");
        requireOpen();
        ByteKey byteKey = new ByteKey(key);
        ConcurrentHashMap<ByteKey, StoreEntry> shard =
                shards.computeIfAbsent(shardFor(key), s -> new ConcurrentHashMap<>());
        StoreEntry existing = shard.get(byteKey);
        if (existing != null) {
            return existing;
        }
        reserve();
        StoreEntry entry = new StoreEntry(byteKey, type, typeHlc);
        StoreEntry raced = shard.putIfAbsent(byteKey, entry);
        if (raced != null) {
            size.decrementAndGet(); // a concurrent creator won; release our reservation
            return raced;
        }
        return entry;
    }

    /**
     * Removes the entry for {@code key} and frees its off-heap state, returning whether it was
     * present. The removed entry is not returned, so no caller can observe a freed buffer.
     */
    boolean remove(byte[] key) {
        Objects.requireNonNull(key, "key");
        requireOpen();
        ConcurrentHashMap<ByteKey, StoreEntry> shard = shards.get(shardFor(key));
        if (shard == null) {
            return false;
        }
        StoreEntry removed = shard.remove(new ByteKey(key));
        if (removed == null) {
            return false;
        }
        size.decrementAndGet();
        if (removed.state() != null) {
            allocator.free(removed.state());
        }
        return true;
    }

    /**
     * Returns up to {@code limit} entries of shard {@code shard} starting at {@code offset},
     * sorted by unsigned key bytes.
     */
    List<StoreEntry> entries(int shard, int offset, int limit) {
        if (shard < 0 || shard >= shardCount) {
            throw new IllegalArgumentException("shard out of range: " + shard);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative");
        }
        ConcurrentHashMap<ByteKey, StoreEntry> shardMap = shards.get(shard);
        if (shardMap == null || shardMap.isEmpty()) {
            return List.of();
        }
        List<Map.Entry<ByteKey, StoreEntry>> sorted = new ArrayList<>(shardMap.entrySet());
        sorted.sort(Map.Entry.comparingByKey());
        int from = Math.min(offset, sorted.size());
        int to = (int) Math.min((long) offset + limit, sorted.size());
        List<StoreEntry> result = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            result.add(sorted.get(i).getValue());
        }
        return List.copyOf(result);
    }

    /** Returns the number of live entries. */
    int size() {
        return size.get();
    }

    /** Returns the off-heap bytes retained by every live entry. */
    long bytes() {
        long total = 0L;
        for (ConcurrentHashMap<ByteKey, StoreEntry> shard : shards.values()) {
            for (StoreEntry entry : shard.values()) {
                total += entry.retainedBytes();
            }
        }
        return total;
    }

    /** Frees every entry's state, clears the index, and closes the allocator. */
    void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (ConcurrentHashMap<ByteKey, StoreEntry> shard : shards.values()) {
            for (StoreEntry entry : shard.values()) {
                if (entry.state() != null) {
                    allocator.free(entry.state());
                }
            }
            shard.clear();
        }
        shards.clear();
        size.set(0);
        allocator.close();
    }

    private int shardFor(byte[] key) {
        return Math.floorMod(Hashes.hash64(key), shardCount);
    }

    /**
     * Reserves one key slot, throwing when {@code maxKeys} is reached. The reservation is a CAS
     * on {@code size}, so two concurrent creators can never both observe room and overshoot.
     */
    private void reserve() {
        while (true) {
            int current = size.get();
            if (current >= maxKeys) {
                throw new IllegalStateException("key limit reached: " + maxKeys);
            }
            if (size.compareAndSet(current, current + 1)) {
                return;
            }
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("keyspace is closed");
        }
    }
}
