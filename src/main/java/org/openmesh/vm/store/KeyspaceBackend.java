package org.openmesh.vm.store;

import java.nio.ByteBuffer;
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
import org.openmesh.vm.transport.WireMessage;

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
 * <p>Writes are <strong>origin-stamped</strong>: every mutating op records its
 * {@code originKey = nodeId + ":" + storeEpoch} and a monotonic sequence in the entry's
 * {@link VersionVector}, and {@code COUNTER}/{@code SET} dots carry that origin, never the
 * applier's local id, so a retry routed to a different replica cannot add a second dot. The
 * single-node public methods stamp with this backend's own origin and a local sequence; the
 * cluster {@code Store} calls {@link #apply(byte[], WireMessage.StoreOpId, int, byte[])} with the
 * accepting node's origin and sequence, deduplicating through the version vector and a bounded
 * {@link DeltaLog}.</p>
 *
 * <p>The key-level tombstone flag and the deadline are last-writer-wins registers: the tombstone
 * is stamped by the entry's liveness HLC (advanced on create, delete, and recreate), and the
 * deadline by the {@code deadlineHlc}. {@link #merge} and {@link #mergeEntry} resolve both by HLC,
 * so a concurrent delete/recreate or expire/persist converges commutatively.</p>
 */
final class KeyspaceBackend implements StoreBackend {

    private static final int STRIPE_COUNT = 256;
    private static final int MAX_DESCRIBED_BYTES = 32;
    private static final byte[] EMPTY = new byte[0];

    private final String nodeId;
    private final long storeEpoch;
    private final String originKey;
    private final StoreOptions options;
    private final StoreAllocator allocator;
    private final Keyspace keyspace;
    private final ReentrantLock[] stripes;
    private final LongSupplier now;
    private final Object clockLock = new Object();
    private final AtomicLong dotSeq = new AtomicLong();
    private final DeltaLog deltaLog = new DeltaLog();

    /** The last stamp handed out, guarded by {@link #clockLock}. */
    private Hlc lastHlc;

    KeyspaceBackend(String nodeId, StoreOptions options) {
        this(nodeId, 0L, options, System::currentTimeMillis);
    }

    KeyspaceBackend(String nodeId, StoreOptions options, LongSupplier now) {
        this(nodeId, 0L, options, now);
    }

    KeyspaceBackend(String nodeId, long storeEpoch, StoreOptions options, LongSupplier now) {
        this.nodeId = requireNodeId(nodeId);
        this.storeEpoch = storeEpoch;
        this.originKey = DeltaLog.originKey(nodeId, storeEpoch);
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
        applyLocal(key, StoreOpcode.PUT, value);
        if (ttl != null) {
            applyLocal(key, StoreOpcode.EXPIRE, encodeLong(deadlineMillis(ttl)));
        }
    }

    @Override
    public long incr(byte[] key, long delta) {
        Objects.requireNonNull(key, "key");
        StoreEntry entry = applyLocal(key, StoreOpcode.INCR, encodeLong(delta));
        return PnCounter.decode(entry.state().toByteArray()).value();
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
        applyLocal(key, StoreOpcode.DELETE, EMPTY);
    }

    @Override
    public void add(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        applyLocal(key, StoreOpcode.SET_ADD, member);
    }

    @Override
    public void removeMember(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        applyLocal(key, StoreOpcode.SET_REMOVE, member);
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
        applyLocal(key, StoreOpcode.EXPIRE, encodeLong(deadlineMillis(ttl)));
    }

    @Override
    public void persist(byte[] key) {
        Objects.requireNonNull(key, "key");
        applyLocal(key, StoreOpcode.PERSIST, EMPTY);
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
                0,
                1);
    }

    /**
     * Applies a raw opcode stamped with {@code opId}'s origin and sequence, deduplicating a
     * retried op. The entry's version vector is the authoritative sequence check; a bounded
     * {@link DeltaLog} covers ops the vector cannot (a recreated or absent entry). Returns
     * {@code false} when the op was already applied (a duplicate), {@code true} when applied.
     */
    boolean apply(byte[] key, WireMessage.StoreOpId opId, int opcode, byte[] delta) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(delta, "delta");
        String origin = DeltaLog.originKey(opId);
        long seq = opId.seq();
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry != null && entry.versions().contains(origin, seq)) {
                return false;
            }
            if (deltaLog.contains(opId)) {
                return false;
            }
            StoreEntry result = applyOp(origin, seq, key, opcode, delta);
            if (result != null) {
                result.versions(result.versions().advance(origin, seq));
            }
            deltaLog.record(opId);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Applies a raw opcode, returning the entry after the apply, or {@code null} when the op is a
     * no-op that neither created nor changed an entry (SET_REMOVE/EXPIRE/PERSIST on an absent
     * key). Caller must hold the key lock and have already passed the dedupe check.
     */
    private StoreEntry applyOp(String origin, long seq, byte[] key, int opcode, byte[] delta) {
        switch (opcode) {
            case StoreOpcode.PUT -> {
                StoreEntry entry = resolveCreate(key, CrdtType.BYTES);
                LwwRegister.Value current = readRegister(entry);
                LwwRegister.Value next = new LwwRegister.Value(delta, tick(), false);
                if (current != null) {
                    next = LwwRegister.merge(current, next);
                }
                writeState(entry, LwwRegister.encode(next));
                entry.markLive(next.hlc()); // the value's HLC is the live stamp
                entry.deadline(StoreEntry.NO_DEADLINE, tick()); // put clears the deadline
                return entry;
            }
            case StoreOpcode.DELETE -> {
                StoreEntry entry = keyspace.get(key);
                if (entry == null) {
                    // Tombstone an absent key so a concurrent older write cannot resurrect it.
                    entry = createEntry(key, CrdtType.BYTES);
                }
                entry.markDeleted(tick());
                return entry;
            }
            case StoreOpcode.INCR -> {
                long deltaValue = decodeLong(delta);
                StoreEntry entry = resolveCreate(key, CrdtType.COUNTER);
                PnCounter counter = entry.state() == null
                        ? PnCounter.empty()
                        : PnCounter.decode(entry.state().toByteArray());
                writeState(entry, counter.add(origin, deltaValue).encode());
                entry.markLive(tick());
                return entry;
            }
            case StoreOpcode.SET_ADD -> {
                StoreEntry entry = resolveCreate(key, CrdtType.SET);
                OrSet set = entry.state() == null
                        ? OrSet.empty()
                        : OrSet.decode(entry.state().toByteArray());
                writeState(entry, set.add(delta, origin, seq).encode());
                entry.markLive(tick());
                return entry;
            }
            case StoreOpcode.SET_REMOVE -> {
                StoreEntry entry = keyspace.get(key);
                if (entry == null || entry.deleted()) {
                    return null;
                }
                requireType(entry, CrdtType.SET);
                if (entry.state() == null) {
                    return null;
                }
                OrSet set = OrSet.decode(entry.state().toByteArray());
                OrSet removed = set.remove(delta);
                if (removed != set) {
                    writeState(entry, removed.encode());
                }
                return entry;
            }
            case StoreOpcode.EXPIRE -> {
                long deadline = decodeLong(delta);
                StoreEntry entry = keyspace.get(key);
                if (entry == null) {
                    return null;
                }
                entry.deadline(deadline, tick());
                return entry;
            }
            case StoreOpcode.PERSIST -> {
                StoreEntry entry = keyspace.get(key);
                if (entry == null) {
                    return null;
                }
                entry.deadline(StoreEntry.NO_DEADLINE, tick()); // persist clears with a stamp
                return entry;
            }
            default -> throw new IllegalArgumentException("unknown store opcode: " + opcode);
        }
    }

    /** Applies a local write with this backend's own origin and a fresh monotonic sequence. */
    private StoreEntry applyLocal(byte[] key, int opcode, byte[] delta) {
        long seq = dotSeq.incrementAndGet();
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry result = applyOp(originKey, seq, key, opcode, delta);
            if (result != null) {
                result.versions(result.versions().advance(originKey, seq));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /** Returns the full state snapshot of {@code key}, or {@code null} when the key is absent. */
    EntryState snapshotFull(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            return entry == null ? null : EntryState.snapshot(entry);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the CRDT state snapshot of {@code key} as a {@code StoreState}, whose state bytes are
     * the private {@link EntryState} envelope. An absent key snapshots to an empty {@code BYTES}
     * state, which merges as a no-op.
     */
    WireMessage.StoreState snapshot(byte[] key) {
        EntryState snap = snapshotFull(key);
        if (snap == null) {
            return new WireMessage.StoreState(0L, key, CrdtType.BYTES.id(),
                    new Hlc(0, 0, nodeId).encode(), EMPTY, VersionVector.empty().encode(),
                    StoreEntry.NO_DEADLINE);
        }
        return snap.toStoreState(0L, key);
    }

    /**
     * Merges a {@code StoreState} into {@code key}: the type envelope resolves by the higher
     * {@code typeHlc}, the CRDT state merges per type, the version vectors merge, the tombstone
     * resolves by the liveness HLC, and the deadline resolves by the deadline HLC. Idempotent and
     * commutative. A legacy state without the envelope is merged conservatively (it never clears a
     * local tombstone or deadline).
     */
    void merge(WireMessage.StoreState state) {
        Objects.requireNonNull(state, "state");
        mergeEntry(state.key(), EntryState.fromStoreState(state));
    }

    /**
     * Merges a full {@link EntryState} into {@code key}, resolving the type envelope, CRDT state,
     * version vector, tombstone, and deadline by their HLC stamps.
     */
    void mergeEntry(byte[] key, EntryState remote) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(remote, "remote");
        if (remote.type == 0) {
            return; // absent/no-op state
        }
        CrdtType remoteType = CrdtType.of(remote.type);
        Hlc remoteTypeHlc = Hlc.decode(remote.typeHlc);
        VersionVector remoteVersions = VersionVector.decode(remote.versions);
        Hlc remoteTombstone = remote.tombstoneHlc == null ? null : Hlc.decode(remote.tombstoneHlc);
        Hlc remoteDeadlineHlc = remote.deadlineHlc == null ? null : Hlc.decode(remote.deadlineHlc);

        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null) {
                entry = createEntry(key, remoteType, remoteTypeHlc);
                if (remote.state.length > 0) {
                    writeState(entry, remote.state);
                }
                entry.versions(remoteVersions);
                mergeLiveness(entry, remote.deleted, remoteTombstone);
                mergeDeadline(entry, remote.deadlineMillis, remoteDeadlineHlc);
                return;
            }
            if (remoteTypeHlc.compareTo(entry.typeHlc()) > 0 && remoteType != entry.type()) {
                // The remote type envelope wins with a different type: discard the local state.
                VersionVector mergedVersions = entry.versions().merge(remoteVersions);
                keyspace.remove(key);
                entry = createEntry(key, remoteType, remoteTypeHlc);
                if (remote.state.length > 0) {
                    writeState(entry, remote.state);
                }
                entry.versions(mergedVersions);
                mergeLiveness(entry, remote.deleted, remoteTombstone);
                mergeDeadline(entry, remote.deadlineMillis, remoteDeadlineHlc);
                return;
            }
            boolean sameTypeHigherStamp = remoteType == entry.type()
                    && remoteTypeHlc.compareTo(entry.typeHlc()) > 0;
            if (remoteType == entry.type()) {
                mergeState(entry, remoteType, remote.state);
            }
            entry.versions(entry.versions().merge(remoteVersions));
            mergeLiveness(entry, remote.deleted, remoteTombstone);
            mergeDeadline(entry, remote.deadlineMillis, remoteDeadlineHlc);
            if (sameTypeHigherStamp) {
                adoptHigherTypeHlc(key, entry, remoteType, remoteTypeHlc);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Rebuilds {@code entry} with a higher {@code typeHlc} while the type stays the same. The type
     * stamp is fixed for an entry's life, so it is recreated; the merged CRDT state, version
     * vector, liveness (tombstone) stamp and deadline are carried over unchanged. Adopting the
     * higher stamp on a same-type merge keeps every replica's type envelope identical, so a later
     * delete+recreate with a new type resolves the same way on all of them instead of diverging in
     * the stamp gap.
     */
    private void adoptHigherTypeHlc(byte[] key, StoreEntry entry, CrdtType type, Hlc typeHlc) {
        byte[] state = entry.state() == null ? EMPTY : entry.state().toByteArray();
        VersionVector versions = entry.versions();
        boolean deleted = entry.deleted();
        Hlc tombstoneHlc = entry.tombstoneHlc();
        long deadlineMillis = entry.deadlineMillis();
        Hlc deadlineHlc = entry.deadlineHlc();

        keyspace.remove(key);
        StoreEntry rebuilt = createEntry(key, type, typeHlc);
        if (state.length > 0) {
            writeState(rebuilt, state);
        }
        rebuilt.versions(versions);
        if (deleted) {
            rebuilt.markDeleted(tombstoneHlc);
        } else {
            rebuilt.markLive(tombstoneHlc);
        }
        rebuilt.deadline(deadlineMillis, deadlineHlc);
    }

    private void mergeState(StoreEntry entry, CrdtType type, byte[] stateBytes) {
        if (stateBytes.length == 0) {
            return;
        }
        switch (type) {
            case BYTES -> {
                LwwRegister.Value remote = LwwRegister.decode(stateBytes);
                LwwRegister.Value local = readRegister(entry);
                LwwRegister.Value merged = local == null ? remote : LwwRegister.merge(local, remote);
                writeState(entry, LwwRegister.encode(merged));
            }
            case COUNTER -> {
                PnCounter remote = PnCounter.decode(stateBytes);
                PnCounter local = entry.state() == null
                        ? PnCounter.empty()
                        : PnCounter.decode(entry.state().toByteArray());
                writeState(entry, local.merge(remote).encode());
            }
            case SET -> {
                OrSet remote = OrSet.decode(stateBytes);
                OrSet local = entry.state() == null
                        ? OrSet.empty()
                        : OrSet.decode(entry.state().toByteArray());
                writeState(entry, local.merge(remote).encode());
            }
            default -> throw new UnsupportedOperationException(
                    "collection entry merge is not supported at key level: " + type);
        }
    }

    /**
     * Merges the tombstone flag by the liveness HLC. A {@code null} remote stamp means the metadata
     * is unknown (legacy state) and the local tombstone is left untouched.
     */
    private void mergeLiveness(StoreEntry entry, boolean remoteDeleted, Hlc remoteTombstone) {
        if (remoteTombstone == null) {
            return;
        }
        if (remoteTombstone.compareTo(entry.tombstoneHlc()) > 0) {
            if (remoteDeleted) {
                entry.markDeleted(remoteTombstone);
            } else {
                entry.markLive(remoteTombstone);
            }
        }
    }

    /**
     * Merges the deadline register by the deadline HLC. A {@code null} remote stamp means the
     * metadata is unknown (legacy state) and the local deadline is left untouched.
     */
    private void mergeDeadline(StoreEntry entry, long remoteDeadlineMillis, Hlc remoteDeadlineHlc) {
        if (remoteDeadlineHlc == null) {
            return;
        }
        Hlc local = entry.deadlineHlc();
        if (local == null || remoteDeadlineHlc.compareTo(local) > 0) {
            entry.deadline(remoteDeadlineMillis, remoteDeadlineHlc);
        }
    }

    /** Returns the raw encoded counter state, or {@code null} when absent/expired/deleted. */
    byte[] counterState(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            StoreEntry entry = keyspace.get(key);
            if (entry == null || entry.deleted() || isExpired(entry)) {
                return null;
            }
            requireType(entry, CrdtType.COUNTER);
            return entry.state() == null ? PnCounter.empty().encode() : entry.state().toByteArray();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Snapshots the key bytes of shard {@code shard} in stable unsigned-key order. The sorted key
     * list is a snapshot: a donor pages over it by index, so a concurrent write to the shard
     * cannot shift the order and make the pagination skip a key.
     */
    List<byte[]> shardKeys(int shard) {
        List<StoreEntry> entries = keyspace.entries(shard, 0, Integer.MAX_VALUE);
        List<byte[]> keys = new ArrayList<>(entries.size());
        for (StoreEntry entry : entries) {
            keys.add(entry.key().bytes());
        }
        return keys;
    }

    /**
     * Snapshots {@code key} as a {@code StoreState} for a range sync, or {@code null} when the key
     * is absent (e.g. removed concurrently with the donor scan).
     */
    WireMessage.StoreState snapshotForSync(byte[] key, long syncId) {
        EntryState snap = snapshotFull(key);
        return snap == null ? null : snap.toStoreState(syncId, key);
    }

    /** Returns whether the keyspace still holds an entry for {@code key} (live or tombstoned). */
    boolean hasEntry(byte[] key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            return keyspace.get(key) != null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Clears shard {@code shard}: removes every entry under its per-key lock and frees the
     * off-heap state. Used when a fenced node discards the shards it owns before resyncing.
     */
    void clearShard(int shard) {
        List<byte[]> keys = shardKeys(shard);
        for (byte[] key : keys) {
            ReentrantLock lock = lockFor(key);
            lock.lock();
            try {
                keyspace.remove(key);
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * Returns this backend's knowledge frontier for shard {@code shard}: the per-origin maximum
     * sequence across every entry (live or tombstoned) in the shard. This is the vector a peer
     * would have to dominate before this node may collect a tombstone in the shard.
     */
    VersionVector shardFrontier(int shard) {
        VersionVector frontier = VersionVector.empty();
        for (StoreEntry entry : keyspace.entries(shard, 0, Integer.MAX_VALUE)) {
            frontier = frontier.merge(entry.versions());
        }
        return frontier;
    }

    /**
     * Collects tombstones (and expired entries) in shard {@code shard} that every current replica
     * has converged on and that are older than {@code graceMillis}. {@code minFrontier} is the
     * per-origin minimum frontier across every current replica (this node included); a tombstone
     * is collectible only when {@code minFrontier} dominates its version vector. Returns the
     * number of entries physically removed. Live entries and not-yet-converged or too-young
     * tombstones are left untouched.
     */
    int collectTombstones(int shard, VersionVector minFrontier, long graceMillis, long nowMillis) {
        int collected = 0;
        List<byte[]> keys = shardKeys(shard);
        for (byte[] key : keys) {
            ReentrantLock lock = lockFor(key);
            lock.lock();
            try {
                StoreEntry entry = keyspace.get(key);
                if (entry == null || !isCollectible(entry, minFrontier, graceMillis, nowMillis)) {
                    continue;
                }
                keyspace.remove(key);
                collected++;
            } finally {
                lock.unlock();
            }
        }
        return collected;
    }

    /** Whether an entry is a tombstone (or expired) old enough and converged enough to collect. */
    private boolean isCollectible(StoreEntry entry, VersionVector minFrontier, long graceMillis,
            long nowMillis) {
        if (!entry.deleted() && !(entry.deadlineMillis() != StoreEntry.NO_DEADLINE
                && nowMillis >= entry.deadlineMillis())) {
            return false; // live entry: never collect
        }
        long age;
        if (entry.deleted()) {
            age = nowMillis - entry.tombstoneHlc().physicalMillis();
        } else {
            age = nowMillis - entry.deadlineMillis();
        }
        if (age < graceMillis) {
            return false; // younger than the grace: may still be resurrected
        }
        return minFrontier.dominates(entry.versions());
    }

    /** Closes the backing {@link Keyspace}, freeing every entry's off-heap state and the allocator.
     * Idempotent. Package-private: only the owning {@link Store} (which owns this backend) closes
     * it, as part of the node lifecycle.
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
     * creating it when absent, recreating it over a tombstone with a new type, or throwing a type
     * conflict when the key is live with a different type. A recreate over a tombstone of the same
     * type returns the tombstoned entry; the caller marks it live with a fresh stamp.
     */
    private StoreEntry resolveCreate(byte[] key, CrdtType type) {
        StoreEntry entry = keyspace.get(key);
        if (entry == null) {
            return createEntry(key, type);
        }
        if (entry.deleted()) {
            if (entry.type() == type) {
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
        return createEntry(key, type, tick());
    }

    private StoreEntry createEntry(byte[] key, CrdtType type, Hlc typeHlc) {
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

    private static byte[] encodeLong(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    private static long decodeLong(byte[] bytes) {
        if (bytes.length != Long.BYTES) {
            throw new IllegalArgumentException("expected 8-byte long delta, got " + bytes.length);
        }
        return ByteBuffer.wrap(bytes).getLong();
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
