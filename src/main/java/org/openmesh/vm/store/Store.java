package org.openmesh.vm.store;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.openmesh.vm.transport.WireMessage;

/**
 * The store collaborator: the cluster-wide CRDT store as a component of {@code OpenMeshNode}.
 *
 * <p>This class is <strong>internal</strong>. It is constructed, started and closed only by the
 * node that owns it; the public surface is {@code OpenMeshNode#store()} (a {@link ClusterStore})
 * and the store snapshot on {@code OpenMeshNode#health()}. {@code Store} implements
 * {@link StoreBackend} so the node's {@link ClusterStore} facade and the single-node
 * {@link KeyspaceBackend} share one seam, but for Task 11 every operation delegates to the local
 * {@link KeyspaceBackend}: routing and replication arrive in Tasks 12-15.</p>
 *
 * <p>Lifecycle and membership. The node owns the transport, executors and failure detector; the
 * store never polls. It reads liveness through {@link NodeServices#alivePeers()}/
 * {@link NodeServices#deadPeers()} when the node feeds it
 * {@link #onHeartbeat(String)}/{@link #onLeave(String)}/{@link #onPeerDisconnected(String)}, and
 * it sends through {@link NodeServices#send(String, WireMessage)}. Its hello deadline runs on the
 * node-owned {@link NodeServices#maintenanceScheduler()}, which {@link #close()} must not shut
 * down.</p>
 *
 * <p>Handshake. On connect the store sends a {@code STORE_HELLO} advertising its process-scoped
 * {@code storeEpoch} (from {@link StoreMembership}), {@code replicaFactor} and {@code shardCount}.
 * A peer that replies with a matching hello is store-enabled; a peer whose hello carries a
 * different {@code replicaFactor} or {@code shardCount} is a configuration error (logged at
 * {@code ERROR} and excluded), and a peer that never hellos within the deadline is a routine
 * timeout (logged at {@code DEBUG} and excluded). Each side replies to the first matching hello it
 * receives once per session, so the exchange cannot loop.</p>
 */
public final class Store implements StoreBackend, AutoCloseable {

    private static final System.Logger LOG = System.getLogger(Store.class.getName());

    /** How long to wait for a peer's {@code STORE_HELLO} before excluding it as timed out. */
    static final long HELLO_TIMEOUT_MILLIS = 2_000L;

    private final StoreOptions options;
    private final NodeServices services;
    private final String selfId;
    private final long storeEpoch;
    private final KeyspaceBackend backend;
    private final StoreMembership membership;
    private final Ring ring;
    private final ShardReadiness readiness;
    private final ClusterStore clusterStore;

    /** Peers we have replied to with our own hello this session; cleared on reconnect. */
    private final Set<String> repliedTo = ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, ScheduledFuture<?>> helloTimers = new ConcurrentHashMap<>();

    private volatile boolean started;
    private volatile boolean closed;

    public Store(StoreOptions options, NodeServices services) {
        this.options = Objects.requireNonNull(options, "options");
        this.services = Objects.requireNonNull(services, "services");
        this.selfId = Objects.requireNonNull(services.selfId(), "services.selfId()");
        this.backend = new KeyspaceBackend(selfId, options);
        this.membership = new StoreMembership(selfId, services.configuredPeers(),
                options.shardCount(), options.replicaFactor());
        this.ring = new Ring(options.shardCount(), options.replicaFactor());
        this.readiness = new ShardReadiness(options.shardCount());
        this.clusterStore = new ClusterStore(this, options);
        this.storeEpoch = membership.storeEpoch();
    }

    /** Marks the store started. Nothing else to start in Task 11; timers arrive in Tasks 12-15. */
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
     * Handles one store frame from {@code from}. {@code STORE_HELLO} completes the handshake; every
     * other store frame is decoded and ignored (logged at {@code DEBUG}) until Tasks 12-15.
     */
    public void onMessage(String from, WireMessage message) {
        if (closed) {
            return;
        }
        if (message instanceof WireMessage.StoreHello hello) {
            handleHello(from, hello);
            return;
        }
        LOG.log(System.Logger.Level.DEBUG,
                "[" + selfId + "] store frame " + message.getClass().getSimpleName()
                        + " from " + from + " ignored until Tasks 12-15");
    }

    // ---- StoreBackend: Task 11 delegates every operation to the local keyspace ----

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
        backend.put(key, value);
    }

    @Override
    public void put(byte[] key, byte[] value, Duration ttl) {
        backend.put(key, value, ttl);
    }

    @Override
    public long incr(byte[] key, long delta) {
        return backend.incr(key, delta);
    }

    @Override
    public long getCounter(byte[] key) {
        return backend.getCounter(key);
    }

    @Override
    public void delete(byte[] key) {
        backend.delete(key);
    }

    @Override
    public void add(byte[] key, byte[] member) {
        backend.add(key, member);
    }

    @Override
    public void removeMember(byte[] key, byte[] member) {
        backend.removeMember(key, member);
    }

    @Override
    public List<byte[]> members(byte[] key) {
        return backend.members(key);
    }

    @Override
    public void expire(byte[] key, Duration ttl) {
        backend.expire(key, ttl);
    }

    @Override
    public void persist(byte[] key) {
        backend.persist(key);
    }

    @Override
    public Duration ttl(byte[] key) {
        return backend.ttl(key);
    }

    @Override
    public void awaitReplication(byte[] key, int replicas, Duration timeout) {
        backend.awaitReplication(key, replicas, timeout);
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
                local.sweeps());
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
        backend.close();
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
}
