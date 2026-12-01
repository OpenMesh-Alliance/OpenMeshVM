package org.openmesh.vm.store;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Single-node {@link StoreBackend} over a {@link Keyspace} and a {@link StoreAllocator}.
 *
 * <p>Every operation resolves the key's entry under one of a fixed stripe of locks (keyed by the
 * key hash, so the lock set never grows with the keyspace), checks the type envelope, applies the
 * CRDT, and re-encodes the result into the entry's {@link OffHeapBuffer}. {@code BYTES} writes are
 * last-writer-wins by a per-backend {@link Hlc}; {@code COUNTER} and {@code SET} writes mutate a
 * {@link PnCounter} and an {@link OrSet} respectively; {@code delete} writes a key-level
 * tombstone (a {@code deleted} flag orthogonal to the type); and expiry is the entry's deadline
 * register.</p>
 *
 * <p>This backend holds at most one replica, so {@link #awaitReplication} returns immediately for
 * one replica and fails for more. The entry's version vector stays empty until the cluster tasks
 * add per-origin sequencing.</p>
 */
final class KeyspaceBackend implements StoreBackend {

    private static final int STRIPE_COUNT = 256;
    private static final int MAX_DESCRIBED_BYTES = 32;

    private final String nodeId;
    private final StoreOptions options;
    private final StoreAllocator allocator;
    private final Keyspace keyspace;
    private final ReentrantLock[] stripes;
    private final LongSupplier now;
    private final Object clockLock = new Object();
    private final AtomicLong dotSeq = new AtomicLong();

    /** The last stamp handed out, guarded by {@link #clockLock}. */
    private Hlc lastHlc;

    KeyspaceBackend(String nodeId, StoreOptions options) {
        this(nodeId, options, System::currentTimeMillis);
    }

    KeyspaceBackend(String nodeId, StoreOptions options, LongSupplier now) {
        this.nodeId = requireNodeId(nodeId);
        this.options = Objects.requireNonNull(options, "options");
        this.allocator = new StoreAllocator(options.memoryBytes());
        this.keyspace = new Keyspace(allocator, options.maxKeys(), options.shardCount());
        this.stripes = new ReentrantLock[STRIPE_COUNT];
        for (int i = 0; i < STRIPE_COUNT; i++) {
            stripes[i] = new ReentrantLock();
        }
        this.now = Objects.requireNonNull(now, "now");
    }

    @Override
    public byte[] get(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted() || isExpired(entry)) {
                return null;
            }
            requireType(entry, CrdtType.BYTES);
            LwwRegister.Value value = readRegister(entry);
            return value == null ? null : value.bytes();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<byte[]> getAll(List<byte[]> keys) {
        Objects.requireNonNull(keys, "keys");
        List<byte[]> results = new ArrayList<>(keys.size());
        for (byte[] key : keys) {
            results.add(get(key));
        }
        return Collections.unmodifiableList(results);
    }

    @Override
    public void put(byte[] key, byte[] value) {
        put(key, value, null);
    }

    @Override
    public void put(byte[] key, byte[] value, Duration ttl) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = resolveCreate(key, CrdtType.BYTES);
            LwwRegister.Value current = readRegister(entry);
            LwwRegister.Value next = new LwwRegister.Value(value, tick(), false);
            if (current != null) {
                next = LwwRegister.merge(current, next);
            }
            writeState(entry, LwwRegister.encode(next));
            applyDeadline(entry, ttl);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long incr(byte[] key, long delta) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = resolveCreate(key, CrdtType.COUNTER);
            PnCounter counter = entry.state() == null
                    ? PnCounter.empty()
                    : PnCounter.decode(entry.state().toByteArray());
            PnCounter next = counter.add(nodeId, delta);
            writeState(entry, next.encode());
            return next.value();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long getCounter(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted() || isExpired(entry)) {
                return 0L;
            }
            requireType(entry, CrdtType.COUNTER);
            if (entry.state() == null) {
                return 0L;
            }
            return PnCounter.decode(entry.state().toByteArray()).value();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void delete(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null) {
                // Tombstone an absent key so a concurrent older write cannot resurrect it.
                createEntry(key, CrdtType.BYTES).markDeleted(tick());
                return;
            }
            // Key-level tombstone for any type; the deadline, if any, is preserved.
            entry.markDeleted(tick());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void add(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = resolveCreate(key, CrdtType.SET);
            OrSet set = entry.state() == null
                    ? OrSet.empty()
                    : OrSet.decode(entry.state().toByteArray());
            writeState(entry, set.add(member, nodeId, dotSeq.incrementAndGet()).encode());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void removeMember(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted()) {
                return;
            }
            requireType(entry, CrdtType.SET);
            if (entry.state() == null) {
                return;
            }
            OrSet set = OrSet.decode(entry.state().toByteArray());
            writeState(entry, set.remove(member).encode());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<byte[]> members(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted() || isExpired(entry) || entry.state() == null) {
                return List.of();
            }
            requireType(entry, CrdtType.SET);
            return OrSet.decode(entry.state().toByteArray()).members();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void expire(byte[] key, Duration ttl) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(ttl, "ttl");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry != null) {
                entry.deadline(deadlineMillis(ttl), tick());
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void persist(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry != null) {
                entry.deadline(StoreEntry.NO_DEADLINE, null);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Duration ttl(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted()) {
                return null;
            }
            long deadline = entry.deadlineMillis();
            if (deadline == StoreEntry.NO_DEADLINE) {
                return null;
            }
            long remaining = deadline - now.getAsLong();
            return remaining <= 0 ? null : Duration.ofMillis(remaining);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void awaitReplication(byte[] key, int replicas, Duration timeout) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(timeout, "timeout");
        if (replicas <= 1) {
            return;
        }
        throw new StoreUnavailableException(
                "single-node backend cannot await " + replicas + " replicas for key "
                        + describe(key));
    }

    @Override
    public StoreStats stats() {
        return new StoreStats(
                keyspace.size(),
                keyspace.bytes(),
                options.shardCount(),
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0);
    }

    /**
     * Closes the backing {@link Keyspace}, freeing every entry's off-heap state and the allocator.
     * Idempotent. Package-private: only the owning {@link Store} (which delegates all
     * {@link StoreBackend} operations to this backend) closes it, as part of the node lifecycle.
     */
    void close() {
        keyspace.close();
    }

    private ReentrantLock lockFor(byte[] key) {
        return stripes[Math.floorMod(Hashes.hash64(key), STRIPE_COUNT)];
    }

    private Hlc tick() {
        synchronized (clockLock) {
            lastHlc = Hlc.tick(lastHlc, now.getAsLong(), nodeId);
            return lastHlc;
        }
    }

    private boolean isExpired(StoreEntry entry) {
        long deadline = entry.deadlineMillis();
        return deadline != StoreEntry.NO_DEADLINE && now.getAsLong() >= deadline;
    }

    /**
     * Returns the entry to operate on for a create ({@code put}/{@code incr}/{@code add}),
     * creating it when absent, clearing a tombstone of the same type, recreating it over a
     * tombstone with a new type, or throwing a type conflict when the key is live with a
     * different type.
     */
    private StoreEntry resolveCreate(byte[] key, CrdtType type) {
        StoreEntry entry = keyspace.get(key);
        if (entry == null) {
            return createEntry(key, type);
        }
        if (entry.deleted()) {
            if (entry.type() == type) {
                entry.markLive();
                return entry;
            }
            // A later create with a newer HLC replaces the tombstone with a new type.
            keyspace.remove(key);
            return createEntry(key, type);
        }
        if (entry.type() != type) {
            throw typeMismatch(key, entry.type(), type);
        }
        return entry;
    }

    private StoreEntry createEntry(byte[] key, CrdtType type) {
        Hlc typeHlc = tick();
        try {
            return keyspace.getOrCreate(key, type, typeHlc);
        } catch (IllegalStateException e) {
            throw new StoreFullException("store is full creating key " + describe(key), e);
        }
    }

    private void writeState(StoreEntry entry, byte[] stateBytes) {
        try {
            entry.replaceState(stateBytes, allocator);
        } catch (IllegalStateException e) {
            throw new StoreFullException(
                    "store is full writing key " + describe(entry.key().bytes()), e);
        }
    }

    private void requireType(StoreEntry entry, CrdtType expected) {
        if (entry.type() != expected) {
            throw typeMismatch(entry.key().bytes(), entry.type(), expected);
        }
    }

    private static TypeMismatchException typeMismatch(byte[] key, CrdtType actual, CrdtType expected) {
        return new TypeMismatchException(
                "key " + describe(key) + " has type " + actual + ", not " + expected);
    }

    private void applyDeadline(StoreEntry entry, Duration ttl) {
        if (ttl == null) {
            entry.deadline(StoreEntry.NO_DEADLINE, null);
        } else {
            entry.deadline(deadlineMillis(ttl), tick());
        }
    }

    private long deadlineMillis(Duration ttl) {
        long nowMillis = now.getAsLong();
        long delta = ttl.toMillis();
        long deadline = nowMillis + delta;
        if (delta > 0 && deadline < nowMillis) {
            return Long.MAX_VALUE; // overflow: effectively never expires
        }
        if (delta < 0 && deadline > nowMillis) {
            return Long.MIN_VALUE; // underflow: already expired
        }
        return deadline;
    }

    private static LwwRegister.Value readRegister(StoreEntry entry) {
        OffHeapBuffer state = entry.state();
        return state == null ? null : LwwRegister.decode(state.toByteArray());
    }

    private static String requireNodeId(String nodeId) {
        Objects.requireNonNull(nodeId, "nodeId");
        if (nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
        return nodeId;
    }

    /**
     * Renders a key bounded and printable-safe. A leading namespace byte (the plain and
     * collection keyspaces) is stripped, so a plain user key renders as its text; the rest falls
     * back to hex when it contains non-printable bytes.
     */
    private static String describe(byte[] key) {
        int skip = key.length > 1 && key[0] >= 1 && key[0] <= 5 ? 1 : 0;
        byte[] body = Arrays.copyOfRange(key, skip, key.length);
        String text = new String(body, StandardCharsets.UTF_8);
        String rendered = !text.isEmpty() && isPrintableAscii(text)
                ? text
                : HexFormat.of().formatHex(body);
        if (rendered.length() > MAX_DESCRIBED_BYTES) {
            rendered = rendered.substring(0, MAX_DESCRIBED_BYTES) + "...";
        }
        return "\"" + rendered + "\" (" + (key.length - skip) + " bytes)";
    }

    private static boolean isPrintableAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7e) {
                return false;
            }
        }
        return true;
    }
}
