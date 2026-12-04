package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.openmesh.vm.transport.WireMessage;
import org.openmesh.vm.transport.WireSize;

/**
 * The store collaborator: the cluster-wide CRDT store as a component of {@code OpenMeshNode}.
 *
 * <p>This class is <strong>internal</strong>. It is constructed, started and closed only by the
 * node that owns it; the public surface is {@code OpenMeshNode#store()} (a {@link ClusterStore})
 * and the store snapshot on {@code OpenMeshNode#health()}. {@code Store} implements
 * {@link StoreBackend} so the node's {@link ClusterStore} facade and the single-node
 * {@link KeyspaceBackend} share one seam.</p>
 *
 * <p><strong>Write path (Task 12).</strong> A write is multi-master and origin-stamped: the
 * accepting node assigns {@code StoreOpId(selfId, storeEpoch, nextSeq)} from a monotonic counter,
 * and every retry carries the same id. The key's shard and live replica set are computed from the
 * {@link Ring} and {@link StoreMembership}; if no replica is live the write throws
 * {@link StoreUnavailableException}. When the accepting node is a replica it applies locally,
 * snapshots the resulting entry, and replicates the full state to the other replicas; otherwise it
 * forwards the raw {@code StoreOp} to the first live replica, which applies, snapshots, and
 * replicates, and the accepting node waits for that replica's ack. A receiver applies an op at
 * most once: the entry's version vector is the authoritative sequence check, backed by a bounded
 * {@link DeltaLog}.</p>
 *
 * <p><strong>Replication flow.</strong> The resulting full entry state travels to the other
 * replicas as a {@code StoreOp} carrying the internal {@code APPLY_STATE} opcode (see
 * {@link StoreOpcode}), so the op's {@code StoreOpId} — and therefore the accepting node's id —
 * stays attached; each receiving replica merges the state and acknowledges with a
 * {@code StoreOpAck} sent to {@code opId.nodeId()}. The state body is the {@link EntryState}
 * envelope, which carries the tombstone liveness stamp and the deadline HLC so a merge resolves
 * delete/recreate and expire/persist by HLC.</p>
 *
 * <p><strong>Durability.</strong> {@link #awaitReplication} counts the local/first-replica apply
 * as one ack and waits for {@code n} total acks within the timeout; an impossible count (more than
 * the live replicas) or an expired deadline throws {@link StoreUnavailableException}. A plain
 * write acks the caller after the local/first-replica apply and replicates to the remaining live
 * replicas asynchronously. A replica whose {@code send} fails is left a bounded {@link HintStore}
 * hint, replayed when it reconnects (discarded when it was fenced); anti-entropy repairs what a
 * hint misses.</p>
 *
 * <p><strong>Readiness (Task 14).</strong> Every {@code (node, shard)} is {@code UNBOOTSTRAPPED},
 * {@code SYNCING} or {@code READY} (see {@link ShardReadiness}). A node serves reads for a shard
 * only when {@code READY}; a read routes to the first ready replica and throws
 * {@link StoreUnavailableException} — never "not found" — when none is ready. A cold shard is
 * seeded by the first write it accepts; a replica newly entering a shard's set bootstraps it from
 * a ready donor with a {@code StoreRangeSync} request/reply ({@code BEGIN}/{@code ENTRIES}/
 * {@code END}), and a replica leaving the set stops serving but keeps its data as a donor.</p>
 */
public final class Store implements StoreBackend, AutoCloseable {

    private static final System.Logger LOG = System.getLogger(Store.class.getName());

    /** How long to wait for a peer's {@code STORE_HELLO} before excluding it as timed out. */
    static final long HELLO_TIMEOUT_MILLIS = 2_000L;

    /** How long a forwarded write waits for the first replica's {@code StoreOpAck}. */
    static final long WRITE_ACK_TIMEOUT_MILLIS = 5_000L;

    /** How long a counter read-back waits for the applier's {@code StoreReadReply}. */
    static final long READ_TIMEOUT_MILLIS = 5_000L;

    private static final byte[] EMPTY = new byte[0];

    /** The body of an {@code APPLY_STATE} op for an absent key: a type id of 0 means "no-op". */
    private static final byte[] ABSENT_BODY = ByteBuffer.allocate(Integer.BYTES).putInt(0).array();

    /**
     * Reserved {@code StoreReadReply} type signalling "this replica is not READY for the shard",
     * distinct from "not found" ({@code found=false}, valid type). The requester re-routes to the
     * next replica; if none is ready it throws {@link StoreUnavailableException}. The value is
     * negative so it can never collide with a real {@link CrdtType} id and needs no wire change.
     */
    private static final int NOT_READY_TYPE = -1;

    /** Marker carried by a {@code StoreOpAck.error} when a replica refuses a forwarded write. */
    private static final String NOT_READY = "not-ready";

    /** Soft bounds for the hint buffer (per-node). */
    private static final int MAX_HINTS = 100_000;
    private static final long MAX_HINT_BYTES = 256L << 20;

    /** How many times a forwarded write/read re-tries a replica that refused as not-ready. */
    private static final int FORWARD_RETRIES = 500;
    /** Delay between not-ready forward retries. */
    private static final long FORWARD_RETRY_MILLIS = 10L;

    /** How long an in-flight bootstrap may run before it is abandoned and retried. */
    private static final long SYNC_TIMEOUT_MILLIS = 10_000L;

    /** How many times a donor re-tries a paced send before dropping the page. */
    private static final int SEND_RETRIES = 8;

    // ---- StoreRangeSync reason values (stable wire ints) ----
    //
    // reason=REQUEST is the bootstrap request/reply flow this task implements: the requester sends
    // StoreRangeSync(reason=REQUEST, phase=BEGIN, empty entries); a ready donor streams
    // StoreRangeSync(reason=REQUEST, phase=ENTRIES, batches) then StoreRangeSync(..., phase=END,
    // empty); the requester acks StoreRangeSyncAck(phase=END). A donor that is not ready refuses
    // with StoreRangeSyncAck(phase=NAK). reason=FENCE is reserved for the anti-resurrection resync
    // a fenced peer must perform before serving (Task 16); it is documented here but not sent yet.

    /** {@code StoreRangeSync.reason}: a bootstrap request/reply. */
    private static final int REASON_REQUEST = 1;
    /** {@code StoreRangeSync.reason}: reserved — a fenced peer is told to discard and resync. */
    private static final int REASON_FENCE = 2;

    // ---- StoreRangeSync phase values (stable wire ints) ----

    /** Requester {@code ->} donor: "start streaming this shard range" (empty entries). */
    private static final int PHASE_BEGIN = 1;
    /** Donor {@code ->} requester: a paced batch of full {@code StoreState}s. */
    private static final int PHASE_ENTRIES = 2;
    /** Donor {@code ->} requester: "done" (empty entries); the requester acks this phase. */
    private static final int PHASE_END = 3;
    /** Donor {@code ->} requester (as an ack): "not ready / not a replica"; the requester aborts. */
    private static final int PHASE_NAK = 4;

    private final StoreOptions options;
    private final NodeServices services;
    private final String selfId;
    private final long storeEpoch;
    private final KeyspaceBackend backend;
    private final StoreMembership membership;
    private final Ring ring;
    private final ShardReadiness readiness;
    private final ClusterStore clusterStore;

    /** Shard-scoped anti-entropy and repair, driven by the maintenance scheduler (Task 15). */
    private final AntiEntropy antiEntropy;

    /** Dedicated executor for off-heap keyspace scans (digests and repair), so a scan never blocks
     * the per-peer data queue or the single-thread maintenance scheduler. Closed with the store. */
    private final ExecutorService scanExecutor;

    /** Monotonic per-process origin sequence; each write consumes one. Starts at 1. */
    private final AtomicLong opSeq = new AtomicLong();
    /** Monotonic request id for the counter read-back. */
    private final AtomicLong readSeq = new AtomicLong();
    /** Monotonic sync id for range-sync bootstraps. */
    private final AtomicLong syncSeq = new AtomicLong();

    /** Bounded hint buffer, replayed to a returning replica or discarded when it is fenced. */
    private final HintStore hints;

    /** Per-shard, per-peer acknowledged frontier: what each peer has converged on for a shard,
     * fed by anti-entropy digest matches and repair acks. Gates tombstone GC. Reset on fence/restart. */
    private final java.util.Map<Integer, java.util.Map<String, VersionVector>> peerFrontiers =
            new ConcurrentHashMap<>();

    /** Cursor for the paced, bounded background GC sweep, advanced one shard per tick. */
    private final AtomicLong gcCursor = new AtomicLong();

    /** In-flight replication tickets, keyed by op id for ack correlation. */
    private final java.util.Map<WireMessage.StoreOpId, ReplicationTicket> tickets =
            new ConcurrentHashMap<>();
    /** The latest write's replication ticket per key, for {@link #awaitReplication}. */
    private final java.util.Map<ByteKey, ReplicationTicket> lastWrite = new ConcurrentHashMap<>();
    /** Futures awaited by a routed read, keyed by request id. */
    private final java.util.Map<Long, CompletableFuture<WireMessage.StoreReadReply>> pendingReads =
            new ConcurrentHashMap<>();
    /** Futures awaited by a batch read, keyed by request id. */
    private final java.util.Map<Long, CompletableFuture<WireMessage.StoreReadBatchReply>> pendingBatches =
            new ConcurrentHashMap<>();
    /** In-flight bootstrap syncs, keyed by sync id. */
    private final java.util.Map<Long, PendingSync> pendingSyncs = new ConcurrentHashMap<>();
    /** Which shards this node was a replica of after the previous reconcile, to detect entering. */
    private boolean[] wasReplica;
    /** Serializes readiness/entering reconciliation across the hello (control) and heartbeat (data) queues. */
    private final Object reconcileLock = new Object();

    /** Peers we have replied to with our own hello this session; cleared on reconnect. */
    private final Set<String> repliedTo = ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, ScheduledFuture<?>> helloTimers = new ConcurrentHashMap<>();

    /** Periodic maintenance: hint expiry sweep and stale-bootstrap cleanup. */
    private ScheduledFuture<?> maintenanceTask;

    /** The next scheduled anti-entropy round (self-rescheduling with jitter). */
    private ScheduledFuture<?> antiEntropyTask;

    private volatile boolean started;
    private volatile boolean closed;

    public Store(StoreOptions options, NodeServices services) {
        this.options = Objects.requireNonNull(options, "options");
        this.services = Objects.requireNonNull(services, "services");
        this.selfId = Objects.requireNonNull(services.selfId(), "services.selfId()");
        this.membership = new StoreMembership(selfId, services.configuredPeers(),
                options.shardCount(), options.replicaFactor());
        this.storeEpoch = membership.storeEpoch();
        this.backend = new KeyspaceBackend(selfId, storeEpoch, options, System::currentTimeMillis);
        this.ring = new Ring(options.shardCount(), options.replicaFactor());
        this.readiness = new ShardReadiness(options.shardCount());
        this.wasReplica = new boolean[options.shardCount()];
        this.hints = new HintStore(options.hintTtl().toMillis(), MAX_HINTS, MAX_HINT_BYTES);
        this.clusterStore = new ClusterStore(this, options);
        this.scanExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.antiEntropy = new AntiEntropy(options, selfId, ring, membership, readiness, backend,
                services, this::markReadyOnData, this::recordShardAck, syncSeq, scanExecutor);
    }

    /** Marks the store started. Nothing else to start; timers and anti-entropy arrive later. */
    public void start() {
        if (started) {
            throw new IllegalStateException("store already started");
        }
        started = true;
        reconcileReadiness();
        // Periodic maintenance: sweep expired hints and abandon stale bootstraps.
        long sweepMillis = Math.max(50L, options.hintTtl().toMillis() / 2);
        try {
            maintenanceTask = services.maintenanceScheduler().scheduleAtFixedRate(
                    this::maintenanceSweep, sweepMillis, sweepMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] store maintenance sweep skipped during shutdown");
        }
        // Anti-entropy: one round per live peer every antiEntropyInterval, jittered per round so
        // peers do not exchange in lockstep. Each round is a one-shot that re-schedules itself.
        scheduleAntiEntropyRound();
    }

    /** Schedules the next anti-entropy round with per-round jitter, storing its future for cancel. */
    private void scheduleAntiEntropyRound() {
        if (closed) {
            return;
        }
        long interval = options.antiEntropyInterval().toMillis();
        long jitter = interval <= 1 ? 0
                : java.util.concurrent.ThreadLocalRandom.current().nextLong(0, interval / 2 + 1);
        try {
            antiEntropyTask = services.maintenanceScheduler().schedule(() -> {
                antiEntropy.runRound();
                scheduleAntiEntropyRound();
            }, interval + jitter, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] store anti-entropy round skipped during shutdown");
        }
    }

    /** The plain-key facade over this store, exposed to callers as {@code OpenMeshNode#store()}. */
    public ClusterStore store() {
        return clusterStore;
    }

    /** Test/observability hook: the number of pending replication tickets. */
    int pendingTicketCount() {
        return tickets.size();
    }

    /** Test/observability hook: the number of buffered hints across all targets. */
    int hintCount() {
        return hints.size();
    }

    /** Test/observability hook: the readiness state of {@code shard} on this node. */
    ShardReadiness.State readinessState(int shard) {
        return readiness.state(shard);
    }

    /** Test/observability hook: whether {@code shard} is {@code READY} on this node. */
    boolean isShardReady(int shard) {
        return readiness.isReady(shard);
    }

    /** Test/observability hook: runs one anti-entropy exchange with {@code peer}. */
    void runAntiEntropyOnce(String peer) {
        antiEntropy.runOnce(peer);
    }

    /** Test/observability hook: runs a full anti-entropy round over every live peer. */
    void runAntiEntropyRound() {
        antiEntropy.runRound();
    }

    /** Test/observability hook: shortens the exchange timeout so retries can be observed quickly. */
    void setAntiEntropyExchangeTimeoutMillis(long millis) {
        antiEntropy.setExchangeTimeoutMillis(millis);
    }

    /** Test/observability hook: in-flight anti-entropy exchanges plus key-digest accumulators. */
    int antiEntropyPendingCount() {
        return antiEntropy.pendingCount();
    }

    /** The process-scoped store epoch, advertised in {@code STORE_HELLO} (test accessor). */
    long storeEpoch() {
        return storeEpoch;
    }

    /** Test/observability hook: whether the keyspace still holds an entry for {@code key}. */
    boolean hasEntry(byte[] key) {
        return backend.hasEntry(key);
    }

    /**
     * Runs one deterministic GC sweep for {@code shard}: collects tombstones and expired entries
     * that are older than {@link StoreOptions#tombstoneGrace()} and that every current replica has
     * acknowledged (see {@link #recordShardAck}).
     */
    void gcOnce(int shard) {
        if (closed || !readiness.isReady(shard)) {
            return;
        }
        Set<String> live = membership.liveStoreNodes();
        List<String> replicas = ring.replicas(shard, live);
        VersionVector minFrontier = backend.shardFrontier(shard);
        java.util.Map<String, VersionVector> peers = peerFrontiers.get(shard);
        for (String replica : replicas) {
            if (replica.equals(selfId)) {
                continue;
            }
            VersionVector acked = peers == null ? null : peers.get(replica);
            if (acked == null) {
                return; // a current replica has not yet acknowledged: not safe to collect
            }
            minFrontier = minFrontier.min(acked);
        }
        backend.collectTombstones(shard, minFrontier, options.tombstoneGrace().toMillis(),
                System.currentTimeMillis());
    }

    /**
     * Records {@code peer}'s acknowledged frontier for {@code shard}, folded into any prior ack.
     * Fed by anti-entropy digest matches and repair acks; also the package-private hook a test uses
     * to force the convergence condition deterministically.
     */
    void recordShardAck(int shard, String peer, VersionVector frontier) {
        if (frontier == null || frontier.entries().isEmpty()) {
            frontier = VersionVector.empty();
        }
        peerFrontiers.computeIfAbsent(shard, s -> new ConcurrentHashMap<>())
                .merge(peer, frontier, VersionVector::merge);
    }

    /**
     * Forces the convergence condition for {@code shard}: records this node's current frontier as
     * acknowledged by every other current replica, so a {@link #gcOnce} sweep may collect the
     * shard's tombstones. Test-only helper for deterministic GC control.
     */
    void forceConverged(int shard) {
        VersionVector frontier = backend.shardFrontier(shard);
        for (String replica : ring.replicas(shard, membership.liveStoreNodes())) {
            if (!replica.equals(selfId)) {
                recordShardAck(shard, replica, frontier);
            }
        }
    }

    // ---- Membership and session events, fed by the owning node ----

    /**
     * A new transport session for {@code peer}: advertise our hello and arm the hello deadline.
     * The peer is not store-enabled until it returns a matching hello.
     */
    public void onPeerConnected(String peer) {
        if (closed || !services.configuredPeers().contains(peer)) {
            return;
        }
        repliedTo.remove(peer);
        sendHello(peer);
        armHelloDeadline(peer);
        // A peer that was declared dead reconnects as fenced (same epoch) or restarted (new
        // epoch); its queued hints are stale and must not be replayed. A short disconnect that
        // was never marked dead replays its hints in order. A peer declared dead and restarted is
        // covered here (isDead), and its remaining stale hints are dropped again at STORE_HELLO
        // when the new epoch is classified (restartPeer).
        if (membership.isDead(peer)) {
            hints.discard(peer);
        } else {
            for (WireMessage.StoreState state : hints.drain(peer)) {
                services.send(peer, state);
            }
        }
        // A pending bootstrap whose donor was unreachable is retried now that the peer is back.
        retryBootstraps(peer);
    }

    /** Refresh the live/dead view from the node after a heartbeat; never invent our own dead set. */
    public void onHeartbeat(String peer) {
        refreshMembership();
    }

    /** Refresh the live/dead view from the node after a leave. */
    public void onLeave(String peer) {
        refreshMembership();
    }

    /** Refresh the live/dead view from the node after a disconnect. */
    public void onPeerDisconnected(String peer) {
        refreshMembership();
    }

    /**
     * Handles one store frame from {@code from}. {@code STORE_HELLO} completes the handshake;
     * {@code STORE_OP}/{@code STORE_OP_ACK} drive the write path; {@code STORE_READ}/
     * {@code STORE_READ_REPLY} serve the counter read-back; the remaining store frames are decoded
     * and ignored (logged at {@code DEBUG}) until Tasks 13-15.
     */
    public void onMessage(String from, WireMessage message) {
        if (closed) {
            return;
        }
        if (message instanceof WireMessage.StoreHello hello) {
            handleHello(from, hello);
            return;
        }
        if (message instanceof WireMessage.StoreOp op) {
            handleOp(from, op);
            return;
        }
        if (message instanceof WireMessage.StoreOpAck ack) {
            handleOpAck(from, ack);
            return;
        }
        if (message instanceof WireMessage.StoreRead read) {
            handleRead(from, read);
            return;
        }
        if (message instanceof WireMessage.StoreReadReply reply) {
            handleReadReply(from, reply);
            return;
        }
        if (message instanceof WireMessage.StoreReadBatch batch) {
            handleReadBatch(from, batch);
            return;
        }
        if (message instanceof WireMessage.StoreReadBatchReply reply) {
            handleReadBatchReply(from, reply);
            return;
        }
        if (message instanceof WireMessage.StoreState state) {
            if (state.syncId() != 0) {
                // Anti-entropy repair (a full state delivered for a mismatching key).
                antiEntropy.onState(from, state);
            } else {
                handleState(from, state);
            }
            return;
        }
        if (message instanceof WireMessage.StoreShardDigest digest) {
            antiEntropy.onShardDigest(from, digest);
            return;
        }
        if (message instanceof WireMessage.StoreKeyDigest digest) {
            antiEntropy.onKeyDigest(from, digest);
            return;
        }
        if (message instanceof WireMessage.StoreStateAck ack) {
            antiEntropy.onStateAck(from, ack);
            return;
        }
        if (message instanceof WireMessage.StoreRangeSync sync) {
            handleRangeSync(from, sync);
            return;
        }
        if (message instanceof WireMessage.StoreRangeSyncAck ack) {
            handleRangeSyncAck(from, ack);
            return;
        }
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] store frame " + message.getClass().getSimpleName()
                        + " from " + from + " ignored until Tasks 14-15");
    }

    // ---- StoreBackend: reads route (LOCAL defaults to ONE); writes route ----

    @Override
    public byte[] get(byte[] key) {
        return get(key, ReadMode.LOCAL);
    }

    @Override
    public byte[] get(byte[] key, ReadMode mode) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mode, "mode");
        ensureOpen();
        return valueOf(key, readState(key, mode));
    }

    @Override
    public List<byte[]> getAll(List<byte[]> keys) {
        return getAll(keys, ReadMode.LOCAL);
    }

    @Override
    public List<byte[]> getAll(List<byte[]> keys, ReadMode mode) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(mode, "mode");
        ensureOpen();
        if (mode == ReadMode.MERGED) {
            // A merged batch merges per key; it cannot fan out through one per-shard batch.
            List<byte[]> results = new ArrayList<>(keys.size());
            for (byte[] key : keys) {
                results.add(valueOf(key, readState(key, mode)));
            }
            return java.util.Collections.unmodifiableList(results);
        }
        return batchRead(keys, mode);
    }

    @Override
    public void put(byte[] key, byte[] value) {
        put(key, value, null);
    }

    @Override
    public void put(byte[] key, byte[] value, Duration ttl) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        write(key, StoreOpcode.PUT, value);
        if (ttl != null) {
            write(key, StoreOpcode.EXPIRE, encodeLong(deadlineMillis(ttl)));
        }
    }

    @Override
    public long incr(byte[] key, long delta) {
        Objects.requireNonNull(key, "key");
        write(key, StoreOpcode.INCR, encodeLong(delta));
        return getCounter(key, ReadMode.ONE);
    }

    @Override
    public long getCounter(byte[] key) {
        return getCounter(key, ReadMode.ONE);
    }

    @Override
    public long getCounter(byte[] key, ReadMode mode) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mode, "mode");
        ensureOpen();
        return counterOf(key, readState(key, mode));
    }

    @Override
    public void delete(byte[] key) {
        Objects.requireNonNull(key, "key");
        write(key, StoreOpcode.DELETE, EMPTY);
    }

    @Override
    public void add(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        write(key, StoreOpcode.SET_ADD, member);
    }

    @Override
    public void removeMember(byte[] key, byte[] member) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(member, "member");
        write(key, StoreOpcode.SET_REMOVE, member);
    }

    @Override
    public List<byte[]> members(byte[] key) {
        return members(key, ReadMode.ONE);
    }

    @Override
    public List<byte[]> members(byte[] key, ReadMode mode) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mode, "mode");
        ensureOpen();
        return membersOf(key, readState(key, mode));
    }

    @Override
    public void expire(byte[] key, Duration ttl) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(ttl, "ttl");
        write(key, StoreOpcode.EXPIRE, encodeLong(deadlineMillis(ttl)));
    }

    @Override
    public void persist(byte[] key) {
        Objects.requireNonNull(key, "key");
        write(key, StoreOpcode.PERSIST, EMPTY);
    }

    @Override
    public Duration ttl(byte[] key) {
        return backend.ttl(key);
    }

    @Override
    public void awaitReplication(byte[] key, int replicas, Duration timeout) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(timeout, "timeout");
        if (replicas <= 1) {
            return;
        }
        ByteKey byteKey = new ByteKey(key);
        ReplicationTicket ticket = lastWrite.get(byteKey);
        if (ticket == null) {
            throw new StoreUnavailableException(
                    "no write in flight for key " + describe(key));
        }
        int shard = ring.shard(key);
        List<String> liveReplicas = ring.replicas(shard, membership.liveStoreNodes());
        if (liveReplicas.size() < replicas) {
            release(ticket);
            throw new StoreUnavailableException(
                    "only " + liveReplicas.size() + " live replicas for key " + describe(key)
                            + ", cannot await " + replicas);
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (ticket.monitor) {
            while (ticket.ackedCount() < replicas) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    release(ticket);
                    throw new StoreUnavailableException(
                            "timed out awaiting " + replicas + " replicas for key " + describe(key));
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(ticket.monitor, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    release(ticket);
                    throw new StoreUnavailableException(
                            "interrupted awaiting replication for key " + describe(key), e);
                }
            }
        }
        release(ticket);
    }

    @Override
    public StoreStats stats() {
        StoreStats local = backend.stats();
        int liveReplicas = Math.min(ring.replicaFactor(), membership.liveStoreNodes().size());
        int ready = 0;
        int syncing = 0;
        for (int shard = 0; shard < options.shardCount(); shard++) {
            switch (readiness.state(shard)) {
                case READY -> ready++;
                case SYNCING -> syncing++;
                default -> {
                }
            }
        }
        return new StoreStats(
                local.keys(),
                local.bytes(),
                local.shards(),
                ready,
                syncing,
                liveReplicas,
                local.deltasOut(),
                local.deltasDropped(),
                hints.size(),
                hints.bytes(),
                antiEntropy.repairs(),
                antiEntropy.repairAgeMillis(),
                antiEntropy.digestBytes(),
                local.collections(),
                local.indexBytes(),
                local.sweeps(),
                membership.liveStoreNodes().size());
    }

    /**
     * Closes the local backend. Does <strong>not</strong> shut down the node-owned maintenance
     * scheduler. Idempotent.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (maintenanceTask != null) {
            maintenanceTask.cancel(false);
            maintenanceTask = null;
        }
        if (antiEntropyTask != null) {
            antiEntropyTask.cancel(false);
            antiEntropyTask = null;
        }
        antiEntropy.close();
        scanExecutor.shutdownNow();
        for (ScheduledFuture<?> timer : helloTimers.values()) {
            timer.cancel(false);
        }
        helloTimers.clear();
        repliedTo.clear();
        for (CompletableFuture<WireMessage.StoreReadReply> pending : pendingReads.values()) {
            pending.completeExceptionally(new StoreException("store closed"));
        }
        pendingReads.clear();
        for (CompletableFuture<WireMessage.StoreReadBatchReply> pending : pendingBatches.values()) {
            pending.completeExceptionally(new StoreException("store closed"));
        }
        pendingBatches.clear();
        tickets.clear();
        lastWrite.clear();
        pendingSyncs.clear();
        backend.close();
    }

    // ---- Write path internals ----

    /** Fails fast on a closed store, so a read racing {@link #close()} never registers a pending read. */
    private void ensureOpen() {
        if (closed) {
            throw new StoreException("store is closed");
        }
    }

    private WireMessage.StoreOpId nextOpId() {
        return new WireMessage.StoreOpId(selfId, storeEpoch, opSeq.incrementAndGet());
    }

    /**
     * Routes one write: assign the origin, resolve the shard's live replica set, then apply
     * locally when this node is a {@code READY} replica or a cold replica seeding the shard,
     * otherwise forward to a ready replica. A forwarded write is acknowledged when one replica
     * applies.
     */
    private void write(byte[] key, int opcode, byte[] delta) {
        ensureOpen();
        WireMessage.StoreOpId opId = nextOpId();
        int shard = ring.shard(key);
        List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
        if (replicas.isEmpty()) {
            throw new StoreUnavailableException("no live replica for key " + describe(key));
        }
        ByteKey byteKey = new ByteKey(key);
        boolean selfReady = replicas.contains(selfId) && readiness.isReady(shard);
        // A cold replica (UNBOOTSTRAPPED) has no ready donor — its bootstrap NAKed — so it seeds
        // the shard with the first write. A SYNCING replica forwards to its ready donor.
        boolean selfCold = replicas.contains(selfId)
                && readiness.state(shard) == ShardReadiness.State.UNBOOTSTRAPPED;
        ReplicationTicket ticket = new ReplicationTicket(opId, byteKey, replicas.size(),
                (selfReady || selfCold) ? selfId : null);
        tickets.put(opId, ticket);
        lastWrite.put(byteKey, ticket);
        if (ticket.settled()) {
            // Already fully acknowledged (e.g. a single-node ring): nothing to await.
            tickets.remove(opId, ticket);
        }

        if (selfReady) {
            applyAndReplicate(key, opId, opcode, delta);
            return;
        }
        if (selfCold) {
            // Cold seed: apply first, then mark READY only after a successful apply.
            applyAndReplicate(key, opId, opcode, delta);
            readiness.markReady(shard);
            return;
        }
        // A SYNCING replica or a non-replica forwards to the first ready replica.
        if (forwardToReadyReplica(key, opId, opcode, delta, replicas, ticket)) {
            return;
        }
        release(ticket);
        throw new StoreUnavailableException("no ready replica for key " + describe(key));
    }

    /**
     * Forwards a raw op to each live replica in hash order until one applies it (and acks). A
     * replica that refuses as not-ready (it is {@code SYNCING}) is transient — the shard settles
     * to {@code UNBOOTSTRAPPED} (cold, seeds) or {@code READY} (bootstrapped) shortly — so the
     * loop retries a bounded number of times; a replica that is simply unreachable is skipped.
     */
    private boolean forwardToReadyReplica(byte[] key, WireMessage.StoreOpId opId, int opcode,
            byte[] delta, List<String> replicas, ReplicationTicket ticket) {
        WireMessage.StoreOp op = new WireMessage.StoreOp(opId, key, opcode, delta);
        for (int attempt = 0; attempt < FORWARD_RETRIES; attempt++) {
            boolean notReady = false;
            for (String replica : replicas) {
                if (replica.equals(selfId)) {
                    continue;
                }
                switch (forwardToReplica(replica, op, ticket)) {
                    case APPLIED -> {
                        return true;
                    }
                    case NOT_READY -> notReady = true;
                    case UNREACHABLE -> {
                        // try the next replica
                    }
                }
            }
            if (!notReady) {
                return false; // no replica refused as not-ready; nothing to wait out
            }
            if (attempt + 1 < FORWARD_RETRIES) {
                try {
                    Thread.sleep(FORWARD_RETRY_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * Sends {@code op} to {@code replica} and waits for that replica's ack, returning whether it
     * applied, refused as not-ready, or was unreachable.
     */
    private ForwardResult forwardToReplica(String replica, WireMessage.StoreOp op,
            ReplicationTicket ticket) {
        if (!services.send(replica, op)) {
            return ForwardResult.UNREACHABLE;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WRITE_ACK_TIMEOUT_MILLIS);
        synchronized (ticket.monitor) {
            while (!ticket.hasResponded(replica)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return ForwardResult.UNREACHABLE;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(ticket.monitor, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new StoreUnavailableException(
                            "write to " + describe(op.key()) + " interrupted", e);
                }
            }
        }
        return ticket.acked(replica) ? ForwardResult.APPLIED : ForwardResult.NOT_READY;
    }

    /** The outcome of one forwarded write. */
    private enum ForwardResult {
        /** The replica applied the op and acked ok. */
        APPLIED,
        /** The replica responded but refused (not ready, or a local apply error). */
        NOT_READY,
        /** The replica was unreachable or did not answer in time. */
        UNREACHABLE,
    }

    /**
     * Applies a raw op locally with its origin, snapshots the resulting entry, and replicates the
     * full state to every other live replica of the key's shard. A replica that cannot be reached
     * — {@code send} fails, or it is configured but not live — is left a bounded hint for replay;
     * anti-entropy repairs what a hint misses.
     */
    private void applyAndReplicate(byte[] key, WireMessage.StoreOpId opId, int opcode,
            byte[] delta) {
        backend.apply(key, opId, opcode, delta);
        EntryState snap = backend.snapshotFull(key);
        byte[] body = snap == null ? ABSENT_BODY : snap.encodeBody();
        int shard = ring.shard(key);
        Set<String> live = membership.liveStoreNodes();
        List<String> replicas = ring.replicas(shard, live);
        for (String replica : replicas) {
            if (replica.equals(selfId)) {
                continue;
            }
            if (!services.send(replica, new WireMessage.StoreOp(opId, key, StoreOpcode.APPLY_STATE,
                    body))) {
                if (snap != null) {
                    hints.add(replica, snap.toStoreState(0L, key));
                }
            }
        }
        // A configured replica that is currently not live (declared dead, or enabled but not yet
        // alive) also misses the delta; buffer a hint so it can catch up when it returns.
        if (snap != null) {
            for (String replica : ring.replicas(shard, membership.storeEnabledNodes())) {
                if (replica.equals(selfId) || live.contains(replica)) {
                    continue;
                }
                hints.add(replica, snap.toStoreState(0L, key));
            }
        }
    }

    /** Handles a {@code StoreOp}: apply a raw op and replicate, or merge a replicated state. */
    private void handleOp(String from, WireMessage.StoreOp op) {
        try {
            if (op.opcode() == StoreOpcode.APPLY_STATE) {
                backend.mergeEntry(op.key(), EntryState.decodeBody(op.delta()));
                markReadyOnData(op.key());
                if (op.opId().nodeId().equals(selfId)) {
                    // A write this node forwarded returned to us as a full state (we are a
                    // replica): we applied it, so acknowledge our own apply directly — the
                    // transport cannot deliver a self-addressed ack.
                    ReplicationTicket ticket = tickets.get(op.opId());
                    if (ticket != null) {
                        ticket.respond(selfId, true);
                    }
                    return;
                }
            } else {
                int shard = ring.shard(op.key());
                ShardReadiness.State state = readiness.state(shard);
                // A replica applies a forwarded write only when READY or seeding a cold shard; a
                // SYNCING replica (or a non-replica) refuses so the coordinator re-routes to the
                // ready donor.
                if (!ring.isReplica(shard, selfId, membership.liveStoreNodes())
                        || state == ShardReadiness.State.SYNCING) {
                    services.send(op.opId().nodeId(),
                            new WireMessage.StoreOpAck(op.key(), op.opId(), false, NOT_READY));
                    return;
                }
                applyAndReplicate(op.key(), op.opId(), op.opcode(), op.delta());
                if (state == ShardReadiness.State.UNBOOTSTRAPPED) {
                    // Cold shard: the accepting replica seeds on the first (forwarded) write.
                    // Mark READY only after the apply succeeds.
                    readiness.markReady(shard);
                }
            }
            services.send(op.opId().nodeId(), new WireMessage.StoreOpAck(op.key(), op.opId(),
                    true, null));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] failed to apply store op from " + from + ": " + e);
            services.send(op.opId().nodeId(), new WireMessage.StoreOpAck(op.key(), op.opId(),
                    false, String.valueOf(e.getMessage())));
        }
    }

    private void handleOpAck(String from, WireMessage.StoreOpAck ack) {
        ReplicationTicket ticket = tickets.get(ack.opId());
        if (ticket != null) {
            // A failed ack still settles the ticket (so it cannot leak), but it is not counted as
            // a successful ack, so awaitReplication keeps waiting and lets its timeout decide.
            ticket.respond(from, ack.ok());
            if (ticket.settled()) {
                tickets.remove(ack.opId(), ticket);
            }
        }
    }

    // ---- Read path (Task 13): LOCAL / ONE / MERGED reads, batch reads, read repair ----

    /**
     * Reads the entry state of {@code key} under {@code mode}. {@code LOCAL} and {@code ONE}
     * serve locally when this node is in the shard's live replica set and otherwise forward to
     * the first replica; {@code MERGED} queries every reachable replica and merges. Returns
     * {@code null} for an absent key.
     */
    private EntryState readState(byte[] key, ReadMode mode) {
        int shard = ring.shard(key);
        List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
        if (replicas.isEmpty()) {
            throw new StoreUnavailableException("no live replica for key " + describe(key));
        }
        if (mode == ReadMode.MERGED) {
            return mergedRead(key, replicas);
        }
        if (replicas.contains(selfId) && readiness.isReady(shard)) {
            return backend.snapshotFull(key);
        }
        return readFromReadyReplica(key, replicas, mode);
    }

    /**
     * Routes a {@code LOCAL}/{@code ONE} read to the first replica that is {@code READY}, in hash
     * order. A replica that answers "not ready" (it is {@code SYNCING}) or is unreachable is
     * skipped, and the loop retries briefly so a read does not fail against a transient bootstrap
     * in flight; if none is ready and reachable the read throws {@link StoreUnavailableException}
     * — never a silent "not found".
     */
    private EntryState readFromReadyReplica(byte[] key, List<String> replicas, ReadMode mode) {
        for (int attempt = 0; attempt < FORWARD_RETRIES; attempt++) {
            StoreUnavailableException last = null;
            boolean notReady = false;
            for (String replica : replicas) {
                if (replica.equals(selfId)) {
                    continue; // self is not READY here (checked by the caller)
                }
                try {
                    return readFromReplica(key, replica, mode);
                } catch (NotReadyException e) {
                    notReady = true; // not a read target yet; the shard is settling
                } catch (StoreUnavailableException e) {
                    last = e; // unreachable or timed out; try the next replica
                }
            }
            if (!notReady) {
                if (last != null) {
                    throw last;
                }
                throw new StoreUnavailableException("no ready replica for key " + describe(key));
            }
            if (attempt + 1 < FORWARD_RETRIES) {
                try {
                    Thread.sleep(FORWARD_RETRY_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new StoreUnavailableException(
                            "read of " + describe(key) + " interrupted", e);
                }
            }
        }
        throw new StoreUnavailableException("no ready replica for key " + describe(key));
    }

    /** Queries one replica for the full entry state, awaiting its {@code StoreReadReply}. */
    private EntryState readFromReplica(byte[] key, String target, ReadMode mode) {
        long requestId = readSeq.incrementAndGet();
        CompletableFuture<WireMessage.StoreReadReply> future = new CompletableFuture<>();
        pendingReads.put(requestId, future);
        if (!services.send(target, new WireMessage.StoreRead(key, requestId, mode.id()))) {
            pendingReads.remove(requestId);
            throw new StoreUnavailableException(
                    "cannot reach replica " + target + " for read of " + describe(key));
        }
        try {
            return toEntryState(future.get(READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS), key);
        } catch (TimeoutException e) {
            throw new StoreUnavailableException(
                    "read of " + describe(key) + " timed out awaiting replica " + target, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StoreUnavailableException(
                    "read of " + describe(key) + " interrupted", e);
        } catch (ExecutionException e) {
            throw new StoreUnavailableException(
                    "read of " + describe(key) + " failed", e.getCause());
        } finally {
            pendingReads.remove(requestId);
        }
    }

    /**
     * Queries every reachable replica (the local replica included) and merges their full entry
     * states. A replica that is unreachable is skipped and left for anti-entropy; if none is
     * reachable the read throws {@link StoreUnavailableException}. Any replica whose returned
     * state is behind the merge is repaired with the merged {@code StoreState}, without blocking
     * the caller on the repair.
     */
    private EntryState mergedRead(byte[] key, List<String> replicas) {
        EntryState merged = null;
        int reached = 0;
        List<ReplicaState> states = new ArrayList<>(replicas.size());
        int shard = ring.shard(key);
        for (String replica : replicas) {
            EntryState state;
            if (replica.equals(selfId)) {
                if (!readiness.isReady(shard)) {
                    continue; // self is not a read target
                }
                state = backend.snapshotFull(key);
                reached++;
            } else {
                try {
                    state = readFromReplica(key, replica, ReadMode.MERGED);
                    reached++;
                } catch (NotReadyException e) {
                    continue; // not a read target
                } catch (StoreUnavailableException e) {
                    continue; // unreachable: merge what is reachable; anti-entropy repairs later
                }
            }
            states.add(new ReplicaState(replica, state));
            merged = EntryState.merge(merged, state);
        }
        if (reached == 0) {
            throw new StoreUnavailableException("no reachable ready replica for key " + describe(key));
        }
        for (ReplicaState replica : states) {
            if (replica.replica.equals(selfId) || merged == null
                    || EntryState.sameContent(merged, replica.state)) {
                continue;
            }
            // Read repair: the merged state dominates this replica's state; push it and return.
            services.send(replica.replica, merged.toStoreState(0L, key));
        }
        return merged;
    }

    /** Routes a batch of {@code LOCAL}/{@code ONE} reads by shard, split at the batch caps. */
    private List<byte[]> batchRead(List<byte[]> keys, ReadMode mode) {
        Map<String, List<byte[]>> byReplica = new LinkedHashMap<>();
        for (byte[] key : keys) {
            int shard = ring.shard(key);
            List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
            if (replicas.isEmpty()) {
                throw new StoreUnavailableException("no live replica for key " + describe(key));
            }
            String target;
            if (replicas.contains(selfId) && readiness.isReady(shard)) {
                target = selfId;
            } else {
                target = replicas.get(0);
            }
            byReplica.computeIfAbsent(target, ignored -> new ArrayList<>()).add(key);
        }
        Map<ByteKey, byte[]> values = new java.util.HashMap<>();
        for (Map.Entry<String, List<byte[]>> group : byReplica.entrySet()) {
            if (group.getKey().equals(selfId)) {
                for (byte[] key : group.getValue()) {
                    values.put(new ByteKey(key), backend.get(key));
                }
            } else {
                fetchBatch(group.getKey(), group.getValue(), mode, values);
            }
        }
        List<byte[]> results = new ArrayList<>(keys.size());
        for (byte[] key : keys) {
            results.add(values.get(new ByteKey(key)));
        }
        return java.util.Collections.unmodifiableList(results);
    }

    /** Fetches one replica's keys in capped batches, re-requesting the remainder on truncation. */
    private void fetchBatch(String target, List<byte[]> keys, ReadMode mode,
            Map<ByteKey, byte[]> values) {
        int maxKeys = options.maxBatchKeys();
        long maxBytes = options.maxBatchBytes();
        int cursor = 0;
        while (cursor < keys.size()) {
            List<byte[]> batch = new ArrayList<>();
            long requestBytes = 0;
            while (cursor < keys.size() && batch.size() < maxKeys) {
                byte[] key = keys.get(cursor);
                long size = 4L + key.length;
                if (!batch.isEmpty() && requestBytes + size > maxBytes) {
                    break;
                }
                batch.add(key);
                requestBytes += size;
                cursor++;
            }
            if (batch.isEmpty()) {
                // A single key whose own bytes exceed the cap is still sent on its own.
                batch.add(keys.get(cursor));
                cursor++;
            }
            WireMessage.StoreReadBatchReply reply = requestBatch(target, batch, mode);
            int mapped = Math.min(batch.size(), reply.entries().size());
            for (int i = 0; i < mapped; i++) {
                byte[] key = batch.get(i);
                try {
                    values.put(new ByteKey(key),
                            valueOf(key, toEntryState(reply.entries().get(i), key)));
                } catch (NotReadyException e) {
                    // This replica is not ready for the key; fall through to the single-read
                    // path, which routes to the next ready replica in the shard's set.
                    values.put(new ByteKey(key), valueOf(key, readState(key, mode)));
                }
            }
            if (reply.truncated()) {
                // The replica answered fewer keys than requested; re-request the remainder.
                cursor -= batch.size() - mapped;
            }
        }
    }

    /** Sends one {@code StoreReadBatch} and awaits its reply. */
    private WireMessage.StoreReadBatchReply requestBatch(String target, List<byte[]> batch,
            ReadMode mode) {
        long requestId = readSeq.incrementAndGet();
        CompletableFuture<WireMessage.StoreReadBatchReply> future = new CompletableFuture<>();
        pendingBatches.put(requestId, future);
        int maxBytes = (int) Math.min(options.maxBatchBytes(), Integer.MAX_VALUE);
        if (!services.send(target, new WireMessage.StoreReadBatch(requestId, mode.id(),
                List.copyOf(batch), maxBytes))) {
            pendingBatches.remove(requestId);
            throw new StoreUnavailableException(
                    "cannot reach replica " + target + " for batch read");
        }
        try {
            return future.get(READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new StoreUnavailableException(
                    "batch read timed out awaiting replica " + target, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StoreUnavailableException("batch read interrupted", e);
        } catch (ExecutionException e) {
            throw new StoreUnavailableException("batch read failed", e.getCause());
        } finally {
            pendingBatches.remove(requestId);
        }
    }

    /** Serves a {@code StoreRead} from the local entry, carrying the full state envelope. */
    private void handleRead(String from, WireMessage.StoreRead read) {
        try {
            services.send(from, readReply(read.requestId(), read.key()));
        } catch (RuntimeException e) {
            services.send(from, new WireMessage.StoreReadReply(read.requestId(), false,
                    CrdtType.BYTES.id(), EMPTY, EMPTY, EMPTY, StoreEntry.NO_DEADLINE));
        }
    }

    /** Serves a {@code StoreReadBatch} from the local keyspace, truncating at the byte cap. */
    private void handleReadBatch(String from, WireMessage.StoreReadBatch batch) {
        try {
            List<WireMessage.StoreReadReply> entries = new ArrayList<>();
            long bytes = 0;
            boolean truncated = false;
            for (byte[] key : batch.keys()) {
                WireMessage.StoreReadReply reply = readReply(batch.requestId(), key);
                long size = WireSize.estimate(reply);
                if (!entries.isEmpty() && bytes + size > batch.maxBytes()) {
                    truncated = true;
                    break;
                }
                entries.add(reply);
                bytes += size;
            }
            services.send(from, new WireMessage.StoreReadBatchReply(batch.requestId(), entries,
                    truncated));
        } catch (RuntimeException e) {
            // A batch reply cannot carry an error field, so an empty non-truncated reply would be
            // misread by the requester as "all keys were absent". Fail loudly instead: log and
            // rethrow so the reply is never sent and the requester's timeout surfaces the failure.
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] failed to serve store batch read from " + from + ": " + e, e);
            throw e;
        }
    }

    /** Reads the local entry as a {@code StoreReadReply}, absent keys reporting {@code found=false}. */
    private WireMessage.StoreReadReply readReply(long requestId, byte[] key) {
        int shard = ring.shard(key);
        if (!readiness.isReady(shard)) {
            // Not ready: refuse with a reserved type so the requester re-routes instead of
            // mistaking our absence of data for "not found".
            return new WireMessage.StoreReadReply(requestId, false, NOT_READY_TYPE, EMPTY,
                    EMPTY, EMPTY, StoreEntry.NO_DEADLINE);
        }
        EntryState snap = backend.snapshotFull(key);
        if (snap == null) {
            return new WireMessage.StoreReadReply(requestId, false, CrdtType.BYTES.id(), EMPTY,
                    EMPTY, EMPTY, StoreEntry.NO_DEADLINE);
        }
        return new WireMessage.StoreReadReply(requestId, true, snap.type, snap.typeHlc,
                snap.encodeEnvelope(), snap.versions, snap.deadlineMillis);
    }

    private void handleReadReply(String from, WireMessage.StoreReadReply reply) {
        CompletableFuture<WireMessage.StoreReadReply> future = pendingReads.remove(reply.requestId());
        if (future != null) {
            future.complete(reply);
        }
    }

    private void handleReadBatchReply(String from, WireMessage.StoreReadBatchReply reply) {
        CompletableFuture<WireMessage.StoreReadBatchReply> future =
                pendingBatches.remove(reply.requestId());
        if (future != null) {
            future.complete(reply);
        }
    }

    /** Merges a read-repair {@code StoreState} into the local entry. */
    private void handleState(String from, WireMessage.StoreState state) {
        try {
            backend.merge(state);
            markReadyOnData(state.key());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] failed to merge store state from " + from + ": " + e);
        }
    }

    /** Converts a {@code StoreReadReply} into the entry state it carries (null when absent). */
    private static EntryState toEntryState(WireMessage.StoreReadReply reply, byte[] key) {
        if (reply.type() == NOT_READY_TYPE) {
            throw new NotReadyException();
        }
        if (!reply.found()) {
            return null;
        }
        return EntryState.fromStoreState(new WireMessage.StoreState(0L, key, reply.type(),
                reply.typeHlc(), reply.state(), reply.versions(), reply.deadline()));
    }

    /** Extracts the {@code BYTES} value from an entry state, or {@code null} when absent. */
    private byte[] valueOf(byte[] key, EntryState state) {
        if (state == null || state.deleted || isExpired(state)) {
            return null;
        }
        if (state.type != CrdtType.BYTES.id()) {
            throw typeMismatch(key, state.type, CrdtType.BYTES);
        }
        if (state.state.length == 0) {
            return null;
        }
        return LwwRegister.decode(state.state).bytes();
    }

    /** Extracts the {@code COUNTER} value from an entry state, or {@code 0} when absent. */
    private long counterOf(byte[] key, EntryState state) {
        if (state == null || state.deleted || isExpired(state)) {
            return 0L;
        }
        if (state.type != CrdtType.COUNTER.id()) {
            throw typeMismatch(key, state.type, CrdtType.COUNTER);
        }
        return state.state.length == 0 ? 0L : PnCounter.decode(state.state).value();
    }

    /** Extracts the {@code SET} members from an entry state, or an empty list when absent. */
    private List<byte[]> membersOf(byte[] key, EntryState state) {
        if (state == null || state.deleted || isExpired(state)) {
            return List.of();
        }
        if (state.type != CrdtType.SET.id()) {
            throw typeMismatch(key, state.type, CrdtType.SET);
        }
        return state.state.length == 0 ? List.of() : OrSet.decode(state.state).members();
    }

    /** Returns whether an entry state's deadline has passed. */
    private boolean isExpired(EntryState state) {
        long deadline = state.deadlineMillis;
        return deadline != StoreEntry.NO_DEADLINE && System.currentTimeMillis() >= deadline;
    }

    private static TypeMismatchException typeMismatch(byte[] key, int actual, CrdtType expected) {
        return new TypeMismatchException("key " + describe(key) + " has type " + actual
                + ", not " + expected);
    }

    /** A replica and the state it returned for a merged read. */
    private record ReplicaState(String replica, EntryState state) {
    }

    // ---- Handshake internals ----

    private void handleHello(String from, WireMessage.StoreHello hello) {
        if (!hello.nodeId().equals(from)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting STORE_HELLO from " + from + " claiming "
                            + hello.nodeId());
            return;
        }
        cancelHelloDeadline(from);
        if (hello.replicaFactor() != options.replicaFactor()
                || hello.shardCount() != options.shardCount()) {
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] store topology mismatch with " + from + ": peer has "
                            + "replicaFactor=" + hello.replicaFactor() + " shardCount="
                            + hello.shardCount() + ", this node has replicaFactor="
                            + options.replicaFactor() + " shardCount=" + options.shardCount()
                            + "; excluding " + from + " from the store");
            membership.onHello(from, hello.storeEpoch(), hello.replicaFactor(), hello.shardCount());
            return;
        }
        membership.onHello(from, hello.storeEpoch(), hello.replicaFactor(), hello.shardCount());
        // Classify and act on lifecycle transitions the hello revealed: a peer we declared dead
        // and that returned with the same epoch is fenced; a peer with a new epoch restarted.
        for (String fenced : membership.takeFenced()) {
            fencePeer(fenced);
        }
        for (String restarted : membership.takeRestarted()) {
            restartPeer(restarted);
        }
        // Reply with our own hello once per session; the per-peer flag prevents an echo loop.
        if (repliedTo.add(from)) {
            sendHello(from);
        }
        // A newly enabled peer changes the live set and therefore the replica sets: re-derive
        // readiness for every shard.
        reconcileReadiness();
    }

    private void sendHello(String peer) {
        if (closed) {
            return;
        }
        services.send(peer, new WireMessage.StoreHello(selfId, storeEpoch,
                options.replicaFactor(), options.shardCount(), List.of()));
    }

    private void armHelloDeadline(String peer) {
        try {
            ScheduledFuture<?> previous = helloTimers.put(peer,
                    services.maintenanceScheduler().schedule(
                            () -> helloTimedOut(peer), HELLO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
            if (previous != null) {
                previous.cancel(false);
            }
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] store hello deadline for " + peer
                            + " skipped during shutdown");
        }
    }

    private void cancelHelloDeadline(String peer) {
        ScheduledFuture<?> timer = helloTimers.remove(peer);
        if (timer != null) {
            timer.cancel(false);
        }
    }

    private void helloTimedOut(String peer) {
        helloTimers.remove(peer);
        if (closed) {
            return;
        }
        membership.exclude(peer);
        // A peer that never hellos (or has no store at all) is a routine exclusion, not an error.
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] no STORE_HELLO from " + peer + " within "
                        + HELLO_TIMEOUT_MILLIS + " ms; excluding it from the store");
    }

    /**
     * Handles a peer we declared dead returning with the <em>same</em> epoch. Its buffered hints
     * carry deltas it may have missed, but it must not push stale data back, so they are discarded
     * and the peer is told (with a {@code STORE_RANGE_SYNC} carrying {@code reason=FENCE}) to
     * discard the shards it owns and resync from a live replica before serving.
     */
    private void fencePeer(String peer) {
        hints.discard(peer);
        clearPeerAcks(peer);
        long syncId = syncSeq.incrementAndGet();
        services.send(peer, new WireMessage.StoreRangeSync(syncId, REASON_FENCE, 0,
                options.shardCount(), PHASE_BEGIN, List.of()));
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] fenced returning peer " + peer + "; requested resync");
    }

    /**
     * Handles a peer that restarted with a new epoch. Its previous life's data is gone and its
     * queued hints are stale old-epoch deltas, so both are dropped. The restarted peer resyncs its
     * own shards (it starts empty and bootstraps), so no further action is needed here.
     */
    private void restartPeer(String peer) {
        hints.discard(peer);
        clearPeerAcks(peer);
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] peer " + peer + " restarted (new epoch); discarded stale hints");
    }

    /** Drops every acknowledged frontier recorded for {@code peer} across all shards. */
    private void clearPeerAcks(String peer) {
        for (java.util.Map<String, VersionVector> byPeer : peerFrontiers.values()) {
            byPeer.remove(peer);
        }
    }

    private void refreshMembership() {
        if (closed) {
            return;
        }
        membership.tick(services.alivePeers(), services.deadPeers());
        reconcileReadiness();
    }

    /** Removes a ticket from both the per-op and per-key maps once it is no longer needed. */
    private void release(ReplicationTicket ticket) {
        tickets.remove(ticket.opId, ticket);
        lastWrite.remove(ticket.key, ticket);
    }

    // ---- Readiness and bootstrap ----

    /**
     * Re-derives every shard's readiness from the current live set. A shard this node is no longer
     * a replica of stops serving (it is simply not in the replica set any more) but, if it still
     * holds the data, stays {@code READY} as a bootstrap donor; a shard it is a replica of but does
     * not yet hold is either marked {@code READY} (a true single-node store, the only holder) or
     * bootstrapped from a ready donor. A cold shard — no ready donor — stays
     * {@code UNBOOTSTRAPPED} until the first write seeds it.
     *
     * <p>A shard is bootstrapped only when this node <em>enters</em> its replica set (it was not a
     * replica after the previous reconcile and is one now). This avoids re-bootstrapping every cold
     * shard on every heartbeat — the repeated {@code BEGIN}/{@code NAK} churn that would otherwise
     * race the first write — while still catching a node that joins later.</p>
     */
    private void reconcileReadiness() {
        if (closed) {
            return;
        }
        synchronized (reconcileLock) {
            reconcileReadinessLocked();
        }
    }

    private void reconcileReadinessLocked() {
        Set<String> live = membership.liveStoreNodes();
        boolean alone = live.size() == 1;
        boolean singleNodeStore = services.configuredPeers().isEmpty();

        boolean[] nowReplica = new boolean[options.shardCount()];
        if (!alone || singleNodeStore) {
            for (int shard = 0; shard < options.shardCount(); shard++) {
                nowReplica[shard] = ring.isReplica(shard, selfId, live);
            }
        }
        // When alone but not a single-node store (peers configured but not connected), the replica
        // set is undefined: nowReplica stays all-false until a peer appears.

        for (int shard = 0; shard < options.shardCount(); shard++) {
            boolean replica = nowReplica[shard];
            boolean was = wasReplica[shard];
            if (replica && !was) {
                if (singleNodeStore) {
                    readiness.markReady(shard);
                } else if (readiness.state(shard) == ShardReadiness.State.UNBOOTSTRAPPED) {
                    // Entered the set: fetch from a ready donor. A READY shard that re-enters (the
                    // node kept it as a donor while it was alone) stays READY — it must not be
                    // dropped to SYNCING/UNBOOTSTRAPPED by a re-bootstrap. A cold cluster has no
                    // ready donor, so the donor NAKs and the shard returns to UNBOOTSTRAPPED, where
                    // the first write seeds it; a restarted or late-joining node finds a ready donor
                    // and bootstraps before serving.
                    bootstrapShard(shard);
                }
            } else if (!replica && was) {
                // Left the set: keep a READY shard as a donor, abandon an in-flight bootstrap.
                if (readiness.state(shard) == ShardReadiness.State.SYNCING) {
                    readiness.reset(shard);
                    abandonSync(shard);
                }
            }
            wasReplica[shard] = replica;
        }
    }

    /**
     * Begins fetching {@code shard} from a ready replica: mark {@code SYNCING}, pick the first
     * other replica in hash order as donor, and send a {@code StoreRangeSync(reason=REQUEST,
     * phase=BEGIN)}. If the donor is unreachable the shard stays {@code SYNCING} and is retried on
     * the donor's reconnect; if the donor answers {@code NAK} (it is not ready either) the shard
     * returns to {@code UNBOOTSTRAPPED} (cold).
     */
    private void bootstrapShard(int shard) {
        if (readiness.isReady(shard)) {
            // Never re-bootstrap a READY shard: it already holds the data, and a NAK from a
            // cold/restarted donor would otherwise drop it back to UNBOOTSTRAPPED.
            return;
        }
        Set<String> live = membership.liveStoreNodes();
        String donor = null;
        for (String replica : ring.replicas(shard, live)) {
            if (!replica.equals(selfId)) {
                donor = replica;
                break;
            }
        }
        if (donor == null) {
            return; // no donor candidate; the caller leaves it cold or marks it ready
        }
        readiness.markSyncing(shard);
        long syncId = syncSeq.incrementAndGet();
        pendingSyncs.put(syncId, new PendingSync(shard, donor, System.currentTimeMillis()));
        services.send(donor, new WireMessage.StoreRangeSync(syncId, REASON_REQUEST, shard, 1,
                PHASE_BEGIN, List.of()));
    }

    /** Retries a pending bootstrap whose donor {@code peer} just reconnected. */
    private void retryBootstraps(String peer) {
        for (Map.Entry<Long, PendingSync> entry : List.copyOf(pendingSyncs.entrySet())) {
            PendingSync pending = entry.getValue();
            if (pending.donor.equals(peer)) {
                services.send(peer, new WireMessage.StoreRangeSync(entry.getKey(), REASON_REQUEST,
                        pending.shard, 1, PHASE_BEGIN, List.of()));
            }
        }
    }

    /** Drops any in-flight sync for {@code shard} (the node left the shard's replica set). */
    private void abandonSync(int shard) {
        pendingSyncs.entrySet().removeIf(entry -> entry.getValue().shard == shard);
    }

    /** Abandons an in-flight bootstrap that has run past its timeout, returning it to cold. */
    private void expirePendingSyncs() {
        long cutoff = System.currentTimeMillis() - SYNC_TIMEOUT_MILLIS;
        for (Map.Entry<Long, PendingSync> entry : List.copyOf(pendingSyncs.entrySet())) {
            if (entry.getValue().startedAtMillis < cutoff) {
                PendingSync pending = pendingSyncs.remove(entry.getKey());
                if (pending != null && readiness.state(pending.shard) == ShardReadiness.State.SYNCING) {
                    readiness.reset(pending.shard);
                }
            }
        }
    }

    /** Periodic maintenance: sweep expired hints, abandon stale bootstraps and anti-entropy exchanges. */
    private void maintenanceSweep() {
        if (closed) {
            return;
        }
        hints.expire();
        expirePendingSyncs();
        antiEntropy.expire();
        gcSweep();
    }

    /**
     * Paced, bounded tombstone-GC sweep: collects a small number of ready shards per maintenance
     * tick, advancing a cursor so the scan is spread over every shard and never blocks on one. The
     * heavy per-key work is bounded by the shard's own size and the tombstone-grace gate, so it
     * cannot starve live traffic.
     */
    private void gcSweep() {
        if (closed) {
            return;
        }
        int perTick = Math.max(1, options.shardCount() / 256);
        for (int i = 0; i < perTick; i++) {
            int shard = Math.floorMod(gcCursor.getAndIncrement(), options.shardCount());
            gcOnce(shard);
        }
    }

    /** Marks {@code key}'s shard {@code READY} if this node is a replica and it was not bootstrapped. */
    void markReadyOnData(byte[] key) {
        int shard = ring.shard(key);
        if (ring.isReplica(shard, selfId, membership.liveStoreNodes())
                && readiness.state(shard) == ShardReadiness.State.UNBOOTSTRAPPED) {
            readiness.markReady(shard);
        }
    }

    /** Handles a {@code StoreRangeSync}: a bootstrap request (donor side) or a stream (requester side). */
    private void handleRangeSync(String from, WireMessage.StoreRangeSync sync) {
        if (sync.reason() == REASON_FENCE) {
            handleFence(from, sync);
            return;
        }
        if (sync.reason() == REASON_REQUEST && sync.phase() == PHASE_BEGIN) {
            serveBootstrap(from, sync);
            return;
        }
        PendingSync pending = pendingSyncs.get(sync.syncId());
        if (pending == null) {
            return; // unknown or late frame; ignore
        }
        if (sync.phase() == PHASE_ENTRIES) {
            for (WireMessage.StoreState state : sync.entries()) {
                try {
                    backend.merge(state);
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] failed to merge bootstrap entry from " + from
                                    + ": " + e);
                }
            }
        } else if (sync.phase() == PHASE_END) {
            pendingSyncs.remove(sync.syncId(), pending);
            for (int shard = sync.shardFrom(); shard < sync.shardFrom() + sync.shardCount(); shard++) {
                readiness.markReady(shard);
            }
            services.send(from, new WireMessage.StoreRangeSyncAck(sync.syncId(), sync.shardFrom(),
                    sync.shardCount(), PHASE_END));
        }
    }

    /**
     * Handles a {@code reason=FENCE} range sync: a peer that declared us dead is telling us we are
     * fenced. Discard the shards we own (freeing their state and dropping readiness), then resync
     * each from a live ready donor before serving again. This is the anti-resurrection guarantee.
     */
    private void handleFence(String from, WireMessage.StoreRangeSync sync) {
        int first = Math.max(0, sync.shardFrom());
        int last = Math.min(options.shardCount(), sync.shardFrom() + sync.shardCount());
        Set<String> live = membership.liveStoreNodes();
        for (int shard = first; shard < last; shard++) {
            if (ring.isReplica(shard, selfId, live)) {
                discardShard(shard);
            }
        }
        for (int shard = first; shard < last; shard++) {
            if (ring.isReplica(shard, selfId, live)) {
                bootstrapShard(shard);
            }
        }
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] fenced by " + from + "; discarding owned shards and resyncing");
    }

    /** Discards {@code shard}: frees its off-heap state, drops readiness, and aborts any in-flight sync. */
    private void discardShard(int shard) {
        backend.clearShard(shard);
        readiness.reset(shard);
        abandonSync(shard);
    }

    /** Serves a bootstrap request: streams the requested shards in bounded, key-ordered pages. */
    private void serveBootstrap(String from, WireMessage.StoreRangeSync sync) {
        int shardFrom = sync.shardFrom();
        int count = sync.shardCount();
        if (count < 1 || shardFrom < 0 || shardFrom + count > options.shardCount()) {
            return; // malformed range
        }
        for (int shard = shardFrom; shard < shardFrom + count; shard++) {
            if (!readiness.isReady(shard)) {
                // Not ready: refuse so the requester stays cold and its first write seeds.
                services.send(from, new WireMessage.StoreRangeSyncAck(sync.syncId(), shardFrom,
                        count, PHASE_NAK));
                return;
            }
        }
        long syncId = sync.syncId();
        int limit = options.maxBatchKeys();
        for (int shard = shardFrom; shard < shardFrom + count; shard++) {
            // A stable snapshot of the shard's keys, sorted once, so a concurrent write cannot
            // shift the order and make the pagination skip keys.
            List<byte[]> keys = backend.shardKeys(shard);
            int offset = 0;
            while (offset < keys.size()) {
                int end = Math.min(offset + limit, keys.size());
                List<WireMessage.StoreState> batch = new ArrayList<>(end - offset);
                for (int i = offset; i < end; i++) {
                    WireMessage.StoreState state = backend.snapshotForSync(keys.get(i), syncId);
                    if (state != null) {
                        batch.add(state);
                    }
                }
                if (!batch.isEmpty() || end >= keys.size()) {
                    sendPaced(from, new WireMessage.StoreRangeSync(syncId, REASON_REQUEST,
                            shardFrom, count, PHASE_ENTRIES, batch));
                }
                offset = end;
            }
        }
        sendPaced(from, new WireMessage.StoreRangeSync(syncId, REASON_REQUEST, shardFrom, count,
                PHASE_END, List.of()));
    }

    /**
     * Sends a bootstrap frame, retrying briefly when the outbound queue rejects it, so a donor
     * scan paces itself against transport backpressure instead of pushing into a full queue.
     */
    private void sendPaced(String to, WireMessage message) {
        for (int attempt = 0; attempt < SEND_RETRIES; attempt++) {
            if (services.send(to, message)) {
                return;
            }
            Thread.yield();
        }
    }

    /** Handles a {@code StoreRangeSyncAck}: a donor's {@code NAK} aborts a bootstrap. */
    private void handleRangeSyncAck(String from, WireMessage.StoreRangeSyncAck ack) {
        if (ack.phase() == PHASE_NAK) {
            PendingSync pending = pendingSyncs.remove(ack.syncId());
            // A NAK is stale if the shard was seeded (or fetched) while the request was in
            // flight: only an in-progress bootstrap returns the shard to UNBOOTSTRAPPED.
            if (pending != null && readiness.state(pending.shard) == ShardReadiness.State.SYNCING) {
                readiness.reset(pending.shard);
            }
        }
    }

    /** A bootstrap in flight: the shard being fetched, the donor streaming it, and its start time. */
    private record PendingSync(int shard, String donor, long startedAtMillis) {
    }

    /** A read target answered "not ready"; the requester tries the next replica. */
    private static final class NotReadyException extends RuntimeException {
        NotReadyException() {
            super("not ready");
        }
    }

    // ---- Replication ticket ----

    /**
     * Tracks the replicas that have responded to one write, so {@link #awaitReplication} can wait
     * for a count of successful acks without double-counting a replica that acks more than once. A
     * ticket is released once every expected replica has <em>responded</em> (successfully or not), so
     * a failed ack cannot leak it; only successful acks count toward {@link #awaitReplication}.
     */
    private static final class ReplicationTicket {
        private final Object monitor = new Object();
        private final Set<String> acked = new HashSet<>();     // successful acks only
        private final Set<String> responded = new HashSet<>(); // successful or failed acks
        private final int expected;
        private final WireMessage.StoreOpId opId;
        private final ByteKey key;

        ReplicationTicket(WireMessage.StoreOpId opId, ByteKey key, int expected, String firstAck) {
            this.opId = opId;
            this.key = key;
            this.expected = expected;
            if (firstAck != null) {
                responded.add(firstAck);
                acked.add(firstAck);
            }
        }

        void respond(String replica, boolean ok) {
            synchronized (monitor) {
                responded.add(replica);
                if (ok) {
                    acked.add(replica);
                }
                monitor.notifyAll();
            }
        }

        boolean hasResponded(String replica) {
            synchronized (monitor) {
                return responded.contains(replica);
            }
        }

        boolean acked(String replica) {
            synchronized (monitor) {
                return acked.contains(replica);
            }
        }

        int ackedCount() {
            synchronized (monitor) {
                return acked.size();
            }
        }

        boolean settled() {
            synchronized (monitor) {
                return responded.size() >= expected;
            }
        }
    }

    // ---- Helpers ----

    private static byte[] encodeLong(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    private long deadlineMillis(Duration ttl) {
        long nowMillis = System.currentTimeMillis();
        long delta = ttl.toMillis();
        long deadline = nowMillis + delta;
        if (delta > 0 && deadline < nowMillis) {
            return Long.MAX_VALUE;
        }
        if (delta < 0 && deadline > nowMillis) {
            return Long.MIN_VALUE;
        }
        return deadline;
    }

    private static String describe(byte[] key) {
        int skip = key.length > 1 && key[0] >= 1 && key[0] <= 5 ? 1 : 0;
        int shown = Math.min(key.length - skip, 32);
        String body = new String(key, skip, shown, java.nio.charset.StandardCharsets.UTF_8);
        return "\"" + body + "\"";
    }
}
