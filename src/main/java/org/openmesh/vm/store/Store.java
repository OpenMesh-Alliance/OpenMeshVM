package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.openmesh.vm.transport.WireMessage;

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
 * replicas asynchronously. Dead replicas are skipped (no hints yet; Task 14); anti-entropy repairs
 * the gap later.</p>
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

    private final StoreOptions options;
    private final NodeServices services;
    private final String selfId;
    private final long storeEpoch;
    private final KeyspaceBackend backend;
    private final StoreMembership membership;
    private final Ring ring;
    private final ShardReadiness readiness;
    private final ClusterStore clusterStore;

    /** Monotonic per-process origin sequence; each write consumes one. Starts at 1. */
    private final AtomicLong opSeq = new AtomicLong();
    /** Monotonic request id for the counter read-back. */
    private final AtomicLong readSeq = new AtomicLong();

    /** In-flight replication tickets, keyed by op id for ack correlation. */
    private final java.util.Map<WireMessage.StoreOpId, ReplicationTicket> tickets =
            new ConcurrentHashMap<>();
    /** The latest write's replication ticket per key, for {@link #awaitReplication}. */
    private final java.util.Map<ByteKey, ReplicationTicket> lastWrite = new ConcurrentHashMap<>();
    /** Futures awaited by a forwarded write, keyed by op id. */
    private final java.util.Map<WireMessage.StoreOpId, CompletableFuture<Void>> pendingAcks =
            new ConcurrentHashMap<>();
    /** Futures awaited by a counter read-back, keyed by request id. */
    private final java.util.Map<Long, CompletableFuture<Long>> pendingReads =
            new ConcurrentHashMap<>();

    /** Peers we have replied to with our own hello this session; cleared on reconnect. */
    private final Set<String> repliedTo = ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, ScheduledFuture<?>> helloTimers = new ConcurrentHashMap<>();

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
        this.clusterStore = new ClusterStore(this, options);
    }

    /** Marks the store started. Nothing else to start; timers and anti-entropy arrive later. */
    public void start() {
        if (started) {
            throw new IllegalStateException("store already started");
        }
        started = true;
    }

    /** The plain-key facade over this store, exposed to callers as {@code OpenMeshNode#store()}. */
    public ClusterStore store() {
        return clusterStore;
    }

    /** Test/observability hook: the number of pending replication tickets. */
    int pendingTicketCount() {
        return tickets.size();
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
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] store frame " + message.getClass().getSimpleName()
                        + " from " + from + " ignored until Tasks 13-15");
    }

    // ---- StoreBackend: reads stay local (routing arrives in Task 13); writes route ----

    @Override
    public byte[] get(byte[] key) {
        return backend.get(key);
    }

    @Override
    public List<byte[]> getAll(List<byte[]> keys) {
        return backend.getAll(keys);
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
        return readCounter(key);
    }

    @Override
    public long getCounter(byte[] key) {
        return backend.getCounter(key);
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
        return backend.members(key);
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
        return new StoreStats(
                local.keys(),
                local.bytes(),
                local.shards(),
                local.readyShards(),
                local.syncShards(),
                liveReplicas,
                local.deltasOut(),
                local.deltasDropped(),
                local.hints(),
                local.hintBytes(),
                local.repairs(),
                local.repairAgeMillis(),
                local.digestBytes(),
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
        for (ScheduledFuture<?> timer : helloTimers.values()) {
            timer.cancel(false);
        }
        helloTimers.clear();
        repliedTo.clear();
        for (CompletableFuture<Void> pending : pendingAcks.values()) {
            pending.completeExceptionally(new StoreException("store closed"));
        }
        pendingAcks.clear();
        for (CompletableFuture<Long> pending : pendingReads.values()) {
            pending.completeExceptionally(new StoreException("store closed"));
        }
        pendingReads.clear();
        tickets.clear();
        lastWrite.clear();
        backend.close();
    }

    // ---- Write path internals ----

    private WireMessage.StoreOpId nextOpId() {
        return new WireMessage.StoreOpId(selfId, storeEpoch, opSeq.incrementAndGet());
    }

    /**
     * Routes one write: assign the origin, resolve the shard's live replica set, then apply
     * locally (when a replica) or forward to the first replica and await its ack.
     */
    private void write(byte[] key, int opcode, byte[] delta) {
        if (closed) {
            throw new StoreException("store is closed");
        }
        WireMessage.StoreOpId opId = nextOpId();
        int shard = ring.shard(key);
        List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
        if (replicas.isEmpty()) {
            throw new StoreUnavailableException("no live replica for key " + describe(key));
        }
        ByteKey byteKey = new ByteKey(key);
        ReplicationTicket ticket = new ReplicationTicket(opId, byteKey, replicas.size(),
                replicas.contains(selfId) ? selfId : null);
        tickets.put(opId, ticket);
        lastWrite.put(byteKey, ticket);
        if (ticket.settled()) {
            // Already fully acknowledged (e.g. a single-node ring): nothing to await.
            tickets.remove(opId, ticket);
        }

        if (replicas.contains(selfId)) {
            applyAndReplicate(key, opId, opcode, delta);
            return;
        }
        String first = replicas.get(0);
        CompletableFuture<Void> ack = new CompletableFuture<>();
        pendingAcks.put(opId, ack);
        if (!services.send(first, new WireMessage.StoreOp(opId, key, opcode, delta))) {
            pendingAcks.remove(opId);
            release(ticket);
            throw new StoreUnavailableException(
                    "cannot reach replica " + first + " for key " + describe(key));
        }
        try {
            ack.get(WRITE_ACK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pendingAcks.remove(opId);
            release(ticket);
            throw new StoreUnavailableException(
                    "write to " + describe(key) + " timed out awaiting replica " + first, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingAcks.remove(opId);
            release(ticket);
            throw new StoreUnavailableException("write to " + describe(key) + " interrupted", e);
        } catch (ExecutionException e) {
            pendingAcks.remove(opId);
            release(ticket);
            throw new StoreUnavailableException(
                    "replica rejected write to " + describe(key), e.getCause());
        }
    }

    /**
     * Applies a raw op locally with its origin, snapshots the resulting entry, and replicates the
     * full state to every other live replica of the key's shard.
     */
    private void applyAndReplicate(byte[] key, WireMessage.StoreOpId opId, int opcode,
            byte[] delta) {
        backend.apply(key, opId, opcode, delta);
        EntryState snap = backend.snapshotFull(key);
        byte[] body = snap == null ? ABSENT_BODY : snap.encodeBody();
        int shard = ring.shard(key);
        List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
        for (String replica : replicas) {
            if (!replica.equals(selfId)) {
                services.send(replica, new WireMessage.StoreOp(opId, key, StoreOpcode.APPLY_STATE,
                        body));
            }
        }
    }

    /** Handles a {@code StoreOp}: apply a raw op and replicate, or merge a replicated state. */
    private void handleOp(String from, WireMessage.StoreOp op) {
        try {
            if (op.opcode() == StoreOpcode.APPLY_STATE) {
                backend.mergeEntry(op.key(), EntryState.decodeBody(op.delta()));
            } else {
                applyAndReplicate(op.key(), op.opId(), op.opcode(), op.delta());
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
        CompletableFuture<Void> pending = pendingAcks.remove(ack.opId());
        if (pending != null) {
            if (ack.ok()) {
                pending.complete(null);
            } else {
                pending.completeExceptionally(new StoreException(String.valueOf(ack.error())));
            }
        }
    }

    // ---- Counter read-back (minimal StoreRead round trip) ----

    private long readCounter(byte[] key) {
        int shard = ring.shard(key);
        List<String> replicas = ring.replicas(shard, membership.liveStoreNodes());
        if (replicas.isEmpty() || replicas.contains(selfId)) {
            return backend.getCounter(key);
        }
        String target = replicas.get(0);
        long requestId = readSeq.incrementAndGet();
        CompletableFuture<Long> future = new CompletableFuture<>();
        pendingReads.put(requestId, future);
        if (!services.send(target, new WireMessage.StoreRead(key, requestId, ReadMode.ONE.ordinal()))) {
            pendingReads.remove(requestId);
            throw new StoreUnavailableException(
                    "cannot reach replica " + target + " for counter read-back of " + describe(key));
        }
        try {
            return future.get(READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pendingReads.remove(requestId);
            throw new StoreUnavailableException(
                    "counter read-back timed out for " + describe(key), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingReads.remove(requestId);
            throw new StoreUnavailableException(
                    "counter read-back interrupted for " + describe(key), e);
        } catch (ExecutionException e) {
            pendingReads.remove(requestId);
            throw new StoreUnavailableException(
                    "counter read-back failed for " + describe(key), e.getCause());
        }
    }

    /** Serves a {@code StoreRead} from the local backend (counter read-back; Task 13 generalizes). */
    private void handleRead(String from, WireMessage.StoreRead read) {
        try {
            byte[] state = backend.counterState(read.key());
            boolean found = state != null;
            services.send(from, new WireMessage.StoreReadReply(read.requestId(), found,
                    CrdtType.COUNTER.id(), EMPTY, found ? state : EMPTY, EMPTY,
                    StoreEntry.NO_DEADLINE));
        } catch (RuntimeException e) {
            services.send(from, new WireMessage.StoreReadReply(read.requestId(), false,
                    CrdtType.COUNTER.id(), EMPTY, EMPTY, EMPTY, StoreEntry.NO_DEADLINE));
        }
    }

    private void handleReadReply(String from, WireMessage.StoreReadReply reply) {
        CompletableFuture<Long> future = pendingReads.remove(reply.requestId());
        if (future == null) {
            return;
        }
        long value = reply.found() && reply.state().length > 0
                ? PnCounter.decode(reply.state()).value()
                : 0L;
        future.complete(value);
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
        // Reply with our own hello once per session; the per-peer flag prevents an echo loop.
        if (repliedTo.add(from)) {
            sendHello(from);
        }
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

    private void refreshMembership() {
        if (closed) {
            return;
        }
        membership.tick(services.alivePeers(), services.deadPeers());
    }

    /** Removes a ticket from both the per-op and per-key maps once it is no longer needed. */
    private void release(ReplicationTicket ticket) {
        tickets.remove(ticket.opId, ticket);
        lastWrite.remove(ticket.key, ticket);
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
                if (ok && acked.add(replica)) {
                    monitor.notifyAll();
                }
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
