package org.openmesh.vm.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorFailedException;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.ActorUnavailableException;
import org.openmesh.vm.api.AskResult;
import org.openmesh.vm.api.AskTimeoutException;
import org.openmesh.vm.api.Durability;
import org.openmesh.vm.api.Endpoint;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.api.TellOutcome;
import org.openmesh.vm.api.UnreplicatedException;
import org.openmesh.vm.api.Utf8;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;
import org.openmesh.vm.memory.SizeClasses;
import org.openmesh.vm.store.ClusterStore;
import org.openmesh.vm.store.NodeServices;
import org.openmesh.vm.store.Store;
import org.openmesh.vm.store.StoreOptions;
import org.openmesh.vm.transport.TcpTransport;
import org.openmesh.vm.transport.Transport;
import org.openmesh.vm.transport.WireMessage;

/**
 * One node of an OpenMeshVM cluster.
 *
 * <p>The node owns off-heap memory, actor execution, the placement directory, replication, and
 * failure detection. The public API is deliberately small: create, tell, query, flush, move.</p>
 */
public final class OpenMeshNode implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(OpenMeshNode.class.getName());
    private static final int MAX_ACTOR_TYPE_LENGTH = 128;
    private static final long MAX_EPOCH = Long.MAX_VALUE - 1_000_000L;
    /** Replica repairs sent per batch; the pump defers while the outbound queue is pressured. */
    private static final int MAX_REPAIRS_PER_BATCH = 128;
    private static final long REPAIR_BATCH_BYTES = 4L * 1024 * 1024;
    private static final int REPAIR_QUEUE_PRESSURE = 2_048;
    private static final long REPAIR_QUEUE_PRESSURE_BYTES = 16L * 1024 * 1024;
    private static final long REPAIR_PUMP_DELAY_MS = 25;
    /**
     * Largest epoch jump accepted for an already known actor. Moves and promotions advance by
     * one; a peer that missed placements while partitioned may legitimately arrive with a
     * larger epoch, but an arbitrary jump would let one placement outrank every later move.
     */
    private static final long MAX_EPOCH_STEP = 1_000_000L;
    /** Most health probes in flight on this node; cluster fan-out and direct callers share it. */
    private static final int MAX_PENDING_HEALTH_REQUESTS = 64;
    private static final long LAG_WARNING_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);
    private volatile long lastLagWarningNanos;

    private final String selfId;
    private final int requestedPort;
    private final Set<String> peerIds = new LinkedHashSet<>();
    private final Map<String, Supplier<Actor>> actorTypes = new ConcurrentHashMap<>();
    private final Duration heartbeatInterval;
    private final Duration failureTimeout;
    private final Duration replicationInterval;
    private final Duration retryInterval;
    private final Duration callTimeout;
    private final Duration directorySyncInterval;
    private final int maxMailboxSize;
    private final int maxMailboxBytes;
    private final int maxInboundQueue;
    private final long maxInboundQueueBytes;
    private final int maxPendingTells;
    private final long maxPendingTellBytes;
    private final java.util.concurrent.atomic.AtomicLong pendingTellBytes =
            new java.util.concurrent.atomic.AtomicLong();
    private final int maxFlushWaiters;
    private final int maxMoves;
    private final java.util.concurrent.atomic.AtomicInteger flushWaiterCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private final int maxReplicas;
    private final int maxDirectoryEntries;
    private final int stateCapacity;
    private final Duration directoryTombstoneTtl;
    private final java.util.concurrent.atomic.AtomicLong replicationDispatches =
            new java.util.concurrent.atomic.AtomicLong();

    private final Map<Integer, OffHeapAllocator> allocators = new ConcurrentHashMap<>();
    private final TcpTransport transport;
    private final ExecutorService actorExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timer;
    private final ScheduledExecutorService replicationTimer;
    private final ScheduledExecutorService storeTimer;
    private final Store store;
    private final Directory directory = new Directory();
    private final Map<ActorId, ActorCell> cells = new ConcurrentHashMap<>();
    private final Map<ActorId, ReplicaData> replicas = new ConcurrentHashMap<>();
    private final Map<Long, PendingReply> pendingReplies = new ConcurrentHashMap<>();
    private final Map<Long, PendingAsk> pendingAsks = new ConcurrentHashMap<>();
    private final AtomicInteger pendingHealthRequests = new AtomicInteger();
    private final Object healthPoolLock = new Object();
    private ExecutorService healthPool;
    private boolean healthPoolShutdown;
    private final Map<AskKey, PendingRemoteAsk> remoteAsks = new ConcurrentHashMap<>();
    private final Map<AskKey, CachedAskReply> askReplies = new LinkedHashMap<>();
    private long askReplyBytes;
    private final Map<Long, Endpoint> endpoints = new ConcurrentHashMap<>();
    private final AtomicLong endpointIds = new AtomicLong();
    private final AtomicLong endpointDropped = new AtomicLong();
    private final AtomicLong mailboxRejected = new AtomicLong();
    private final AtomicLong askTimeouts = new AtomicLong();
    private final List<NodeListener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService listenerExecutor;
    private final AtomicLong listenerDropped = new AtomicLong();
    private final Map<TellKey, PendingTell> pendingTells = new ConcurrentHashMap<>();
    private final Map<ActorId, MoveContext> moves = new ConcurrentHashMap<>();
    private final Map<ActorId, PendingPush> pendingPushes = new ConcurrentHashMap<>();
    private final Map<ActorId, PushSource> pushSources = new ConcurrentHashMap<>();
    private final Map<String, SerialExecutor> inboundQueues = new ConcurrentHashMap<>();
    private final Map<String, InboundOrder> inboundOrders = new ConcurrentHashMap<>();
    private final Map<ActorId, List<FlushWaiter>> flushWaiters = new ConcurrentHashMap<>();
    private final java.util.Queue<ActorId> repairQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Set<ActorId> repairQueued = ConcurrentHashMap.newKeySet();
    private final Map<ActorId, Long> repairQueuedAt = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong inboundDroppedFrames =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong queryStateCopies =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong directorySnapshots =
            new java.util.concurrent.atomic.AtomicLong();
    private final Map<String, java.util.concurrent.atomic.AtomicLong> inboundDroppedByPeer =
            new ConcurrentHashMap<>();
    private final Map<String, java.util.concurrent.atomic.AtomicLong> inboundDropLogNanos =
            new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean repairPumping =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final Set<String> alive = ConcurrentHashMap.newKeySet();
    private final Set<String> dead = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();
    private final Map<String, Long> lastIncarnation = new ConcurrentHashMap<>();
    private final Set<String> contacted = ConcurrentHashMap.newKeySet();
    private final Set<String> resyncPending = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastEventResyncNanos = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRestartReconcileNanos = new ConcurrentHashMap<>();
    private final Set<String> restartPending = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> left = new ConcurrentHashMap<>();
    private final Set<String> directorySyncing = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> directorySyncGeneration = new ConcurrentHashMap<>();
    private final Map<String, Long> lastDirectorySync = new ConcurrentHashMap<>();
    private final Map<String, Long> lastDirectoryVersions = new ConcurrentHashMap<>();
    private final Map<String, SerialExecutor> controlQueues = new ConcurrentHashMap<>();
    private final AtomicLong messageIds = new AtomicLong(ThreadLocalRandom.current().nextLong(1 << 20));
    private final AtomicLong lastHeartbeatSentLogNanos = new AtomicLong();
    private final AtomicLong lastHeartbeatReceivedLogNanos = new AtomicLong();
    private final AtomicLong requestIds = new AtomicLong(1);
    private final long incarnation = System.currentTimeMillis();

    private volatile boolean started;
    private volatile boolean closed;

    private OpenMeshNode(Builder builder) {
        this.selfId = builder.nodeId;
        this.requestedPort = builder.port;
        this.heartbeatInterval = builder.heartbeatInterval;
        this.failureTimeout = builder.failureTimeout;
        this.replicationInterval = builder.replicationInterval;
        this.retryInterval = builder.retryInterval;
        this.callTimeout = builder.callTimeout;
        this.directorySyncInterval = builder.directorySyncInterval;
        this.maxMailboxSize = builder.maxMailboxSize;
        this.maxMailboxBytes = builder.maxMailboxBytes;
        this.maxInboundQueue = builder.maxInboundQueue;
        this.maxInboundQueueBytes = builder.maxInboundQueueBytes;
        this.maxPendingTells = builder.maxPendingTells;
        this.maxPendingTellBytes = builder.maxPendingTellBytes;
        this.maxFlushWaiters = builder.maxFlushWaiters;
        this.maxMoves = builder.maxMoves;
        this.maxReplicas = builder.maxReplicas;
        this.maxDirectoryEntries = builder.maxDirectoryEntries;
        this.stateCapacity = builder.stateCapacity;
        this.directoryTombstoneTtl = builder.directoryTombstoneTtl;
        this.transport = new TcpTransport(selfId, requestedPort);
        this.transport.bindAddress(builder.bindHost);
        builder.peers.forEach((id, address) -> {
            peerIds.add(id);
            transport.addPeer(id, address.host(), address.port());
        });
        this.actorTypes.putAll(builder.actorTypes);
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "openmesh-" + selfId + "-timer");
            thread.setDaemon(true);
            return thread;
        });
        this.replicationTimer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "openmesh-" + selfId + "-replication");
            thread.setDaemon(true);
            return thread;
        });
        this.listenerExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1024), runnable -> {
                    Thread thread = new Thread(runnable, "openmesh-" + selfId + "-listener");
                    thread.setDaemon(true);
                    return thread;
                }, (runnable, executor) -> listenerDropped.incrementAndGet());
        if (builder.storeOptions != null) {
            this.storeTimer = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "openmesh-" + selfId + "-store");
                thread.setDaemon(true);
                return thread;
            });
            this.store = new Store(builder.storeOptions, new NodeServices() {
                @Override
                public String selfId() {
                    return OpenMeshNode.this.selfId;
                }

                @Override
                public Set<String> configuredPeers() {
                    return Set.copyOf(peerIds);
                }

                @Override
                public Set<String> alivePeers() {
                    return Set.copyOf(alive);
                }

                @Override
                public Set<String> deadPeers() {
                    return Set.copyOf(dead);
                }

                @Override
                public boolean send(String peer, WireMessage message) {
                    return OpenMeshNode.this.send(peer, message);
                }

                @Override
                public ScheduledExecutorService maintenanceScheduler() {
                    return storeTimer;
                }
            });
        } else {
            this.storeTimer = null;
            this.store = null;
        }
    }

    /** Starts a fluent configuration for a node with a static peer list. */
    public static Builder builder(String nodeId, int port) {
        return new Builder(nodeId, port);
    }

    /** Stable id of this node within the cluster. */
    public String nodeId() {
        return selfId;
    }

    /** Actual bound port; only valid after {@link #start()}. */
    public int port() {
        return transport.port();
    }

    /**
     * Registers a stateless behavior factory. Every node must know a type before it can host or
     * promote an actor of that type. Must be called before {@link #start()}.
     */
    public void registerActorType(String type, Supplier<Actor> factory) {
        if (started) {
            throw new IllegalStateException("register actor types before start()");
        }
        if (!validType(type)) {
            throw new IllegalArgumentException("actor type must be 1-"
                    + MAX_ACTOR_TYPE_LENGTH + " characters");
        }
        if (factory == null) {
            throw new IllegalArgumentException("actor type factory must not be null");
        }
        actorTypes.put(type, factory);
    }

    /** Binds the transport and starts heartbeat, replication, and retry tasks. */
    public void start() {
        if (started) {
            throw new IllegalStateException("node already started");
        }
        transport.setMessageHandler(this::onMessage);
        transport.setDisconnectHandler(this::onPeerDisconnected);
        transport.setReadProgressHandler(this::onReadProgress);
        transport.setConnectHandler(this::onPeerConnected);
        transport.start();
        try {
            timer.scheduleAtFixedRate(() -> safeTick("heartbeat", this::heartbeatTick),
                    heartbeatInterval.toMillis(), heartbeatInterval.toMillis(),
                    TimeUnit.MILLISECONDS);
            replicationTimer.scheduleAtFixedRate(
                    () -> safeTick("replication", this::replicatorTick),
                    replicationInterval.toMillis(), replicationInterval.toMillis(),
                    TimeUnit.MILLISECONDS);
            timer.scheduleAtFixedRate(() -> safeTick("tell-retry", this::retryTells),
                    retryInterval.toMillis(), retryInterval.toMillis(), TimeUnit.MILLISECONDS);
            timer.scheduleAtFixedRate(() -> safeTick("ask-retry", this::retryAsks),
                    retryInterval.toMillis(), retryInterval.toMillis(), TimeUnit.MILLISECONDS);
            timer.scheduleAtFixedRate(() -> safeTick("directory-gc", this::gcTombstones),
                    directorySyncInterval.toMillis(), directorySyncInterval.toMillis(),
                    TimeUnit.MILLISECONDS);
            if (store != null) {
                store.start();
            }
            started = true;
            LOG.log(System.Logger.Level.INFO, "[" + selfId + "] started on "
                    + transport.bindHost() + ":" + transport.port() + " peers=" + peerIds);
        } catch (RuntimeException failure) {
            // A partially started node must not keep the port bound or accept API calls.
            if (store != null) {
                store.close();
            }
            transport.close();
            timer.shutdownNow();
            replicationTimer.shutdownNow();
            if (storeTimer != null) {
                storeTimer.shutdownNow();
            }
            throw failure;
        }
    }

    private void safeTick(String name, Runnable task) {
        try {
            task.run();
        } catch (Throwable failure) {
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] " + name + " tick failed but will run again: " + failure, failure);
        }
    }

    private static void cancel(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    /** At most one heartbeat debug record per second; heartbeats run every 100 ms. */
    private static boolean debugDue(AtomicLong lastLogNanos) {
        long now = System.nanoTime();
        long previous = lastLogNanos.get();
        return (previous == 0 || now - previous > 1_000_000_000L)
                && lastLogNanos.compareAndSet(previous, now);
    }

    /**
     * Creates an actor on this node. {@code durable} opts into asynchronous replication.
     *
     * @throws IllegalArgumentException if the id is invalid or the type is unknown
     * @throws IllegalStateException if the node is not running or the actor already exists
     */
    public ActorId createActor(String actorId, String type, boolean durable) {
        return createActor(ActorId.of(actorId), type, durable, stateCapacity);
    }

    /** Convenience for callers that want the durable default. */
    public ActorId createActor(String actorId, String type) {
        return createActor(ActorId.of(actorId), type, true, stateCapacity);
    }

    /** Creates an actor with a per-actor state capacity, rounded up to a size class. */
    public ActorId createActor(String actorId, String type, boolean durable, int stateCapacity) {
        return createActor(ActorId.of(actorId), type, durable, stateCapacity);
    }

    /** Creates an actor on this node using an already validated {@link ActorId}. */
    public ActorId createActor(ActorId id, String type, boolean durable) {
        return createActor(id, type, durable, stateCapacity);
    }

    /** Creates an actor with a per-actor state capacity, rounded up to a size class. */
    public ActorId createActor(ActorId id, String type, boolean durable, int requestedCapacity) {
        ensureStarted();
        Supplier<Actor> factory = actorTypes.get(type);
        if (factory == null) {
            throw new IllegalArgumentException("unknown actor type: " + type);
        }
        int capacity = SizeClasses.capacityFor(requestedCapacity);
        Placement existing = directory.get(id).orElse(null);
        if ((existing != null && !existing.deleted()) || cells.containsKey(id)) {
            throw new IllegalStateException("actor already exists: " + id);
        }
        long epoch = existing == null ? 1 : existing.epoch() + 1;
        OffHeapBlock block = allocate(capacity);
        ActorCell cell = newCell(id, type, selfId, epoch, durable, factory, block);
        if (cells.putIfAbsent(id, cell) != null) {
            free(block);
            throw new IllegalStateException("actor already exists: " + id);
        }
        replicas.remove(id);
        pushSources.remove(id);
        Placement placement = new Placement(id, selfId, epoch, durable, type, capacity, false);
        directory.apply(placement);
        broadcast(placementMessage(placement));
        notifyListeners(listener -> listener.onPlacement(id, placement));
        if (durable) {
            String replica = chooseReplica(id);
            cell.replicaNode(replica);
            if (replica != null) {
                sendSync(cell, true);
            } else {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] durable actor " + id
                                + " has no replica; it is not protected by failover");
            }
        }
        return id;
    }

    /**
     * Sends a message to an actor. Delivery is asynchronous; the call returns after routing or
     * deferral. Cross-node delivery is retried until acknowledged or the call timeout expires.
     */
    public TellOutcome tell(ActorId actor, byte[] payload) {
        ensureStarted();
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(payload, "payload");
        long frame = 1L + 4 + Utf8.encodedLength(actor.value()) + 8 + 4 + payload.length;
        if (frame > org.openmesh.vm.transport.Codec.MAX_BYTES) {
            throw new IllegalArgumentException("message for " + actor
                    + " exceeds the wire frame limit (" + frame + " > "
                    + org.openmesh.vm.transport.Codec.MAX_BYTES + " bytes)");
        }
        Message message = new Message(messageIds.incrementAndGet(), selfId, payload);
        return routeTell(actor, message);
    }

    /** Reads the current state using the default call timeout. */
    public StateSnapshot queryState(ActorId actor) {
        return queryState(actor, callTimeout);
    }

    /**
     * Reads the current state from the owner, waiting for a consistent snapshot.
     *
     * @throws IllegalStateException if the actor is unknown, unreachable, or the timeout expires
     */
    public StateSnapshot queryState(ActorId actor, Duration timeout) {
        ensureStarted();
        Placement placement = directory.get(actor).orElseThrow(
                () -> new IllegalStateException("unknown actor: " + actor));
        if (placement.nodeId().equals(selfId)) {
            return localSnapshot(actor, timeout);
        }
        long requestId = requestIds.getAndIncrement();
        WireMessage reply = exchange(placement.nodeId(), requestId,
                new WireMessage.Query(actor, requestId), timeout, "query " + actor);
        if (!(reply instanceof WireMessage.QueryReply queryReply) || !queryReply.found()) {
            throw new IllegalStateException("actor not found: " + actor);
        }
        return StateSnapshot.trusted(actor, queryReply.ownerNode(), queryReply.epoch(),
                queryReply.version(), queryReply.state(), queryReply.mailboxSize());
    }

    /** Registers best-effort ownership and membership callbacks. */
    public AutoCloseable addListener(NodeListener listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void notifyListeners(Consumer<NodeListener> event) {
        if (listeners.isEmpty()) {
            return;
        }
        try {
            listenerExecutor.execute(() -> {
                for (NodeListener listener : listeners) {
                    try {
                        event.accept(listener);
                    } catch (RuntimeException e) {
                        LOG.log(System.Logger.Level.WARNING,
                                "[" + selfId + "] node listener failed: " + e);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            listenerDropped.incrementAndGet();
        }
    }

    /** Point-in-time view of the actors this node owns. */
    public List<ActorInfo> localActors() {
        List<ActorInfo> result = new ArrayList<>(cells.size());
        for (ActorCell cell : cells.values()) {
            result.add(toInfo(cell));
        }
        return List.copyOf(result);
    }

    /** Point-in-time view of one locally owned actor. */
    public Optional<ActorInfo> localActor(ActorId id) {
        ActorCell cell = cells.get(id);
        return cell == null ? Optional.empty() : Optional.of(toInfo(cell));
    }

    private static ActorInfo toInfo(ActorCell cell) {
        return new ActorInfo(cell.id(), cell.type(), cell.durable(), cell.version(),
                cell.mailboxDepth(), cell.replicaNode(), cell.epoch(),
                (int) cell.stateCapacity());
    }

    /** Registers a node-local push sink. */
    public LocalEndpoint openEndpoint(Endpoint sink) {
        ensureStarted();
        Objects.requireNonNull(sink, "sink");
        long id = endpointIds.incrementAndGet();
        endpoints.put(id, sink);
        return new LocalEndpoint(this, id);
    }

    /** Delivers bytes to a node-local endpoint; false when it is unknown or refused. */
    public boolean sendEndpoint(long endpointId, byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        Endpoint endpoint = endpoints.get(endpointId);
        if (endpoint == null) {
            endpointDropped.incrementAndGet();
            return false;
        }
        try {
            boolean accepted = endpoint.deliver(payload);
            if (!accepted) {
                endpointDropped.incrementAndGet();
            }
            return accepted;
        } catch (RuntimeException e) {
            endpointDropped.incrementAndGet();
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] endpoint " + endpointId + " failed: " + e);
            return false;
        }
    }

    void closeEndpoint(long endpointId) {
        endpoints.remove(endpointId);
    }

    /** Sends one ask and waits for exactly one reply. */
    public byte[] ask(ActorId actor, byte[] payload, Duration timeout) {
        return ask(actor, payload, timeout, Durability.NONE);
    }

    /** Sends one ask and waits for exactly one reply. */
    public byte[] ask(ActorId actor, byte[] payload, Duration timeout, Durability durability) {
        Objects.requireNonNull(durability, "durability");
        long deadline = System.nanoTime() + timeout.toNanos();
        AskResult result = askResult(actor, payload, timeout);
        if (durability == Durability.NONE) {
            return result.payload();
        }
        Placement placement = directory.get(actor).orElse(null);
        if (placement == null || !placement.durable()) {
            throw new UnreplicatedException("actor " + actor + " is volatile");
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new AskTimeoutException(
                    "ask " + actor + " timed out before the replica acknowledgement");
        }
        try {
            flush(actor, Duration.ofNanos(remaining));
        } catch (IllegalStateException e) {
            throw new UnreplicatedException(
                    "durable ask for " + actor + " is not replicated: " + e.getMessage());
        }
        return result.payload();
    }

    /** Sends one ask and returns the payload with the answering owner and epoch. */
    public AskResult askResult(ActorId actor, byte[] payload, Duration timeout) {
        try {
            return askResultAsync(actor, payload, timeout).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while asking " + actor, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("ask " + actor + " failed", cause);
        }
    }

    /** Asynchronous variant of {@link #ask}. */
    public CompletableFuture<byte[]> askAsync(ActorId actor, byte[] payload, Duration timeout) {
        return askResultAsync(actor, payload, timeout).thenApply(AskResult::payload);
    }

    /** Asynchronous ask that also reports the answering owner and epoch. */
    public CompletableFuture<AskResult> askResultAsync(ActorId actor, byte[] payload,
                                                       Duration timeout) {
        ensureStarted();
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        Placement placement = directory.get(actor).orElse(null);
        if (placement == null || placement.deleted()) {
            return CompletableFuture.failedFuture(
                    new ActorUnavailableException("unknown actor: " + actor));
        }
        byte[] request = payload.clone();
        long requestId = requestIds.getAndIncrement();
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<AskResult> future = new CompletableFuture<>();
        if (placement.nodeId().equals(selfId)) {
            ActorCell cell = cells.get(actor);
            if (cell == null) {
                return CompletableFuture.failedFuture(
                        new ActorUnavailableException("actor is not local: " + actor));
            }
            PendingAsk pending = new PendingAsk(actor, request, future, deadline, 0L,
                    selfId, placement.epoch());
            pendingAsks.put(requestId, pending);
            if (!cell.offer(Message.ask(requestId, selfId, request))) {
                pendingAsks.remove(requestId);
                return CompletableFuture.failedFuture(
                        new ActorUnavailableException("mailbox is full for " + actor));
            }
        } else {
            PendingAsk pending = new PendingAsk(actor, request, future, deadline,
                    System.nanoTime() + retryInterval.toNanos(), placement.nodeId(),
                    placement.epoch());
            pendingAsks.put(requestId, pending);
            sendAsk(requestId, pending);
        }
        return withAskTimeout(actor, timeout, requestId, future);
    }

    private CompletableFuture<AskResult> withAskTimeout(ActorId actor, Duration timeout,
                                                        long requestId,
                                                        CompletableFuture<AskResult> future) {
        CompletableFuture<AskResult> result = new CompletableFuture<>();
        future.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((value, failure) -> {
                    if (failure == null) {
                        result.complete(value);
                        return;
                    }
                    pendingAsks.remove(requestId);
                    Throwable cause = failure instanceof java.util.concurrent.CompletionException
                            && failure.getCause() != null ? failure.getCause() : failure;
                    if (cause instanceof TimeoutException) {
                        askTimeouts.incrementAndGet();
                        result.completeExceptionally(new AskTimeoutException(
                                "ask " + actor + " timed out after " + timeout.toMillis() + " ms"));
                    } else {
                        result.completeExceptionally(cause);
                    }
                });
        return result;
    }

    private void sendAsk(long requestId, PendingAsk pending) {
        send(pending.ownerNode, new WireMessage.Ask(pending.actor, requestId, pending.payload));
    }

    private void retryAsks() {
        long now = System.nanoTime();
        for (Map.Entry<Long, PendingAsk> entry : pendingAsks.entrySet()) {
            PendingAsk pending = entry.getValue();
            if (pending.future.isDone() || pending.ownerNode.equals(selfId)) {
                continue;
            }
            if (now >= pending.deadlineNanos) {
                if (pendingAsks.remove(entry.getKey(), pending)) {
                    askTimeouts.incrementAndGet();
                    pending.future.completeExceptionally(new AskTimeoutException(
                            "ask " + pending.actor + " timed out"));
                }
                continue;
            }
            if (now < pending.nextAttemptNanos) {
                continue;
            }
            Placement placement = directory.get(pending.actor).orElse(null);
            if (placement == null || placement.deleted()) {
                if (pendingAsks.remove(entry.getKey(), pending)) {
                    pending.future.completeExceptionally(new ActorUnavailableException(
                            "unknown actor: " + pending.actor));
                }
                continue;
            }
            pending.ownerNode = placement.nodeId();
            pending.epoch = placement.epoch();
            pending.attempts++;
            long backoff = Math.min(1_000_000_000L,
                    retryInterval.toNanos() << Math.min(pending.attempts, 4));
            pending.nextAttemptNanos = now + backoff;
            sendAsk(entry.getKey(), pending);
        }
    }

    private void onAskRequest(String from, WireMessage.Ask ask) {
        AskKey key = new AskKey(from, ask.requestId());
        CachedAskReply cached = lookupAskReply(key);
        if (cached != null) {
            sendAskReply(from, ask.requestId(), cached);
            return;
        }
        Placement placement = directory.get(ask.actor()).orElse(null);
        if (placement != null && !placement.deleted() && !placement.nodeId().equals(selfId)) {
            // Stale route during a move/promotion: drop it and let the requester re-resolve.
            return;
        }
        ActorCell cell = cells.get(ask.actor());
        if (placement == null || placement.deleted() || cell == null) {
            CachedAskReply gone = new CachedAskReply(false, "", 0L, new byte[0], "gone",
                    System.nanoTime() + callTimeout.toNanos());
            cacheAskReply(key, gone);
            sendAskReply(from, ask.requestId(), gone);
            return;
        }
        PendingRemoteAsk pending = new PendingRemoteAsk(ask.actor(), placement.nodeId(),
                placement.epoch());
        remoteAsks.put(key, pending);
        if (!cell.offer(Message.ask(ask.requestId(), from, ask.payload()))) {
            remoteAsks.remove(key, pending);
            CachedAskReply failed = new CachedAskReply(false, "", 0L, new byte[0], "failed",
                    System.nanoTime() + callTimeout.toNanos());
            cacheAskReply(key, failed);
            sendAskReply(from, ask.requestId(), failed);
        }
    }

    private void onAskReply(String from, WireMessage.AskReply reply) {
        PendingAsk waiter = pendingAsks.get(reply.requestId());
        if (waiter == null || !from.equals(waiter.ownerNode)) {
            // A late reply from an old owner must not complete a retried ask.
            return;
        }
        if (!pendingAsks.remove(reply.requestId(), waiter)) {
            return;
        }
        if (!reply.ok()) {
            if ("gone".equals(reply.error())) {
                Placement current = directory.get(waiter.actor).orElse(null);
                if (current != null && !current.deleted()
                        && !current.nodeId().equals(waiter.ownerNode)) {
                    // The actor moved; re-arm the retry against the new owner.
                    waiter.ownerNode = current.nodeId();
                    waiter.epoch = current.epoch();
                    waiter.nextAttemptNanos = 0;
                    pendingAsks.put(reply.requestId(), waiter);
                    return;
                }
                waiter.future.completeExceptionally(
                        new ActorUnavailableException("actor is gone: " + waiter.actor));
            } else {
                String code = reply.error() == null || reply.error().isBlank()
                        ? "failed" : reply.error();
                waiter.future.completeExceptionally(
                        new ActorFailedException(code, "actor failed ask " + waiter.actor));
            }
            return;
        }
        waiter.future.complete(new AskResult(reply.payload(), reply.ownerNode(), reply.epoch()));
    }

    private void sendAskReply(String to, long requestId, CachedAskReply reply) {
        send(to, new WireMessage.AskReply(requestId, reply.ok(), reply.ownerNode(), reply.epoch(),
                reply.payload(), reply.error()));
    }

    private CachedAskReply lookupAskReply(AskKey key) {
        synchronized (askReplies) {
            CachedAskReply reply = askReplies.get(key);
            if (reply == null) {
                return null;
            }
            if (reply.expiresAtNanos() <= System.nanoTime()) {
                askReplies.remove(key);
                askReplyBytes -= reply.retainedBytes();
                return null;
            }
            return reply;
        }
    }

    private void cacheAskReply(AskKey key, CachedAskReply reply) {
        synchronized (askReplies) {
            long now = System.nanoTime();
            var iterator = askReplies.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (entry.getValue().expiresAtNanos() <= now) {
                    askReplyBytes -= entry.getValue().retainedBytes();
                    iterator.remove();
                }
            }
            int bytes = reply.retainedBytes();
            while (!askReplies.isEmpty()
                    && (askReplies.size() >= maxPendingTells
                        || askReplyBytes + bytes > maxPendingTellBytes)) {
                var eldest = askReplies.entrySet().iterator().next();
                askReplyBytes -= eldest.getValue().retainedBytes();
                askReplies.remove(eldest.getKey());
            }
            if (askReplies.size() >= maxPendingTells
                    || askReplyBytes + bytes > maxPendingTellBytes) {
                return;
            }
            CachedAskReply previous = askReplies.put(key, reply);
            if (previous != null) {
                askReplyBytes -= previous.retainedBytes();
            }
            askReplyBytes += bytes;
        }
    }

    private void deliverReply(long messageId, String sender, byte[] payload, String error) {
        if (sender.equals(selfId)) {
            PendingAsk waiter = pendingAsks.remove(messageId);
            if (waiter == null) {
                return;
            }
            if (error != null) {
                waiter.future.completeExceptionally(
                        new ActorFailedException(error, "actor failed ask " + messageId));
            } else {
                waiter.future.complete(new AskResult(payload, waiter.ownerNode, waiter.epoch));
            }
            return;
        }
        AskKey key = new AskKey(sender, messageId);
        PendingRemoteAsk pending = remoteAsks.remove(key);
        if (pending == null) {
            return;
        }
        boolean ok = error == null;
        CachedAskReply reply = new CachedAskReply(ok, pending.ownerNode(), pending.epoch(),
                payload, ok ? "" : error,
                System.nanoTime() + callTimeout.toNanos());
        cacheAskReply(key, reply);
        sendAskReply(sender, messageId, reply);
    }

    /**
     * Forces replication and returns the acknowledged version using the default timeout.
     *
     * <p>For a volatile actor this returns the current version immediately; that is not a
     * durability guarantee. A durable actor without a live replica cannot be flushed and fails
     * with {@link IllegalStateException}, both locally and when the request arrives over the
     * wire.</p>
     */
    public long flush(ActorId actor) {
        return flush(actor, callTimeout);
    }

    /**
     * Forces replication and returns the acknowledged version.
     *
     * <p>The immediate waiter expires with {@code timeout}. A remote flush carries no deadline;
     * the owner applies its configured call timeout, while the caller's {@code timeout} bounds
     * its own wait.</p>
     */
    public long flush(ActorId actor, Duration timeout) {
        ensureStarted();
        Placement placement = directory.get(actor).orElseThrow(
                () -> new IllegalStateException("unknown actor: " + actor));
        if (placement.nodeId().equals(selfId)) {
            return flushLocal(actor, timeout);
        }
        long requestId = requestIds.getAndIncrement();
        WireMessage reply = exchange(placement.nodeId(), requestId,
                new WireMessage.Flush(actor, requestId), timeout, "flush " + actor);
        if (!(reply instanceof WireMessage.FlushReply flushReply) || !flushReply.ok()) {
            throw new IllegalStateException("flush failed for " + actor);
        }
        return flushReply.version();
    }

    /** Moves an actor to another node using the default timeout. */
    public void move(ActorId actor, String targetNode) {
        move(actor, targetNode, callTimeout);
    }

    /**
     * Moves an actor to another node. The state and the mailbox drained at freeze time are
     * transferred byte-for-byte. A move that fails before the target installs leaves the actor on
     * the owner; a timeout after installation can leave copies on both nodes (SPEC §11).
     *
     * @throws IllegalArgumentException if the target is unknown or already the owner
     * @throws IllegalStateException if the actor is unknown or the move times out
     */
    public void move(ActorId actor, String targetNode, Duration timeout) {
        ensureStarted();
        if (!targetNode.equals(selfId) && !peerIds.contains(targetNode)) {
            throw new IllegalArgumentException("unknown target node: " + targetNode);
        }
        Placement placement = directory.get(actor).orElseThrow(
                () -> new IllegalStateException("unknown actor: " + actor));
        if (placement.nodeId().equals(selfId)) {
            if (targetNode.equals(selfId)) {
                throw new IllegalArgumentException("actor is already on " + targetNode);
            }
            awaitDone(initiateMove(actor, targetNode, timeout), timeout, "move " + actor);
            return;
        }
        long requestId = requestIds.getAndIncrement();
        WireMessage reply = exchange(placement.nodeId(), requestId,
                new WireMessage.Move(actor, targetNode, requestId), timeout, "move " + actor);
        if (!(reply instanceof WireMessage.MoveReply moveReply) || !moveReply.ok()) {
            throw new IllegalStateException("move failed: "
                    + (reply instanceof WireMessage.MoveReply mr ? mr.error() : reply));
        }
    }

    /** Deletes an actor and applies a tombstone; idempotent for an unknown or deleted id. */
    public boolean deleteActor(ActorId actor, Duration timeout) {
        ensureStarted();
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        Placement placement = directory.get(actor).orElse(null);
        for (int attempt = 0; attempt < 3; attempt++) {
            if (placement == null || placement.deleted()) {
                return false;
            }
            if (placement.nodeId().equals(selfId)) {
                return deleteLocal(actor, placement, timeout);
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IllegalStateException("delete timed out for " + actor);
            }
            long requestId = requestIds.getAndIncrement();
            WireMessage reply = exchange(placement.nodeId(), requestId,
                    new WireMessage.Delete(actor, requestId), Duration.ofNanos(remaining),
                    "delete " + actor);
            if (!(reply instanceof WireMessage.DeleteReply deleteReply)) {
                throw new IllegalStateException("delete failed for " + actor);
            }
            if (!deleteReply.error().isEmpty()) {
                if ("moved".equals(deleteReply.error())) {
                    Placement current = directory.get(actor).orElse(null);
                    if (current != null && !current.deleted()
                            && !current.nodeId().equals(placement.nodeId())) {
                        placement = current;
                        continue;
                    }
                }
                throw new IllegalStateException(
                        "delete failed for " + actor + ": " + deleteReply.error());
            }
            if (deleteReply.ok()) {
                return true;
            }
            Placement current = directory.get(actor).orElse(null);
            if (current == null || current.deleted()
                    || current.nodeId().equals(placement.nodeId())) {
                return false;
            }
            placement = current;
        }
        return false;
    }

    private boolean deleteLocal(ActorId actor, Placement placement, Duration timeout) {
        ActorCell cell = cells.get(actor);
        if (cell == null) {
            return false;
        }
        // Freeze first: a timeout must leave the actor owned and deletable, not orphaned.
        cell.freeze(timeout);
        if (!cells.remove(actor, cell)) {
            return false;
        }
        cell.dispose();
        replicas.remove(actor);
        pushSources.remove(actor);
        failPendingAsks(actor);
        failRemoteAsks(actor);
        long epoch = placement.epoch() + 1;
        if (epoch > MAX_EPOCH) {
            throw new IllegalStateException("cannot delete " + actor + ": epoch limit reached");
        }
        Placement tombstone = new Placement(actor, selfId, epoch, placement.durable(),
                placement.type(), placement.stateCapacity(), true);
        directory.apply(tombstone);
        broadcast(placementMessage(tombstone));
        notifyListeners(listener -> listener.onActorRemoved(actor));
        notifyListeners(listener -> listener.onPlacement(actor, tombstone));
        return true;
    }

    private void failPendingAsks(ActorId actor) {
        for (Map.Entry<Long, PendingAsk> entry : pendingAsks.entrySet()) {
            PendingAsk pending = entry.getValue();
            if (pending.actor.equals(actor) && pendingAsks.remove(entry.getKey(), pending)) {
                pending.future.completeExceptionally(
                        new ActorUnavailableException("actor was deleted: " + actor));
            }
        }
    }

    private void failRemoteAsks(ActorId actor) {
        for (Map.Entry<AskKey, PendingRemoteAsk> entry : remoteAsks.entrySet()) {
            PendingRemoteAsk pending = entry.getValue();
            if (!pending.actor().equals(actor) || !remoteAsks.remove(entry.getKey(), pending)) {
                continue;
            }
            CachedAskReply gone = new CachedAskReply(false, "", 0L, new byte[0], "gone",
                    System.nanoTime() + callTimeout.toNanos());
            cacheAskReply(entry.getKey(), gone);
            sendAskReply(entry.getKey().requester(), entry.getKey().requestId(), gone);
        }
    }

    /** Last known placement of an actor, if the directory has heard of it. */
    public Optional<Placement> placement(ActorId actor) {
        return directory.get(actor);
    }

    /** Test/diagnostic view of a locally held replica. */
    Optional<ReplicaData> replicaData(ActorId actor) {
        return Optional.ofNullable(replicas.get(actor));
    }

    int localCellCount() {
        return cells.size();
    }

    /** Diagnostic: number of query replies that copied state (the capacity guard admitted). */
    long queryStateCopies() {
        return queryStateCopies.get();
    }

    /** Diagnostic: number of directory snapshots started, one per sendDirectoryTo call. */
    long directorySnapshots() {
        return directorySnapshots.get();
    }

    int replicaCount() {
        return replicas.size();
    }

    int directorySize() {
        return directory.size();
    }

    /** Diagnostic view of the transport sessions; used by connection regression tests. */
    java.util.List<TcpTransport.SessionInfo> transportSessions() {
        return transport.sessions();
    }

    /** Diagnostic count of replication tasks dispatched by the tick. */
    long replicationDispatches() {
        return replicationDispatches.get();
    }

    /** Diagnostic: the in-flight full snapshot for a local actor, or 0. */
    long inFlightFlushSnapshot(ActorId actor) {
        ActorCell cell = cells.get(actor);
        return cell == null ? 0 : cell.inFlightFullSnapshotId();
    }

    boolean isReplicated(ActorId actor) {
        ActorCell cell = cells.get(actor);
        return cell != null && cell.replicaNode() != null;
    }

    Duration retryInterval() {
        return retryInterval;
    }

    Duration callTimeout() {
        return callTimeout;
    }

    /** True while heartbeats from the peer keep it inside the failure timeout. */
    public boolean isAlive(String nodeId) {
        return alive.contains(nodeId);
    }

    /**
     * The node's {@link ClusterStore}, available only when the store was enabled on the builder.
     *
     * @return the store facade
     * @throws IllegalStateException when the store is not enabled
     */
    public ClusterStore store() {
        if (store == null) {
            throw new IllegalStateException("store is not enabled");
        }
        return store.store();
    }

    /** Operational snapshot for health endpoints and the CLI. */
    public NodeHealth health() {
        int alivePeers = 0;
        for (String peer : peerIds) {
            if (alive.contains(peer)) {
                alivePeers++;
            }
        }
        int unsynced = 0;
        int lagging = 0;
        int unreplicated = 0;
        int mailboxDepth = 0;
        for (ActorCell cell : cells.values()) {
            mailboxDepth += cell.mailboxDepth();
            if (cell.hasUnsyncedMailbox()) {
                unsynced++;
            }
            if (cell.durable() && cell.replicaNode() == null) {
                unreplicated++;
            }
            if (cell.durable() && cell.replicaNode() != null
                    && cell.lastAckedVersion() < cell.version()) {
                lagging++;
            }
        }
        int flushCount = 0;
        long oldestFlushMillis = 0;
        long now = System.nanoTime();
        int pendingRepairs = repairQueue.size();
        long oldestRepairMillis = 0;
        for (Long queuedAt : repairQueuedAt.values()) {
            oldestRepairMillis = Math.max(oldestRepairMillis, (now - queuedAt) / 1_000_000L);
        }
        for (List<FlushWaiter> waiters : flushWaiters.values()) {
            synchronized (waiters) {
                flushCount += waiters.size();
                for (FlushWaiter waiter : waiters) {
                    oldestFlushMillis = Math.max(oldestFlushMillis,
                            (now - waiter.createdAt) / 1_000_000L);
                }
            }
        }
        long oldestTellMillis = 0;
        long callNanos = callTimeout.toNanos();
        for (PendingTell pending : pendingTells.values()) {
            long createdAt = pending.deadline - callNanos;
            oldestTellMillis = Math.max(oldestTellMillis,
                    (now - createdAt) / 1_000_000L);
        }
        long oldestDeadMillis = 0;
        for (String peer : dead) {
            Long seen = lastSeen.get(peer);
            if (seen != null) {
                oldestDeadMillis = Math.max(oldestDeadMillis, (now - seen) / 1_000_000L);
            }
        }
        return new NodeHealth(selfId, started, closed, cells.size(), replicas.size(),
                unreplicated, peerIds.size(), alivePeers, dead.size(), List.copyOf(dead),
                oldestDeadMillis, pendingTells.size(), oldestTellMillis, pendingPushes.size(),
                moves.size(), directory.size(), flushCount, oldestFlushMillis, unsynced,
                lagging, mailboxDepth, transport.outboundQueueDepth(), transport.droppedFrames(),
                inboundDroppedFrames.get(), transport.inboundRejections(),
                transport.acceptFailures(), transport.outboundQueuedBytes(), pendingRepairs,
                oldestRepairMillis, allocatedBlocks(), slabCount(), mailboxRejected.get(),
                endpointDropped.get(), askTimeouts.get(), directory.tombstoneCount(),
                store == null ? null : store.stats());
    }

    /**
     * Queries another member's current {@link NodeHealth}.
     *
     * <p>An unknown node, a rejected send, or a reply that is not a valid snapshot for the named
     * peer yields {@link Optional#empty()}; a self probe returns this node's own health without
     * going to the transport; a peer that was sent the request but did not answer throws
     * {@link HealthTimeoutException}. There is deliberately no liveness shortcut: a
     * connected-but-silent peer is a timeout, not an absent node.</p>
     *
     * @param nodeId  the member to ask
     * @param timeout how long to wait for the reply
     * @return the peer's snapshot, or empty when the request was refused, the peer reported
     *         failure, or the reply was not a valid snapshot for the named peer
     * @throws IllegalArgumentException for a negative or zero timeout
     * @throws HealthTimeoutException  when the peer stays silent past the deadline
     * @throws IllegalStateException   when this node is not running or 64 probes are already
     *                                 in flight
     */
    public Optional<NodeHealth> remoteHealth(String nodeId, Duration timeout) {
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        ensureStarted();
        if (!isMember(nodeId)) {
            return Optional.empty();
        }
        if (nodeId.equals(selfId)) {
            return Optional.of(health());
        }
        if (pendingHealthRequests.incrementAndGet() > MAX_PENDING_HEALTH_REQUESTS) {
            pendingHealthRequests.decrementAndGet();
            throw new IllegalStateException("too many pending health requests");
        }
        try {
            long requestId = requestIds.incrementAndGet();
            CompletableFuture<WireMessage> future = new CompletableFuture<>();
            pendingReplies.put(requestId, new PendingReply(future, nodeId));
            try {
                if (!send(nodeId, new WireMessage.HealthRequest(requestId, nodeId))) {
                    return Optional.empty();
                }
                WireMessage reply;
                try {
                    reply = awaitReply(future, timeout, "health " + nodeId);
                } catch (IllegalStateException e) {
                    if (e.getCause() instanceof TimeoutException) {
                        throw new HealthTimeoutException("health of " + nodeId + " timed out", e);
                    }
                    throw e;
                }
                if (!(reply instanceof WireMessage.HealthReply healthReply) || !healthReply.ok()) {
                    return Optional.empty();
                }
                if (!healthReply.nodeId().equals(nodeId)) {
                    LOG.log(System.Logger.Level.DEBUG,
                            "[" + selfId + "] ignoring health reply for " + nodeId
                                    + " claiming " + TcpTransport.displayId(healthReply.nodeId()));
                    return Optional.empty();
                }
                WireMessage.WireHealth wire = healthReply.health();
                if (wire == null) {
                    return Optional.empty();
                }
                if (!wire.nodeId().equals(nodeId)) {
                    LOG.log(System.Logger.Level.DEBUG,
                            "[" + selfId + "] ignoring health snapshot for " + nodeId
                                    + " claiming " + TcpTransport.displayId(wire.nodeId()));
                    return Optional.empty();
                }
                return Optional.of(HealthWire.fromWire(wire));
            } finally {
                pendingReplies.remove(requestId);
            }
        } finally {
            pendingHealthRequests.decrementAndGet();
        }
    }

    /** Test hook: health probes currently holding one of the 64 permits. */
    int pendingHealthRequestCount() {
        return pendingHealthRequests.get();
    }

    /**
     * Reads this node's health plus every configured peer's, in parallel under one deadline.
     *
     * <p>Peer failures are omitted rather than fatal, so a cluster with an unreachable or silent
     * member still returns the reachable nodes (always including this one).</p>
     *
     * @throws IllegalArgumentException for a negative or zero timeout
     * @throws IllegalStateException   when this node is not running
     */
    public Map<String, NodeHealth> clusterHealth(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        ensureStarted();
        Map<String, NodeHealth> result = new LinkedHashMap<>();
        result.put(selfId, health());
        List<String> peers = new ArrayList<>();
        for (String peer : peerIds) {
            if (!peer.equals(selfId)) {
                peers.add(peer);
            }
        }
        if (peers.isEmpty()) {
            return result;
        }
        ExecutorService pool = healthPool();
        long deadline = System.nanoTime() + timeout.toNanos();
        List<Map.Entry<String, Future<Optional<NodeHealth>>>> queries = new ArrayList<>(peers.size());
        for (String peer : peers) {
            // Each probe gets only the budget left on the shared deadline, never a fresh timeout.
            Duration budget = Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
            try {
                queries.add(Map.entry(peer,
                        pool.<Optional<NodeHealth>>submit(() -> remoteHealth(peer, budget))));
            } catch (RejectedExecutionException e) {
                // The pool is shutting down; the remaining peers are absent, not fatal.
                break;
            }
        }
        for (int i = 0; i < queries.size(); i++) {
            Map.Entry<String, Future<Optional<NodeHealth>>> query = queries.get(i);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                // A peer that answered before a slow peer consumed the deadline must still count;
                // only futures that are actually still running are dropped.
                includeCompleted(query, result);
                continue;
            }
            try {
                query.getValue().get(remaining, TimeUnit.NANOSECONDS)
                        .ifPresent(health -> result.put(query.getKey(), health));
            } catch (TimeoutException e) {
                query.getValue().cancel(true);
            } catch (CancellationException e) {
                // Cancelled above or by shutdown: the peer is omitted.
            } catch (ExecutionException e) {
                LOG.log(System.Logger.Level.DEBUG,
                        "[" + selfId + "] health of " + query.getKey() + " failed: " + e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cancelRemaining(queries, i);
                break;
            }
        }
        return result;
    }

    /** Cancels every probe from {@code from} onward; used when the caller is interrupted. */
    private static void cancelRemaining(
            List<Map.Entry<String, Future<Optional<NodeHealth>>>> queries, int from) {
        for (int i = from; i < queries.size(); i++) {
            queries.get(i).getValue().cancel(true);
        }
    }

    /** Takes a finished answer after the shared deadline; cancels the future only if it runs. */
    private static void includeCompleted(
            Map.Entry<String, Future<Optional<NodeHealth>>> query,
            Map<String, NodeHealth> result) {
        Future<Optional<NodeHealth>> future = query.getValue();
        if (!future.isDone()) {
            future.cancel(true);
            return;
        }
        if (future.isCancelled()) {
            return;
        }
        try {
            future.get(0, TimeUnit.NANOSECONDS)
                    .ifPresent(health -> result.put(query.getKey(), health));
        } catch (TimeoutException | ExecutionException | CancellationException e) {
            // Finished without a usable snapshot: omit this peer.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Lazily creates the fan-out pool, sized to the configured membership (2-8 threads). */
    private ExecutorService healthPool() {
        synchronized (healthPoolLock) {
            if (healthPoolShutdown) {
                throw new IllegalStateException("node is closed");
            }
            if (healthPool == null) {
                int threads = Math.min(8, Math.max(2, peerIds.size()));
                healthPool = Executors.newFixedThreadPool(threads, runnable -> {
                    Thread thread = new Thread(runnable, "openmesh-" + selfId + "-health");
                    thread.setDaemon(true);
                    return thread;
                });
            }
            return healthPool;
        }
    }

    /** Announces `LEAVE`, stops all tasks, closes the transport, and releases state. */
    @Override
    public void close() {
        shutdown(true);
    }

    /** Simulates an abrupt process death: no LEAVE, no graceful cleanup of running actors. */
    void crash() {
        shutdown(false);
    }

    /** Test hook: drop the TCP session while the peer stays alive. */
    void dropConnectionTo(String peer) {
        transport.dropConnection(peer);
    }

    private volatile Runnable flushWaiterHook = () -> {
    };

    /** Test hook: runs between reserving a flush snapshot and registering its waiter. */
    void setFlushWaiterHook(Runnable hook) {
        this.flushWaiterHook = hook == null ? () -> {
        } : hook;
    }

    private void shutdown(boolean graceful) {
        if (closed) {
            return;
        }
        closed = true;
        if (graceful && started) {
            LOG.log(System.Logger.Level.INFO, "[" + selfId + "] closing gracefully");
            sendBroadcast(new WireMessage.Leave(selfId, incarnation));
            transport.awaitOutbound(300);
        }
        if (store != null) {
            store.close();
        }
        ExecutorService health;
        synchronized (healthPoolLock) {
            healthPoolShutdown = true;
            health = healthPool;
            healthPool = null;
        }
        if (health != null) {
            health.shutdownNow();
        }
        transport.close();
        timer.shutdownNow();
        replicationTimer.shutdownNow();
        listenerExecutor.shutdownNow();
        if (storeTimer != null) {
            storeTimer.shutdownNow();
        }
        actorExecutor.shutdownNow();
        for (ActorCell cell : cells.values()) {
            cell.dispose();
        }
        closeAllocators();
    }

    private CompletableFuture<Void> initiateMove(ActorId actor, String targetNode,
                                                 Duration timeout) {
        ActorCell cell = cells.get(actor);
        if (cell == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("actor is not on this node: " + actor));
        }
        if (targetNode.equals(selfId)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("actor is already on " + targetNode));
        }
        if (dead.contains(targetNode)) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("target node " + targetNode + " is dead"));
        }
        if (cell.epoch() >= MAX_EPOCH) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("epoch limit reached for " + actor));
        }
        if (moves.size() >= maxMoves) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("too many in-flight moves"));
        }
        long newEpoch = cell.epoch() + 1;
        MoveContext context = new MoveContext(cell, targetNode, newEpoch, timeout);
        if (moves.putIfAbsent(actor, context) != null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("a move is already in progress for " + actor));
        }
        ActorCell.Snapshot snapshot;
        try {
            snapshot = cell.freezeAndDrain(timeout);
        } catch (RuntimeException e) {
            moves.remove(actor, context);
            return CompletableFuture.failedFuture(e);
        }
        synchronized (context) {
            context.snapshot = snapshot;
            // The target may have died while this thread was freezing the actor. failMove
            // cannot unwind then (there is no snapshot yet), so it records the reason and this
            // side owns the cleanup. Unwinding twice would duplicate the restored mailbox.
            if (context.failureReason != null || dead.contains(targetNode)) {
                String reason = context.failureReason == null
                        ? "target node " + targetNode + " died" : context.failureReason;
                if (moves.remove(actor, context)) {
                    cell.restoreMailbox(snapshot.mailbox());
                    cell.unfreezeAndSchedule();
                }
                context.done.completeExceptionally(new IllegalStateException(reason));
                return context.done;
            }
            context.timeout = timer.schedule(() -> failMove(context, "move timed out"),
                    timeout.toMillis(), TimeUnit.MILLISECONDS);
            boolean sent = send(targetNode, new WireMessage.Transfer(actor, newEpoch,
                    cell.durable(), cell.type(), (int) cell.stateCapacity(), snapshot.version(),
                    snapshot.state(), snapshot.mailbox()));
            if (!sent) {
                if (moves.remove(actor, context)) {
                    cancel(context.timeout);
                    cell.restoreMailbox(snapshot.mailbox());
                    cell.unfreezeAndSchedule();
                }
                return CompletableFuture.failedFuture(
                        new IllegalStateException("cannot reach target node " + targetNode));
            }
            return context.done;
        }
    }

    /**
     * Fails the given move only if it is still the registered one. A stale timer entry must not
     * fail a newer move for the same actor.
     */
    private void failMove(MoveContext context, String reason) {
        synchronized (context) {
            if (moves.get(context.cell.id()) != context) {
                return;
            }
            ActorCell.Snapshot snapshot = context.snapshot;
            if (snapshot == null) {
                // The move is still freezing; initiateMove unwinds after the freeze because it
                // has the snapshot and this side must not touch the cell.
                context.failureReason = reason;
                return;
            }
            if (!moves.remove(context.cell.id(), context)) {
                return;
            }
            cancel(context.timeout);
            List<Message> restore = new ArrayList<>(snapshot.mailbox());
            restore.addAll(context.delivered);
            PendingPush pending = pendingPushes.get(context.cell.id());
            if (pending != null && pending.context == context) {
                pendingPushes.remove(context.cell.id(), pending);
                // An open cell still holds these messages in its mailbox. If a push had already
                // closed it, the drained messages exist only in the cancelled push.
                if (context.cell.isClosed()) {
                    restore.addAll(pending.messages);
                }
            }
            context.cell.restoreMailbox(restore);
            context.cell.unfreezeAndSchedule();
            context.done.completeExceptionally(new IllegalStateException(reason));
        }
    }

    private long flushLocal(ActorId actor, Duration timeout) {
        ActorCell cell = cells.get(actor);
        if (cell == null) {
            throw new IllegalStateException("actor is not on this node: " + actor);
        }
        long version = cell.version();
        if (!cell.durable()) {
            return version;
        }
        if (cell.replicaNode() == null) {
            throw new IllegalStateException("actor has no replica yet: " + actor);
        }
        if (flushIsDurable(cell, version)) {
            return version;
        }
        CompletableFuture<Long> future = new CompletableFuture<>();
        FlushWaiter waiter;
        try {
            waiter = beginFlush(cell, actor, version, null, 0, future, timeout);
        } catch (IllegalStateException cap) {
            throw new IllegalStateException("too many pending flushes");
        }
        if (waiter == null) {
            return future.getNow(version);
        }
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            removeFlushWaiter(actor, waiter);
            throw new IllegalStateException("flush timed out for " + actor, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during flush", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("flush failed for " + actor, e.getCause());
        }
    }

    /**
     * Reserves the full snapshot, registers the waiter, sends it, and completes immediately when
     * the snapshot was already acknowledged. Returns null when it completed the caller's callback;
     * throws {@link IllegalStateException} when the waiter cap is reached.
     */
    private FlushWaiter beginFlush(ActorCell cell, ActorId actor, long version, String replyTo,
                                   long requestId, CompletableFuture<Long> future,
                                   Duration timeout) {
        ActorCell.FlushReservation reservation =
                cell.reserveFlushSnapshot(version, cell.mailboxVersion());
        flushWaiterHook.run();
        FlushWaiter waiter = new FlushWaiter(version, replyTo, requestId, future,
                System.nanoTime(), reservation.snapshotId());
        if (!addFlushWaiter(actor, waiter, timeout)) {
            if (reservation.send()) {
                // This snapshot was never handed to the transport; release it so a later flush
                // does not wait for an acknowledgement that can never arrive. A reused
                // in-flight reservation belongs to another waiter and must stay.
                cell.abortFullSnapshot(reservation.snapshotId());
            }
            throw new IllegalStateException("too many pending flushes");
        }
        if (reservation.send()) {
            // Snapshotting may wait on a busy actor; do it off the caller thread so the
            // caller's timeout is real.
            actorExecutor.execute(() -> sendSync(cell, true, reservation.snapshotId()));
        }
        // The acknowledgement may have arrived before the waiter was registered; the event
        // that would complete it has already happened, so do not wait for it again.
        if (flushIsDurable(cell, version)) {
            removeFlushWaiter(actor, waiter);
            completeFlush(waiter, version);
            return null;
        }
        return waiter;
    }

    private void completeFlush(FlushWaiter waiter, long version) {
        if (waiter.replyTo != null) {
            send(waiter.replyTo, new WireMessage.FlushReply(waiter.requestId, true, version, ""));
        } else {
            waiter.future.complete(version);
        }
    }

    private TellOutcome routeTell(ActorId actor, Message message) {
        Placement placement = directory.get(actor).orElse(null);
        if (placement == null || placement.deleted()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] dropping message " + message.id() + " from "
                            + message.sender() + " to unknown actor " + actor);
            return TellOutcome.UNKNOWN_ACTOR;
        }
        if (placement.nodeId().equals(selfId)) {
            ActorCell cell = cells.get(actor);
            if (cell != null && cell.offer(message)) {
                return TellOutcome.QUEUED;
            }
            if (cell != null && cell.isFull(message.retainedBytes())) {
                mailboxRejected.incrementAndGet();
                LOG.log(System.Logger.Level.DEBUG,
                        "[" + selfId + "] dropping local tell to " + actor + ": mailbox is full");
                return TellOutcome.MAILBOX_FULL;
            }
            // The cell may be closing for a move, or the placement may be stale. Keep the
            // message pending so the retry loop can deliver it once the new owner is known.
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] deferring tell to " + actor + " while its owner changes");
        }
        int payloadBytes = message.retainedBytes();
        long totalBytes = pendingTellBytes.addAndGet(payloadBytes);
        if (pendingTells.size() >= maxPendingTells || totalBytes > maxPendingTellBytes) {
            pendingTellBytes.addAndGet(-payloadBytes);
            mailboxRejected.incrementAndGet();
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] dropping tell from " + message.sender() + " to " + actor
                            + ": pending-tell limit " + maxPendingTells + " / "
                            + maxPendingTellBytes + " bytes reached");
            return TellOutcome.MAILBOX_FULL;
        }
        long now = System.nanoTime();
        PendingTell pending = new PendingTell(actor, message,
                now + callTimeout.toNanos(), now + retryInterval.toNanos(), 0,
                placement.nodeId());
        pendingTells.put(tellKey(actor, message.id()), pending);
        if (!placement.nodeId().equals(selfId)) {
            send(placement.nodeId(), new WireMessage.Tell(actor, message.id(), message.payload()));
        }
        return TellOutcome.QUEUED;
    }

    private static long inboundRetainedBytes(WireMessage message) {
        return org.openmesh.vm.transport.WireSize.estimate(message);
    }

    private void retryTells() {
        long now = System.nanoTime();
        for (Map.Entry<TellKey, PendingTell> entry : pendingTells.entrySet()) {
            PendingTell pending = entry.getValue();
            if (now > pending.deadline) {
                if (pendingTells.remove(entry.getKey(), pending)) {
                    pendingTellBytes.addAndGet(-pending.message.retainedBytes());
                }
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] dropping undelivered tell "
                                + pending.message.id() + " from "
                                + pending.message.sender() + " to " + pending.actor
                                + ": retry deadline expired");
                continue;
            }
            if (now < pending.nextAttempt) {
                continue;
            }
            Placement placement = directory.get(pending.actor).orElse(null);
            if (placement == null) {
                continue;
            }
            long backoff = Math.min(1_000_000_000L,
                    retryInterval.toNanos() << Math.min(pending.attempts, 4));
            PendingTell next = new PendingTell(pending.actor, pending.message,
                    pending.deadline, now + backoff, pending.attempts + 1,
                    placement.nodeId());
            if (placement.nodeId().equals(selfId)) {
                ActorCell cell = cells.get(pending.actor);
                if (cell != null && cell.offer(pending.message)) {
                    if (pendingTells.remove(entry.getKey(), pending)) {
                        pendingTellBytes.addAndGet(-pending.message.retainedBytes());
                    }
                } else {
                    pendingTells.replace(entry.getKey(), pending, next);
                }
            } else if (!dead.contains(placement.nodeId())) {
                if (pendingTells.replace(entry.getKey(), pending, next)) {
                    send(placement.nodeId(),
                            new WireMessage.Tell(pending.actor, pending.message.id(),
                                    pending.message.payload()));
                }
            } else {
                pendingTells.replace(entry.getKey(), pending, next);
            }
        }
        for (Map.Entry<ActorId, PendingPush> entry : pendingPushes.entrySet()) {
            PendingPush push = entry.getValue();
            if (now > push.deadline) {
                LOG.log(System.Logger.Level.ERROR,
                        "[" + selfId + "] mailbox push for " + push.actor + " to " + push.targetNode
                                + " timed out; " + push.messages.size()
                                + " late messages could not be delivered");
                // Let failMove remove the pending entry under the context lock: it must still
                // see the pushed messages so a closed source cell can be restored with them.
                // Pass the context: a stale timer entry must not fail a newer move.
                failMove(push.context, "mailbox push timed out for " + push.actor);
                PendingPush leftover = pendingPushes.get(push.actor);
                if (leftover != null && leftover.context == push.context) {
                    pendingPushes.remove(push.actor, leftover);
                }
            } else if (now >= push.nextAttempt) {
                long backoff = Math.min(1_000_000_000L,
                        retryInterval.toNanos() << Math.min(push.attempts, 4));
                PendingPush next = new PendingPush(push.actor, push.targetNode,
                        push.epoch, push.pushId, push.messages, push.context, push.deadline,
                        now + backoff, push.attempts + 1, push.mailboxVersion);
                // Replace under the context lock: an ack removes the current record under the
                // same lock, so it cannot miss because a retry swapped the value underneath it.
                boolean replaced;
                synchronized (push.context) {
                    replaced = moves.get(push.actor) == push.context
                            && pendingPushes.replace(entry.getKey(), push, next);
                }
                if (replaced) {
                    sendPush(next);
                }
            }
        }
    }

    /** Exact encoded size of a {@link WireMessage.StateSync}, including every length prefix. */
    static long stateSyncSize(String actor, String owner, String type, byte[] state,
                              List<Message> mailbox) {
        long size = 1
                + 4 + Utf8.encodedLength(actor)
                + 4 + Utf8.encodedLength(owner)
                + 8 + 1
                + 4 + Utf8.encodedLength(type)
                + 4 + 8 + 1 + 8
                + 4 + state.length
                + 4
                + 8;
        for (Message message : mailbox) {
            size += 8 + 4 + Utf8.encodedLength(message.sender()) + 4 + message.payloadDirect().length;
        }
        return size;
    }


    private void replicatorTick() {
        long now = System.nanoTime();
        long retryAfter = retryInterval.toNanos();
        for (ActorCell cell : cells.values()) {
            if (!cell.durable() || cell.replicaNode() == null) {
                continue;
            }
            boolean initial = !cell.replicaSynced();
            if (initial) {
                // A full initial snapshot is copied like a repair: enqueue it for the paced
                // pump so a large rejoin cannot burst-copy every actor on one tick.
                if (now - cell.lastSyncSentNanos() >= retryAfter) {
                    scheduleReplicaRepair(cell.id());
                }
                continue;
            }
            if (!cell.isDirty() || cell.mailboxDepth() != 0) {
                // A state-only tick would erase a flushed mailbox. While messages are pending,
                // leave the last full snapshot untouched; once the mailbox drains, ship the new
                // state with an empty mailbox. Checked before dispatch so a backlogged actor
                // does not schedule a task that immediately does nothing every tick.
                continue;
            }
            if (!cell.beginSync()) {
                continue;
            }
            replicationDispatches.incrementAndGet();
            actorExecutor.execute(() -> {
                try {
                    sendSync(cell, true);
                } finally {
                    cell.endSync();
                }
            });
        }
        if (!repairQueue.isEmpty()) {
            // Initial snapshots were queued above; let the paced pump copy them.
            pumpReplicaRepairs();
        }
    }

    private void sendSync(ActorCell cell, boolean includeMailbox) {
        sendSync(cell, includeMailbox, cell.nextSnapshotId());
    }

    private void sendSync(ActorCell cell, boolean includeMailbox, long snapshotId) {
        String replica = cell.replicaNode();
        if (replica == null) {
            return;
        }
        Placement placement = directory.get(cell.id()).orElse(null);
        long epoch = placement == null ? cell.epoch() : placement.epoch();
        long version;
        long mailboxVersion;
        byte[] state;
        List<Message> mailbox;
        if (includeMailbox) {
            ActorCell.Snapshot snapshot = cell.snapshot();
            version = snapshot.version();
            mailboxVersion = snapshot.mailboxVersion();
            state = snapshot.state();
            mailbox = snapshot.mailbox();
        } else {
            // State-only: do not copy the mailbox on the hot replication path.
            ActorCell.StateView view = cell.stateView();
            version = view.version();
            mailboxVersion = cell.mailboxVersion();
            state = view.state();
            mailbox = List.of();
        }
        long estimate = stateSyncSize(cell.id().value(), selfId, cell.type(), state, mailbox);
        if (estimate > org.openmesh.vm.transport.Codec.MAX_BYTES) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] replica snapshot for " + cell.id()
                            + " exceeds the wire frame limit (" + estimate
                            + "); keeping the mailbox unsynced");
            cell.abortFullSnapshot(snapshotId);
            return;
        }
        cell.markSyncSent(version, mailboxVersion, includeMailbox, snapshotId);
        send(replica, new WireMessage.StateSync(cell.id(), selfId, epoch,
                cell.durable(), cell.type(), (int) cell.stateCapacity(), version, includeMailbox,
                mailboxVersion, state, mailbox, snapshotId));
    }

    private void gcTombstones() {
        directory.gcTombstones(directoryTombstoneTtl.toNanos());
    }

    private void heartbeatTick() {
        broadcast(new WireMessage.Heartbeat(selfId, incarnation));
        if (debugDue(lastHeartbeatSentLogNanos)) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] heartbeat sent to " + peerIds);
        }
        long now = System.nanoTime();
        long timeout = failureTimeout.toNanos();
        for (String peer : peerIds) {
            Long seen = lastSeen.get(peer);
            if (seen != null && alive.contains(peer) && now - seen > timeout) {
                markDead(peer);
            }
        }
        // Periodic directory anti-entropy. A placement written while a peer's queue was full
        // is dropped and never retried, and a reconnect does not exchange the directory, so a
        // stale entry could otherwise persist forever without new actor traffic.
        long syncInterval = directorySyncInterval.toNanos();
        long directoryVersion = directory.version();
        for (String peer : peerIds) {
            if (!alive.contains(peer)) {
                continue;
            }
            Long last = lastDirectorySync.get(peer);
            if (last != null && now - last < syncInterval) {
                continue;
            }
            Long synced = lastDirectoryVersions.get(peer);
            if (synced == null || synced < directoryVersion) {
                sendDirectoryTo(peer);
            }
        }
        checkReplicationLag(now);
    }

    private void checkReplicationLag(long now) {
        int lagging = 0;
        int unsynced = 0;
        ActorId first = null;
        for (ActorCell cell : cells.values()) {
            if (cell.replicaNode() != null && cell.lastAckedVersion() < cell.version()) {
                lagging++;
                if (first == null) {
                    first = cell.id();
                }
            }
            if (cell.hasUnsyncedMailbox()) {
                unsynced++;
            }
        }
        if ((lagging == 0 && unsynced == 0)
                || now - lastLagWarningNanos < LAG_WARNING_INTERVAL_NANOS) {
            return;
        }
        lastLagWarningNanos = now;
        LOG.log(System.Logger.Level.WARNING,
                "[" + selfId + "] replication lag: actors=" + lagging
                        + " unsyncedMailboxes=" + unsynced
                        + (first == null ? "" : " first=" + first)
                        + "; state after the last ack is at risk on failover");
    }

    private void onMessage(Transport.Envelope envelope) {
        if (closed) {
            return;
        }
        String from = envelope.from();
        WireMessage message = envelope.message();
        if (LOG.isLoggable(System.Logger.Level.DEBUG)) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] received " + message.getClass().getSimpleName()
                            + " from " + from);
        }
        // Liveness and placement updates stay on the reader thread: they are cheap and must
        // never queue behind an actor that is busy. Everything else is serialized per peer on
        // the actor executor, so a handler waiting on an actor lock cannot block heartbeats.
        if (message instanceof WireMessage.Heartbeat heartbeat) {
            if (!isMember(heartbeat.nodeId()) || !heartbeat.nodeId().equals(from)) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] rejecting heartbeat from " + from
                                + " claiming " + TcpTransport.displayId(heartbeat.nodeId()));
                return;
            }
            onHeartbeat(heartbeat);
            return;
        }
        if (message instanceof WireMessage.Placement placement) {
            try {
                onPlacement(placement);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR,
                        "[" + selfId + "] failed to handle " + message.getClass().getSimpleName() + ": " + e, e);
            }
            return;
        }
        if (message instanceof WireMessage.Leave leave) {
            onLeave(from, leave);
            return;
        }
        if (message instanceof WireMessage.Hello hello) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] unexpected HELLO after handshake from "
                            + TcpTransport.displayId(hello.nodeId()));
            return;
        }
        if (isStoreFrame(message)) {
            routeStoreFrame(from, message);
            return;
        }
        if (message instanceof WireMessage.Query
                || message instanceof WireMessage.Move
                || message instanceof WireMessage.Flush
                || message instanceof WireMessage.HealthRequest) {
            // Control requests may wait on an actor lock. Keep them on their own bounded
            // per-peer queue so they cannot block tells and cannot grow without limit. A
            // health probe belongs here too, so a busy mailbox cannot delay the answer.
            SerialExecutor controls = controlQueues.computeIfAbsent(from,
                    ignored -> new SerialExecutor(actorExecutor, maxInboundQueue,
                            maxInboundQueueBytes, "[" + selfId + "] control:" + from + " "));
            InboundOrder order = inboundOrder(from);
            Runnable task;
            if (message instanceof WireMessage.Flush flush) {
                // A flush is the state+mailbox barrier. It must observe every data frame this
                // peer sent before it, otherwise a tell can be overtaken by the flush that is
                // supposed to cover it. Wait for the data queue, not for the control queue, so
                // a busy actor's request still cannot block unrelated tells.
                long barrier = order.dataBarrier();
                task = () -> {
                    if (order.awaitData(barrier, callTimeout.toNanos())) {
                        handleMessage(from, message);
                    } else {
                        LOG.log(System.Logger.Level.WARNING,
                                "[" + selfId + "] flush from " + from + " for " + flush.actor()
                                        + " timed out waiting for earlier frames");
                        send(from, new WireMessage.FlushReply(flush.requestId(), false, 0,
                                "flush ordering timeout"));
                    }
                };
            } else {
                task = () -> handleMessage(from, message);
            }
            if (!controls.submit(task, inboundRetainedBytes(message))) {
                recordInboundDrop(from, message);
            }
            return;
        }
        SerialExecutor queue = inboundQueues.computeIfAbsent(from,
                ignored -> new SerialExecutor(actorExecutor, maxInboundQueue,
                            maxInboundQueueBytes, "[" + selfId + "] data:" + from + " "));
        InboundOrder order = inboundOrder(from);
        long sequence = order.receivedData();
        if (!queue.submit(() -> {
            try {
                handleMessage(from, message);
            } finally {
                order.completedData(sequence);
            }
        }, inboundRetainedBytes(message))) {
            order.completedData(sequence);
            recordInboundDrop(from, message);
        }
    }

    /**
     * True for the store plane's wire frames. Store frames are decoded and, when this node has a
     * store, routed to it; a node without a store ignores them for forward compatibility.
     */
    private static boolean isStoreFrame(WireMessage message) {
        return message instanceof WireMessage.StoreHello
                || message instanceof WireMessage.StoreOp
                || message instanceof WireMessage.StoreOpAck
                || message instanceof WireMessage.StoreRead
                || message instanceof WireMessage.StoreReadReply
                || message instanceof WireMessage.StoreReadBatch
                || message instanceof WireMessage.StoreReadBatchReply
                || message instanceof WireMessage.StoreShardDigest
                || message instanceof WireMessage.StoreKeyDigest
                || message instanceof WireMessage.StoreState
                || message instanceof WireMessage.StoreStateAck
                || message instanceof WireMessage.StoreRangeSync
                || message instanceof WireMessage.StoreRangeSyncAck;
    }

    /**
     * Reads and the handshake run on the per-peer control queue, so a read cannot be starved by a
     * delta backlog; writes, acks, digests and range sync run on the per-peer data queue.
     */
    private static boolean isStoreControlFrame(WireMessage message) {
        return message instanceof WireMessage.StoreHello
                || message instanceof WireMessage.StoreRead
                || message instanceof WireMessage.StoreReadBatch;
    }

    /** Routes a store frame to the store collaborator on the existing per-peer queues. */
    private void routeStoreFrame(String from, WireMessage message) {
        if (store == null) {
            // No store on this node: store frames are skipped, like any unknown type.
            return;
        }
        if (isStoreControlFrame(message)) {
            SerialExecutor controls = controlQueues.computeIfAbsent(from,
                    ignored -> new SerialExecutor(actorExecutor, maxInboundQueue,
                            maxInboundQueueBytes, "[" + selfId + "] control:" + from + " "));
            if (!controls.submit(() -> store.onMessage(from, message),
                    inboundRetainedBytes(message))) {
                recordInboundDrop(from, message);
            }
            return;
        }
        SerialExecutor queue = inboundQueues.computeIfAbsent(from,
                ignored -> new SerialExecutor(actorExecutor, maxInboundQueue,
                        maxInboundQueueBytes, "[" + selfId + "] data:" + from + " "));
        InboundOrder order = inboundOrder(from);
        long sequence = order.receivedData();
        if (!queue.submit(() -> {
            try {
                store.onMessage(from, message);
            } finally {
                order.completedData(sequence);
            }
        }, inboundRetainedBytes(message))) {
            order.completedData(sequence);
            recordInboundDrop(from, message);
        }
    }

    /**
     * Counts an inbound frame that was not admitted, and logs at most one warning per peer per
     * second. The queue-full decision runs on the peer's socket-reader thread, so an unthrottled
     * warning would write to stderr at wire rate once a single peer exceeds its queue bound.
     */
    private void recordInboundDrop(String peer, WireMessage message) {
        inboundDroppedFrames.incrementAndGet();
        java.util.concurrent.atomic.AtomicLong dropped =
                inboundDroppedByPeer.computeIfAbsent(peer,
                        ignored -> new java.util.concurrent.atomic.AtomicLong());
        dropped.incrementAndGet();
        java.util.concurrent.atomic.AtomicLong lastLog =
                inboundDropLogNanos.computeIfAbsent(peer,
                        ignored -> new java.util.concurrent.atomic.AtomicLong());
        long now = System.nanoTime();
        long previous = lastLog.get();
        if ((previous == 0 || now - previous >= 1_000_000_000L)
                && lastLog.compareAndSet(previous, now)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] inbound queue for " + peer + " is full; dropped "
                            + dropped.getAndSet(0) + " frame(s) since the last record, latest "
                            + message.getClass().getSimpleName());
        }
    }

    private InboundOrder inboundOrder(String peer) {
        return inboundOrders.computeIfAbsent(peer, ignored -> new InboundOrder());
    }

    /**
     * Orders inbound data frames per peer and lets a flush wait for the ones received before it.
     * The transport reader assigns the data sequence in wire order; the data queue completes it
     * in execution order.
     */
    private static final class InboundOrder {
        private long received;
        private long lastReceivedData;
        private long completedData;

        private synchronized long receivedData() {
            received++;
            lastReceivedData = received;
            return received;
        }

        private synchronized long dataBarrier() {
            return lastReceivedData;
        }

        private synchronized void completedData(long sequence) {
            if (sequence > completedData) {
                completedData = sequence;
                notifyAll();
            }
        }

        private synchronized boolean awaitData(long barrier, long timeoutNanos) {
            long deadline = System.nanoTime() + timeoutNanos;
            while (completedData < barrier) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    wait(Math.max(1, remaining / 1_000_000));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    private void handleMessage(String from, WireMessage message) {
        try {
            switch (message) {
                case WireMessage.Leave ignored -> {
                }
                case WireMessage.Tell tell -> onTell(from, tell);
                case WireMessage.TellAck ack -> onTellAck(from, ack);
                case WireMessage.StateSync sync -> onStateSync(from, sync);
                case WireMessage.StateAck ack -> onStateAck(from, ack);
                case WireMessage.Transfer transfer -> onTransfer(from, transfer);
                case WireMessage.TransferAck ack -> onTransferAck(from, ack);
                case WireMessage.MailboxPush push -> onMailboxPush(from, push);
                case WireMessage.MailboxPushAck ack -> onMailboxPushAck(from, ack);
                case WireMessage.Move move -> onMoveRequest(from, move);
                case WireMessage.MoveReply reply -> completeReply(reply.requestId(), from, reply);
                case WireMessage.Query query -> onQueryRequest(from, query);
                case WireMessage.QueryReply reply -> completeReply(reply.requestId(), from, reply);
                case WireMessage.Flush flush -> onFlushRequest(from, flush);
                case WireMessage.FlushReply reply -> completeReply(reply.requestId(), from, reply);
                case WireMessage.HealthRequest request -> onHealthRequest(from, request);
                case WireMessage.HealthReply reply -> completeReply(reply.requestId(), from, reply);
                case WireMessage.Heartbeat ignored -> {
                }
                case WireMessage.Placement ignored -> {
                }
                case WireMessage.Hello ignored -> {
                }
                case WireMessage.Ask ask -> onAskRequest(from, ask);
                case WireMessage.AskReply reply -> onAskReply(from, reply);
                case WireMessage.Delete delete -> onDeleteRequest(from, delete);
                case WireMessage.DeleteReply reply -> completeReply(reply.requestId(), from, reply);
                // Store frames are routed to the store collaborator in onMessage, before they can
                // reach this actor handler. Reaching here is a routing bug, not a normal path.
                case WireMessage.StoreHello ignored -> storeFallthrough(message);
                case WireMessage.StoreOp ignored -> storeFallthrough(message);
                case WireMessage.StoreOpAck ignored -> storeFallthrough(message);
                case WireMessage.StoreRead ignored -> storeFallthrough(message);
                case WireMessage.StoreReadReply ignored -> storeFallthrough(message);
                case WireMessage.StoreReadBatch ignored -> storeFallthrough(message);
                case WireMessage.StoreReadBatchReply ignored -> storeFallthrough(message);
                case WireMessage.StoreShardDigest ignored -> storeFallthrough(message);
                case WireMessage.StoreKeyDigest ignored -> storeFallthrough(message);
                case WireMessage.StoreState ignored -> storeFallthrough(message);
                case WireMessage.StoreStateAck ignored -> storeFallthrough(message);
                case WireMessage.StoreRangeSync ignored -> storeFallthrough(message);
                case WireMessage.StoreRangeSyncAck ignored -> storeFallthrough(message);
                case WireMessage.StoreOpId ignored -> {
                }
                case WireMessage.StoreKeyDigestEntry ignored -> {
                }
                case WireMessage.Unknown unknown -> LOG.log(System.Logger.Level.DEBUG,
                        "[" + selfId + "] ignoring unknown wire type " + unknown.type());
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "[" + selfId + "] failed to handle " + message.getClass().getSimpleName() + ": " + e, e);
        }
    }

    private boolean isMember(String nodeId) {
        return selfId.equals(nodeId) || peerIds.contains(nodeId);
    }

    /** Logs a store frame that reached the actor handler: a routing bug, since onMessage diverts it. */
    private void storeFallthrough(WireMessage message) {
        LOG.log(System.Logger.Level.ERROR,
                "[" + selfId + "] store frame " + message.getClass().getSimpleName()
                        + " reached the actor handler; dropping it");
    }

    private void onLeave(String from, WireMessage.Leave leave) {
        if (!leave.nodeId().equals(from)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting LEAVE from " + from
                            + " claiming " + TcpTransport.displayId(leave.nodeId()));
            return;
        }
        left.put(from, leave.incarnation());
        markDead(from);
        if (store != null) {
            store.onLeave(from);
        }
    }

    private void onReadProgress(String peer) {
        if (isMember(peer) && !dead.contains(peer)) {
            if (alive.add(peer)) {
                notifyListeners(listener -> listener.onPeerUp(peer));
            }
            lastSeen.put(peer, System.nanoTime());
        }
    }

    /**
     * A new session for a peer may have missed frames from the previous one (a transient socket
     * failure or a reconnect without a restart). Resync the directory so the peer converges even
     * though the directory version did not change.
     */
    private void onPeerConnected(String peer) {
        if (closed || !isMember(peer)) {
            return;
        }
        // The next heartbeat performs the resync (the one trigger per session): it also marks
        // the peer alive before replica assignment, which the connect thread cannot do yet.
        // Keep the periodic version/sync markers: the reconnect path is rate-limited, while the
        // periodic path still only sends when the directory actually changed.
        resyncPending.add(peer);
        if (store != null) {
            store.onPeerConnected(peer);
        }
    }

    private void onHeartbeat(WireMessage.Heartbeat heartbeat) {
        String peer = heartbeat.nodeId();
        if (store != null) {
            store.onHeartbeat(peer);
        }
        if (!dead.contains(peer) && restartPending.contains(peer)
                && claimRestartReconcile(peer)) {
            restartPending.remove(peer);
            reconcileRestart(peer);
        }
        if (dead.contains(peer)) {
            Long previous = lastIncarnation.get(peer);
            // Equal incarnation is a resuming live node (e.g. GC pause/partition); a higher
            // incarnation is a restart. A peer never contacted before has no previous value
            // and must still be admitted on first contact. A peer that sent LEAVE needs a
            // strictly newer incarnation than the one carried by that LEAVE, so a delayed
            // LEAVE from a stopped incarnation cannot exclude the restarted one.
            Long leftAt = left.get(peer);
            boolean rejoin;
            if (leftAt != null) {
                rejoin = heartbeat.incarnation() > leftAt;
            } else {
                rejoin = previous == null || heartbeat.incarnation() >= previous;
            }
            if (rejoin) {
                left.remove(peer);
                dead.remove(peer);
                alive.add(peer);
                lastSeen.put(peer, System.nanoTime());
                lastIncarnation.put(peer, heartbeat.incarnation());
                contacted.add(peer);
                resyncPending.remove(peer);
                restartPending.remove(peer);
                LOG.log(System.Logger.Level.INFO,
                        "[" + selfId + "] node " + peer + " rejoined with incarnation "
                                + heartbeat.incarnation());
                notifyListeners(listener -> listener.onPeerUp(peer));
                sendDirectoryTo(peer);
                scheduleMissingReplicas();
            }
            return;
        }
        boolean firstContact = contacted.add(peer);
        boolean resync = resyncPending.remove(peer);
        alive.add(peer);
        lastSeen.put(peer, System.nanoTime());
        Long previous = lastIncarnation.get(peer);
        boolean restarted = previous != null && heartbeat.incarnation() > previous;
        if (previous == null || restarted) {
            lastIncarnation.put(peer, heartbeat.incarnation());
        }
        if (restarted) {
            // A restart faster than the failure timeout keeps the peer in `alive`. Its memory
            // is gone, so the state we replicate to it and the actors it owned must be
            // reconciled even though it never looked dead. Rate-limit it: a member can bump the
            // incarnation on every heartbeat, and each reconciliation is an O(cells) full
            // resnapshot.
            resyncPending.remove(peer);
            if (claimRestartReconcile(peer)) {
                LOG.log(System.Logger.Level.INFO,
                        "[" + selfId + "] node " + peer + " restarted with incarnation "
                                + heartbeat.incarnation());
                reconcileRestart(peer);
            } else {
                // Keep the most recent bump pending: the next heartbeat after the rate window
                // reconciles, so a genuine second restart is delayed, never ignored.
                restartPending.add(peer);
            }
            return;
        }
        if (firstContact || resync) {
            scheduleMissingReplicas();
            if (firstContact || claimDirectoryResync(peer)) {
                resyncPending.remove(peer);
                sendDirectoryTo(peer);
            } else {
                // Keep it pending; the next heartbeat retries once the rate window passes.
                resyncPending.add(peer);
            }
        }
        if (debugDue(lastHeartbeatReceivedLogNanos)) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] heartbeat from " + peer);
        }
    }

    /**
     * At most one event-driven directory snapshot per peer per second. A connect storm or a
     * forged session must not turn every ~100-byte handshake into an O(directory) transfer;
     * a skipped resync stays pending and retries on the next heartbeat.
     */
    private boolean claimDirectoryResync(String peer) {
        return claimOnce(lastEventResyncNanos, peer, 1_000_000_000L);
    }

    /** At most one restart reconciliation per peer per second. */
    private boolean claimRestartReconcile(String peer) {
        return claimOnce(lastRestartReconcileNanos, peer, 1_000_000_000L);
    }

    private static boolean claimOnce(Map<String, Long> last, String peer, long intervalNanos) {
        long now = System.nanoTime();
        boolean[] claimed = {false};
        last.compute(peer, (ignored, previous) -> {
            if (previous == null || now - previous >= intervalNanos) {
                claimed[0] = true;
                return now;
            }
            return previous;
        });
        return claimed[0];
    }

    /** Sends the current placements to a newly contacted peer so it can bootstrap its directory. */
    private void sendDirectoryTo(String peer) {
        if (!directorySyncing.add(peer)) {
            return;
        }
        directorySnapshots.incrementAndGet();
        long version = directory.version();
        long generation = directorySyncGeneration.merge(peer, 1L, Long::sum);
        lastDirectorySync.put(peer, System.nanoTime());
        sendDirectoryChunk(peer, directory.snapshot(), 0, version, generation);
    }

    private void sendDirectoryChunk(String peer, List<Placement> placements, int index,
                                    long syncedVersion, long generation) {
        if (!currentDirectoryGeneration(peer, generation)) {
            return;
        }
        if (closed || dead.contains(peer)) {
            directorySyncing.remove(peer);
            return;
        }
        if (index >= placements.size()) {
            lastDirectoryVersions.put(peer, syncedVersion);
            directorySyncing.remove(peer);
            return;
        }
        if (transport.outboundQueueDepth() > 2_048) {
            scheduleDirectoryChunk(peer, placements, index, syncedVersion, generation);
            return;
        }
        int end = Math.min(index + 512, placements.size());
        for (int i = index; i < end; i++) {
            if (!send(peer, placementMessage(placements.get(i)))) {
                // Do not mark the snapshot complete: the next interval must retry.
                directorySyncing.remove(peer);
                return;
            }
        }
        if (end < placements.size()) {
            scheduleDirectoryChunk(peer, placements, end, syncedVersion, generation);
        } else {
            lastDirectoryVersions.put(peer, syncedVersion);
            directorySyncing.remove(peer);
        }
    }

    /** True when no newer snapshot has superseded this stream for the peer. */
    private boolean currentDirectoryGeneration(String peer, long generation) {
        Long current = directorySyncGeneration.get(peer);
        if (current == null || current != generation) {
            if (current == null) {
                directorySyncing.remove(peer);
            }
            return false;
        }
        return true;
    }

    private void scheduleDirectoryChunk(String peer, List<Placement> placements, int index,
                                        long syncedVersion, long generation) {
        try {
            timer.schedule(() -> sendDirectoryChunk(peer, placements, index, syncedVersion,
                    generation), 25, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            directorySyncing.remove(peer);
        }
    }

    private void onPlacement(WireMessage.Placement message) {
        Placement placement = toPlacement(message);
        if (!validType(placement.type()) || !validEpoch(placement.epoch())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting placement for " + placement.actor()
                            + ": invalid type or epoch metadata");
            return;
        }
        if (!isMember(placement.nodeId())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting placement for " + placement.actor()
                            + " to unknown node " + TcpTransport.displayId(placement.nodeId()));
            return;
        }
        if (directory.get(placement.actor()).isEmpty()
                && directory.size() >= maxDirectoryEntries) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] dropping placement for " + placement.actor()
                            + ": directory limit reached");
            return;
        }
        if (!epochWithinStep(placement.actor(), placement.epoch())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting placement for " + placement.actor()
                            + ": epoch " + placement.epoch() + " jumps too far from "
                            + directory.get(placement.actor()).map(Placement::epoch).orElse(0L));
            return;
        }
        directory.apply(placement);
        Placement effective = directory.get(placement.actor()).orElse(null);
        if (effective == null) {
            return;
        }
        notifyListeners(listener -> listener.onPlacement(placement.actor(), effective));
        if (effective.deleted()) {
            replicas.remove(placement.actor());
            ActorCell staleCell = cells.get(placement.actor());
            if (staleCell != null && staleCell.epoch() < effective.epoch()) {
                try {
                    staleCell.freeze(callTimeout);
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] cannot stop stale actor " + placement.actor()
                                    + " for a tombstone: " + e.getMessage());
                    return;
                }
                if (cells.remove(placement.actor(), staleCell)) {
                    staleCell.dispose();
                    notifyListeners(listener -> listener.onActorRemoved(placement.actor()));
                }
            }
            return;
        }
        ReplicaData replica = replicas.get(placement.actor());
        if (replica == null) {
            return;
        }
        boolean stale = effective.nodeId().equals(selfId)
                || !replica.ownerNode().equals(effective.nodeId());
        if (stale) {
            replicas.remove(placement.actor(), replica);
            LOG.log(System.Logger.Level.INFO,
                    "[" + selfId + "] dropped stale replica for " + placement.actor() + " (was held for "
                            + replica.ownerNode() + ", owner is now " + effective.nodeId() + ")");
        }
    }

    private void onDeleteRequest(String from, WireMessage.Delete delete) {
        Placement placement = directory.get(delete.actor()).orElse(null);
        if (placement != null && !placement.deleted() && !placement.nodeId().equals(selfId)) {
            // Stale route during a move/promotion: the requester re-resolves and retries.
            send(from, new WireMessage.DeleteReply(delete.requestId(), false, "moved"));
            return;
        }
        boolean removed = false;
        if (placement != null && !placement.deleted() && placement.nodeId().equals(selfId)) {
            try {
                removed = deleteLocal(delete.actor(), placement, callTimeout);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] delete of " + delete.actor() + " failed: " + e);
                send(from, new WireMessage.DeleteReply(delete.requestId(), false, "failed"));
                return;
            }
        }
        send(from, new WireMessage.DeleteReply(delete.requestId(), removed, ""));
    }

    private void onTellAck(String from, WireMessage.TellAck ack) {
        TellKey key = tellKey(ack.actor(), ack.messageId());
        PendingTell pending = pendingTells.get(key);
        if (pending == null || !pending.targetNode().equals(from)) {
            // Only the peer the tell is currently addressed to can acknowledge it; otherwise a
            // member could cancel a retry for a tell it never received.
            return;
        }
        if (pendingTells.remove(key, pending)) {
            pendingTellBytes.addAndGet(-pending.message.retainedBytes());
        }
    }

    private void onTell(String from, WireMessage.Tell tell) {
        ActorCell cell = cells.get(tell.actor());
        if (cell == null) {
            return;
        }
        // Only acknowledge after the message is durably in the cell's mailbox. If the cell is
        // closed (moving away), the sender retries against the new placement.
        if (cell.offer(Message.adopt(tell.messageId(), from, tell.payload()))) {
            send(from, new WireMessage.TellAck(tell.actor(), tell.messageId()));
        }
    }

    private void onStateSync(String from, WireMessage.StateSync sync) {
        if (!validType(sync.type()) || !validEpoch(sync.epoch())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica sync for " + sync.actor()
                            + ": invalid type or epoch metadata");
            return;
        }
        if (!sync.ownerNode().equals(from)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica sync for " + sync.actor()
                            + " from " + from + " claiming owner " + TcpTransport.displayId(sync.ownerNode()));
            return;
        }
        if (sync.ownerNode().equals(selfId)) {
            return;
        }
        if (!SizeClasses.isClass(sync.stateCapacity())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica snapshot for " + sync.actor()
                            + ": capacity " + sync.stateCapacity() + " is not a size class");
            return;
        }
        ReplicaData held = replicas.get(sync.actor());
        Placement existing = directory.get(sync.actor()).orElse(null);
        if ((held != null && held.ownerNode().equals(sync.ownerNode())
                    && held.epoch() == sync.epoch()
                    && held.stateCapacity() != sync.stateCapacity())
                || (existing != null && !existing.deleted()
                    && existing.stateCapacity() != sync.stateCapacity())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica snapshot for " + sync.actor()
                            + ": capacity " + sync.stateCapacity() + " does not match "
                            + (held != null && held.ownerNode().equals(sync.ownerNode())
                                && held.epoch() == sync.epoch()
                                ? held.stateCapacity()
                                : existing == null ? -1 : existing.stateCapacity()));
            return;
        }
        if (sync.state().length > sync.stateCapacity() || sync.version() < 0) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica snapshot for " + sync.actor() + ": state "
                            + sync.state().length + " exceeds capacity "
                            + sync.stateCapacity() + " or invalid version "
                            + sync.version());
            return;
        }
        long mailboxBytes = 0;
        for (Message message : sync.mailbox()) {
            mailboxBytes += message.retainedBytes();
        }
        if (sync.mailbox().size() > maxMailboxSize || mailboxBytes > maxMailboxBytes) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica snapshot for " + sync.actor() + ": mailbox "
                            + sync.mailbox().size() + " messages / " + mailboxBytes
                            + " bytes exceeds limit " + maxMailboxSize + " / "
                            + maxMailboxBytes);
            return;
        }
        if (!replicas.containsKey(sync.actor()) && replicas.size() >= maxReplicas) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica for " + sync.actor() + ": replica limit reached ("
                            + maxReplicas + ")");
            return;
        }
        if (directory.get(sync.actor()).isEmpty()
                && directory.size() >= maxDirectoryEntries) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica for " + sync.actor()
                            + ": directory limit reached");
            return;
        }
        Placement candidate = new Placement(sync.actor(), sync.ownerNode(), sync.epoch(),
                sync.durable(), sync.type(), sync.stateCapacity(), false);
        if (!epochWithinStep(sync.actor(), sync.epoch())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting replica sync for " + sync.actor()
                            + ": epoch " + sync.epoch() + " jumps too far from "
                            + directory.get(sync.actor()).map(Placement::epoch).orElse(0L));
            return;
        }
        directory.apply(candidate);
        Placement effective = directory.get(sync.actor()).orElse(null);
        boolean ours = effective != null
                && effective.nodeId().equals(sync.ownerNode())
                && effective.epoch() == sync.epoch();
        boolean acknowledge = false;
        if (ours) {
            ReplicaData current = replicas.get(sync.actor());
            if (!sync.mailboxIncluded() && current != null
                    && sync.mailboxVersion() != current.mailboxVersion()) {
                // State advanced without the matching mailbox. Applying it would pair new
                // state with stale messages; keep the last consistent full snapshot.
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] ignoring state-only sync for " + sync.actor()
                                + ": mailbox version " + sync.mailboxVersion()
                                + " does not match replica " + current.mailboxVersion());
                return;
            }
            List<Message> mailbox = sync.mailboxIncluded()
                    ? sync.mailbox()
                    : (current == null ? List.of() : current.mailbox());
            long mailboxVersion = sync.mailboxIncluded()
                    ? sync.mailboxVersion()
                    : (current == null ? sync.mailboxVersion() : current.mailboxVersion());
            boolean ownerChanged = current != null
                    && (!current.ownerNode().equals(sync.ownerNode())
                        || current.epoch() != sync.epoch());
            boolean newerState = current == null || sync.version() > current.version();
            boolean newerMailbox = current != null
                    && sync.version() == current.version()
                    && sync.mailboxIncluded()
                    && sync.mailboxVersion() > current.mailboxVersion();
            if (ownerChanged || newerState || newerMailbox) {
                replicas.put(sync.actor(), new ReplicaData(sync.actor(), sync.ownerNode(),
                        sync.epoch(), sync.durable(), sync.type(), sync.stateCapacity(),
                        sync.version(), mailboxVersion, sync.state(), mailbox));
                acknowledge = true;
            } else if (current != null
                    && current.ownerNode().equals(sync.ownerNode())
                    && current.version() >= sync.version()) {
                // Already holding at least this version for the same owner.
                acknowledge = true;
            }
        } else if (effective != null) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] discarding sync for " + sync.actor() + " from " + TcpTransport.displayId(sync.ownerNode())
                            + " epoch " + sync.epoch() + "; current owner is "
                            + effective.nodeId() + " epoch " + effective.epoch());
        }
        if (acknowledge) {
            send(from, new WireMessage.StateAck(sync.actor(), sync.version(), sync.snapshotId()));
        } else {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] not acknowledging discarded sync for " + sync.actor()
                            + " from " + sync.ownerNode() + " epoch " + sync.epoch());
        }
    }

    private void onStateAck(String from, WireMessage.StateAck ack) {
        ActorCell cell = cells.get(ack.actor());
        if (cell == null) {
            return;
        }
        if (!from.equals(cell.replicaNode()) || ack.version() > cell.version()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] ignoring STATE_ACK for " + ack.actor() + " from "
                            + from + " version " + ack.version() + " (replica "
                            + cell.replicaNode() + ", local version " + cell.version() + ")");
            return;
        }
        cell.markAcked(ack.version());
        cell.ackFullSnapshot(ack.snapshotId());
        if (ack.snapshotId() != 0
                && ack.snapshotId() == cell.lastMailboxSnapshotId()
                && ack.version() >= cell.lastMailboxSnapshotVersion()) {
            cell.markMailboxSynced(cell.lastMailboxSnapshotMailboxVersion());
        }
        List<FlushWaiter> waiters = flushWaiters.get(ack.actor());
        if (waiters == null) {
            return;
        }
        synchronized (waiters) {
            var iterator = waiters.iterator();
            while (iterator.hasNext()) {
                FlushWaiter waiter = iterator.next();
                if (waiter.version <= ack.version()
                        && waiter.snapshotId == ack.snapshotId()) {
                    iterator.remove();
                    flushWaiterCount.decrementAndGet();
                    cancel(waiter.timeout);
                    completeFlush(waiter, ack.version());
                }
            }
            if (waiters.isEmpty()) {
                flushWaiters.remove(ack.actor());
            }
        }
    }

    private void onTransfer(String from, WireMessage.Transfer transfer) {
        if (!validType(transfer.type())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor()
                            + ": invalid type metadata");
            return;
        }
        Supplier<Actor> factory = actorTypes.get(transfer.type());
        if (factory == null) {
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] cannot install " + transfer.actor() + ": unknown type");
            return;
        }
        if (!SizeClasses.isClass(transfer.stateCapacity())) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor() + ": capacity "
                            + transfer.stateCapacity() + " is not a size class");
            return;
        }
        if (transfer.state().length > transfer.stateCapacity()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor() + ": state "
                            + transfer.state().length + " exceeds capacity "
                            + transfer.stateCapacity());
            return;
        }
        Placement knownOwner = directory.get(transfer.actor()).orElse(null);
        if (knownOwner == null || !knownOwner.nodeId().equals(from)
                || !validEpoch(knownOwner.epoch())
                || !validEpoch(transfer.epoch())
                || knownOwner.epoch() >= MAX_EPOCH
                || transfer.epoch() != knownOwner.epoch() + 1) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting unsolicited transfer of " + transfer.actor()
                            + " from " + from + " epoch " + transfer.epoch()
                            + " (owner " + (knownOwner == null ? "unknown"
                                    : knownOwner.nodeId() + "@" + knownOwner.epoch()) + ")");
            return;
        }
        if (knownOwner.stateCapacity() != transfer.stateCapacity()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor() + ": capacity "
                            + transfer.stateCapacity() + " does not match placement "
                            + knownOwner.stateCapacity());
            return;
        }
        long currentEpoch = knownOwner.epoch();
        ActorCell currentCell = cells.get(transfer.actor());
        if (currentCell != null) {
            currentEpoch = Math.max(currentEpoch, currentCell.epoch());
        }
        if (transfer.epoch() <= currentEpoch) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting stale transfer of " + transfer.actor()
                            + " epoch " + transfer.epoch() + " (current " + currentEpoch + ")");
            return;
        }
        if (transfer.version() < 0) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor()
                            + " with negative version " + transfer.version());
            return;
        }
        if (!cells.containsKey(transfer.actor())
                && (cells.size() >= maxDirectoryEntries
                    || directory.size() >= maxDirectoryEntries)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] rejecting transfer of " + transfer.actor()
                            + ": local actor/directory limit reached");
            return;
        }
        ActorCell cell = null;
        try {
            cell = newCell(transfer.actor(), transfer.type(), selfId, transfer.epoch(),
                    transfer.durable(), factory, transfer.stateCapacity());
            cell.restoreState(transfer.state());
            cell.restoreVersion(transfer.version());
        } catch (RuntimeException e) {
            if (cell != null) {
                cell.dispose();
            }
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] cannot install transferred actor " + transfer.actor() + ": " + e, e);
            return;
        }
        cell.freeze();
        boolean accepted = true;
        for (Message message : transfer.mailbox()) {
            accepted &= cell.offer(message);
        }
        if (!accepted) {
            cell.dispose();
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] refusing transfer of " + transfer.actor()
                            + ": target mailbox bound would drop messages");
            return;
        }
        ActorCell previous = cells.put(transfer.actor(), cell);
        if (previous != null) {
            previous.closeAndDrain();
            previous.dispose();
        }
        replicas.remove(transfer.actor());
        pushSources.put(transfer.actor(), new PushSource(from, transfer.epoch()));
        Placement placement = new Placement(transfer.actor(), selfId, transfer.epoch(),
                transfer.durable(), transfer.type(), transfer.stateCapacity(), false);
        directory.apply(placement);
        // The source announces the placement after the late mailbox is acknowledged.
        if (transfer.durable()) {
            String replica = chooseReplica(transfer.actor());
            cell.replicaNode(replica);
        }
        cell.unfreezeAndSchedule();
        if (cell.replicaNode() != null) {
            sendSync(cell, true);
        }
        send(from, new WireMessage.TransferAck(transfer.actor(), transfer.epoch()));
    }

    private void onTransferAck(String from, WireMessage.TransferAck ack) {
        MoveContext context = moves.get(ack.actor());
        if (context == null) {
            return;
        }
        if (!context.targetNode.equals(from) || context.newEpoch != ack.epoch()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] ignoring TRANSFER_ACK for " + ack.actor() + " from "
                            + from + " epoch " + ack.epoch() + " (target "
                            + context.targetNode + ", epoch " + context.newEpoch + ")");
            return;
        }
        // Keep the source cell frozen and alive until the target confirms the late mailbox.
        // If the target dies in between, failMove restores this cell instead of losing the
        // only copy. The context lock serializes this handoff with failMove: once the cell is
        // closing, a timeout must not try to restore it.
        synchronized (context) {
            if (moves.get(ack.actor()) != context) {
                return;
            }
            ActorCell.MailboxView view = context.cell.mailboxView();
            if (view.messages().isEmpty()) {
                List<Message> remaining = context.cell.closeAndDrain();
                if (remaining.isEmpty()) {
                    if (finishMove(context)) {
                        context.done.complete(null);
                    }
                    return;
                }
                queuePush(context, remaining, context.cell.mailboxVersion());
                return;
            }
            queuePush(context, view.messages(), view.version());
        }
    }

    private void queuePush(MoveContext context, List<Message> messages, long mailboxVersion) {
        long now = System.nanoTime();
        long pushId = ++context.nextPushId;
        PendingPush push = new PendingPush(context.cell.id(), context.targetNode,
                context.newEpoch, pushId, messages, context, context.deadlineNanos,
                now + retryInterval.toNanos(), 0, mailboxVersion);
        pendingPushes.put(context.cell.id(), push);
        sendPush(push);
    }

    /** Drops the source cell and announces the new owner after the late mailbox is handled. */
    private boolean finishMove(MoveContext context) {
        if (!moves.remove(context.cell.id(), context)) {
            // A failure or a newer move already owns the outcome; do not dispose the source.
            return false;
        }
        cancel(context.timeout);
        cells.remove(context.cell.id(), context.cell);
        Placement placement = new Placement(context.cell.id(), context.targetNode,
                context.newEpoch, context.cell.durable(), context.cell.type(),
                (int) context.cell.stateCapacity(), false);
        context.cell.dispose();
        directory.apply(placement);
        broadcast(placementMessage(placement));
        notifyListeners(listener -> listener.onPlacement(context.cell.id(), placement));
        return true;
    }

    private void sendPush(PendingPush push) {
        if (!send(push.targetNode, new WireMessage.MailboxPush(push.actor, push.epoch,
                push.pushId, push.messages))) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] cannot push " + push.messages.size() + " late messages for "
                            + push.actor + " to " + push.targetNode);
        }
    }

    private void onMailboxPush(String from, WireMessage.MailboxPush push) {
        ActorCell cell = cells.get(push.actor());
        PushSource source = pushSources.get(push.actor());
        if (cell == null || cell.epoch() != push.epoch()
                || source == null || !source.nodeId().equals(from)
                || source.epoch() != push.epoch()) {
            // Do not acknowledge: only the source of the transfer that installed this
            // epoch may finish the move with its late mailbox.
            return;
        }
        boolean accepted = true;
        for (Message message : push.mailbox()) {
            accepted &= cell.offer(message);
        }
        if (accepted) {
            send(from, new WireMessage.MailboxPushAck(push.actor(), push.epoch(),
                    push.pushId()));
        }
    }

    private void onMailboxPushAck(String from, WireMessage.MailboxPushAck ack) {
        PendingPush push = pendingPushes.get(ack.actor());
        if (push == null) {
            return;
        }
        if (!push.targetNode.equals(from) || push.epoch != ack.epoch()
                || push.pushId != ack.pushId()) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] ignoring MAILBOX_PUSH_ACK for " + ack.actor()
                            + " from " + from + " epoch " + ack.epoch()
                            + " push " + ack.pushId());
            return;
        }
        synchronized (push.context) {
            if (moves.get(ack.actor()) != push.context) {
                return;
            }
            // Remove only while holding the context lock: a concurrent failMove must either
            // see this push (and restore its messages) or see it already acknowledged. A retry
            // may have replaced the record with an identical batch, so match by pushId.
            PendingPush current = pendingPushes.get(ack.actor());
            if (current == null || current.context != push.context
                    || current.pushId != ack.pushId()) {
                return;
            }
            pendingPushes.remove(ack.actor(), current);
            ActorCell cell = push.context.cell;
            // Drop exactly the messages the target acknowledged; the mailbox stays open so
            // a later failure can still restore it. Keep the acknowledged batch on the
            // context: if a later push fails, the move is unwound and these messages must
            // survive on the source (they exist on a target that may be gone).
            push.context.delivered.addAll(current.messages);
            ActorCell.MailboxView remaining = cell.removeDelivered(current.messages);
            if (remaining.messages().isEmpty()) {
                List<Message> raced = cell.closeAndDrain();
                if (!raced.isEmpty()) {
                    queuePush(push.context, raced, cell.mailboxVersion());
                    return;
                }
                if (finishMove(push.context)) {
                    push.context.done.complete(null);
                }
            } else {
                queuePush(push.context, remaining.messages(), remaining.version());
            }
        }
    }

    private void onMoveRequest(String from, WireMessage.Move move) {
        ActorCell cell = cells.get(move.actor());
        if (cell == null) {
            send(from, new WireMessage.MoveReply(move.requestId(), false, "not owner"));
            return;
        }
        initiateMove(move.actor(), move.targetNode(), callTimeout)
                .whenComplete((ignored, failure) ->
                send(from, new WireMessage.MoveReply(move.requestId(), failure == null,
                        failure == null ? "" : String.valueOf(failure.getMessage()))));
    }

    private void onQueryRequest(String from, WireMessage.Query query) {
        ActorCell cell = cells.get(query.actor());
        if (cell == null) {
            send(from, new WireMessage.QueryReply(query.requestId(), false, query.actor(), "",
                    0L, 0, new byte[0], 0));
            return;
        }
        // Do not copy a large state only to have the control budget drop the reply. The reply
        // frame is a function of the state size, so check the bound first.
        if (!transport.hasControlCapacity(from, cell.stateCapacity() + 256)) {
            LOG.log(System.Logger.Level.DEBUG,
                    "[" + selfId + "] dropping query for " + query.actor()
                            + " from " + from + ": control queue is full");
            return;
        }
        ActorCell.StateView view = cell.stateView();
        queryStateCopies.incrementAndGet();
        send(from, new WireMessage.QueryReply(query.requestId(), true, query.actor(), selfId,
                cell.epoch(), view.version(), view.state(), view.mailboxSize()));
    }

    private void onFlushRequest(String from, WireMessage.Flush flush) {
        ActorCell cell = cells.get(flush.actor());
        if (cell == null) {
            send(from, new WireMessage.FlushReply(flush.requestId(), false, 0,
                    "not owner"));
            return;
        }
        long version = cell.version();
        if (!cell.durable()) {
            // A volatile actor is never replicated; the version is informational only.
            send(from, new WireMessage.FlushReply(flush.requestId(), true, version, ""));
            return;
        }
        if (cell.replicaNode() == null) {
            // Match the local contract: a durable actor without a replica cannot be flushed.
            // Reporting ok here would let a remote caller believe its state is protected.
            send(from, new WireMessage.FlushReply(flush.requestId(), false, 0,
                    "actor has no replica: " + flush.actor()));
            return;
        }
        if (flushIsDurable(cell, version)) {
            send(from, new WireMessage.FlushReply(flush.requestId(), true, version, ""));
            return;
        }
        try {
            // A null return means beginFlush already sent the success reply.
            beginFlush(cell, flush.actor(), version, from, flush.requestId(),
                    new CompletableFuture<>(), callTimeout);
        } catch (IllegalStateException cap) {
            send(from, new WireMessage.FlushReply(flush.requestId(), false, 0,
                    "too many pending flushes"));
        }
    }

    private static boolean flushIsDurable(ActorCell cell, long version) {
        return cell.replicaSynced() && cell.lastAckedVersion() >= version
                && !cell.hasUnsyncedMailbox();
    }

    /** Answers a health probe only when it names this node; otherwise returns a typed failure. */
    private void onHealthRequest(String from, WireMessage.HealthRequest request) {
        if (!request.nodeId().equals(selfId)) {
            send(from, new WireMessage.HealthReply(request.requestId(), false, selfId,
                    "not this node", null));
            return;
        }
        send(from, new WireMessage.HealthReply(request.requestId(), true, selfId, "",
                HealthWire.toWire(health())));
    }

    private void completeReply(long requestId, String from, WireMessage reply) {
        PendingReply pending = pendingReplies.get(requestId);
        if (pending == null) {
            return;
        }
        if (!pending.expectedNode.equals(from)) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] ignoring reply " + requestId + " from " + from
                            + " (expected " + pending.expectedNode + ")");
            return;
        }
        if (pendingReplies.remove(requestId, pending)) {
            pending.future.complete(reply);
        }
    }

    private void onPeerDisconnected(String peer) {
        // A closed socket is not a dead node. The heartbeat timeout decides that, so a
        // reconnect stays healthy instead of permanently removing a live peer.
        LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] connection to " + peer + " closed");
        if (store != null) {
            store.onPeerDisconnected(peer);
        }
        if (!dead.contains(peer) && !closed) {
            // Kick the outbound queue so it reconnects now instead of at the next tick.
            send(peer, new WireMessage.Heartbeat(selfId, incarnation));
        }
    }

    private void markDead(String peer) {
        if (closed || peer == null || peer.equals(selfId) || !dead.add(peer)) {
            return;
        }
        alive.remove(peer);
        contacted.remove(peer);
        LOG.log(System.Logger.Level.INFO, "[" + selfId + "] node " + peer + " is dead");
        notifyListeners(listener -> listener.onPeerDown(peer));
        // Promotion, cleanup, and replica repair take actor locks and can be large; never run
        // them on the heartbeat/tell-retry timer thread.
        try {
            actorExecutor.execute(() -> {
                // One repair step must never stop the others: losing a target and losing a
                // replica owner are both handled from here, and a promotion is far more
                // important than a failed cleanup.
                repairAfterLoss(peer, "fail moves", () -> failMovesTo(peer));
                repairAfterLoss(peer, "promote replicas", () -> promoteReplicas(peer));
                repairAfterLoss(peer, "remove placements",
                        () -> removePlacementsWithoutReplica(peer));
                repairAfterLoss(peer, "replica death", () -> handleReplicaDeath(peer));
            });
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] repair skipped during shutdown");
        }
    }

    private void repairAfterLoss(String peer, String step, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] repair step '" + step + "' after losing " + peer
                            + " failed: " + e, e);
        }
    }

    private void scheduleMissingReplicas() {
        try {
            actorExecutor.execute(this::assignMissingReplicas);
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] replica assignment skipped during shutdown");
        }
    }

    /**
     * Repairs the cluster view after a live peer restarted (new incarnation, no death observed).
     *
     * <p>The peer lost its directory and every replica it held. Our replicas of its actors are
     * the only copy left, so promote them; our own durable actors must send it a fresh full
     * snapshot; and the restarted node needs the current directory.</p>
     */
    private void reconcileRestart(String peer) {
        try {
            actorExecutor.execute(() -> {
                try {
                    promoteReplicas(peer);
                    removePlacementsWithoutReplica(peer);
                    resendReplicaSnapshots(peer);
                    assignMissingReplicas();
                    // A sync for the previous session may never have finished; start again.
                    directorySyncing.remove(peer);
                    sendDirectoryTo(peer);
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + selfId + "] reconciliation after " + peer + " restarted failed: " + e, e);
                }
            });
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] restart reconciliation skipped during shutdown");
        }
    }

    /** A restarted peer lost every replica it held; send each one a fresh full snapshot. */
    private void resendReplicaSnapshots(String peer) {
        for (ActorCell cell : cells.values()) {
            if (peer.equals(cell.replicaNode())) {
                cell.replicaRestarted();
                LOG.log(System.Logger.Level.INFO,
                        "[" + selfId + "] resending replica snapshot for " + cell.id()
                                + " to restarted node " + peer);
                scheduleReplicaRepair(cell.id());
            }
        }
        pumpReplicaRepairs();
    }

    /** Queues a full replica snapshot for an actor; the pump paces the copies. */
    private void scheduleReplicaRepair(ActorId actor) {
        if (repairQueued.add(actor)) {
            repairQueuedAt.put(actor, System.nanoTime());
            repairQueue.add(actor);
        }
    }

    /**
     * Sends queued replica snapshots in small batches and defers while the outbound queue is
     * under pressure. Each copy is dispatched to the actor executor so the single replication
     * timer never blocks on a full mailbox, and a batch is capped by both a frame count and an
     * estimated byte budget.
     */
    private void pumpReplicaRepairs() {
        if (closed || !repairPumping.compareAndSet(false, true)) {
            if (!closed) {
                scheduleRepairPump();
            }
            return;
        }
        try {
            if (transport.outboundQueueDepth() > REPAIR_QUEUE_PRESSURE
                    || transport.outboundQueuedBytes() > REPAIR_QUEUE_PRESSURE_BYTES) {
                scheduleRepairPump();
                return;
            }
            int sent = 0;
            long batchBytes = 0;
            ActorId actor;
            while (sent < MAX_REPAIRS_PER_BATCH && (actor = repairQueue.poll()) != null) {
                repairQueued.remove(actor);
                repairQueuedAt.remove(actor);
                ActorCell cell = cells.get(actor);
                if (cell == null || !cell.durable() || cell.replicaNode() == null) {
                    continue;
                }
                // One copy per cell at a time: a slow handler holds the snapshot lock, and
                // without this guard every retry interval would queue another full copy.
                long estimate = cell.estimatedSnapshotBytes();
                if (sent > 0 && batchBytes + estimate > REPAIR_BATCH_BYTES) {
                    scheduleReplicaRepair(actor);
                    break;
                }
                if (!cell.beginSync()) {
                    continue;
                }
                batchBytes += estimate;
                try {
                    actorExecutor.execute(() -> {
                        try {
                            sendSync(cell, true);
                        } finally {
                            cell.endSync();
                        }
                    });
                } catch (RejectedExecutionException e) {
                    cell.endSync();
                    LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] replica repair skipped during shutdown");
                    break;
                }
                sent++;
            }
            if (!repairQueue.isEmpty()) {
                scheduleRepairPump();
            }
        } finally {
            repairPumping.set(false);
        }
    }

    private void scheduleRepairPump() {
        try {
            replicationTimer.schedule(this::pumpReplicaRepairs, REPAIR_PUMP_DELAY_MS,
                    TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] replica repair pump skipped during shutdown");
        }
    }

    private void assignMissingReplicas() {
        for (ActorCell cell : cells.values()) {
            if (!cell.durable() || cell.replicaNode() != null || closed) {
                continue;
            }
            String replica = chooseReplica(cell.id());
            if (replica == null) {
                continue;
            }
            cell.replicaNode(replica);
            LOG.log(System.Logger.Level.INFO,
                    "[" + selfId + "] assigned replica " + replica + " to " + cell.id());
            scheduleReplicaRepair(cell.id());
        }
        pumpReplicaRepairs();
    }

    private void failMovesTo(String peer) {
        for (MoveContext context : moves.values()) {
            if (context.targetNode.equals(peer)) {
                failMove(context, "move target " + peer + " died");
            }
        }
    }

    private void handleReplicaDeath(String deadNode) {
        for (ActorCell cell : cells.values()) {
            if (!deadNode.equals(cell.replicaNode())) {
                continue;
            }
            String replacement = chooseReplica(cell.id());
            cell.replicaNode(replacement);
            if (replacement != null) {
                LOG.log(System.Logger.Level.INFO,
                        "[" + selfId + "] actor " + cell.id() + " switched replica from " + deadNode
                                + " to " + replacement);
                scheduleReplicaRepair(cell.id());
            } else {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] actor " + cell.id() + " lost its replica " + deadNode
                                + " and has no replacement; it is no longer durable");
                failFlushWaiters(cell.id(),
                        "replica " + deadNode + " died and no replacement is available");
            }
        }
        // New replicas must converge without further actor traffic.
        pumpReplicaRepairs();
    }

    private void failFlushWaiters(ActorId actor, String reason) {
        List<FlushWaiter> waiters = flushWaiters.remove(actor);
        if (waiters == null) {
            return;
        }
        synchronized (waiters) {
            for (FlushWaiter waiter : waiters) {
                cancel(waiter.timeout);
                if (waiter.replyTo != null) {
                    send(waiter.replyTo,
                            new WireMessage.FlushReply(waiter.requestId, false, 0, reason));
                } else {
                    waiter.future.completeExceptionally(
                            new IllegalStateException(reason));
                }
            }
            flushWaiterCount.addAndGet(-waiters.size());
            waiters.clear();
        }
    }

    private void promoteReplicas(String deadNode) {
        for (ReplicaData data : List.copyOf(replicas.values())) {
            if (!data.ownerNode().equals(deadNode)) {
                continue;
            }
            Placement current = directory.get(data.actor()).orElse(null);
            if (current != null && !current.nodeId().equals(deadNode)
                    && alive.contains(current.nodeId()) && current.epoch() >= data.epoch()) {
                // The actor already moved on; this replica is stale even if its placement
                // message was missed.
                replicas.remove(data.actor());
                LOG.log(System.Logger.Level.INFO,
                        "[" + selfId + "] dropping stale replica for " + data.actor() + " (owner is "
                                + current.nodeId() + ")");
                continue;
            }
            if (data.state().length > data.stateCapacity()) {
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] cannot promote " + data.actor() + ": replica state "
                                + data.state().length + " exceeds capacity "
                                + data.stateCapacity());
                replicas.remove(data.actor());
                continue;
            }
            try {
                promoteOne(data);
            } catch (RuntimeException e) {
                // One bad replica must not abort the loop or the periodic task that called us.
                if (closed) {
                    LOG.log(System.Logger.Level.DEBUG,
                            "[" + selfId + "] promotion skipped during shutdown: " + e.getMessage());
                } else {
                    LOG.log(System.Logger.Level.ERROR,
                            "[" + selfId + "] promotion of " + data.actor() + " failed: " + e, e);
                }
                replicas.remove(data.actor());
            }
        }
    }

    private void promoteOne(ReplicaData data) {
        if (cells.containsKey(data.actor())) {
            replicas.remove(data.actor());
            return;
        }
        Placement current = directory.get(data.actor()).orElse(null);
        if (current != null && current.deleted() && current.epoch() >= data.epoch()) {
            replicas.remove(data.actor());
            return;
        }
        if (data.epoch() >= MAX_EPOCH) {
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] cannot promote " + data.actor() + ": replica epoch " + data.epoch()
                            + " is at the safe limit");
            replicas.remove(data.actor());
            return;
        }
        Supplier<Actor> factory = actorTypes.get(data.type());
        if (factory == null) {
            LOG.log(System.Logger.Level.ERROR,
                    "[" + selfId + "] cannot promote " + data.actor() + ": unknown type " + TcpTransport.displayId(data.type()));
            replicas.remove(data.actor());
            return;
        }
        ActorCell cell = newCell(data.actor(), data.type(), selfId, data.epoch() + 1,
                data.durable(), factory, data.stateCapacity());
        cell.restoreState(data.state());
        cell.restoreVersion(data.version());
        cell.freeze();
        for (Message message : data.mailbox()) {
            if (!cell.offer(message)) {
                cell.dispose();
                replicas.remove(data.actor());
                LOG.log(System.Logger.Level.WARNING,
                        "[" + selfId + "] cannot promote " + data.actor() + ": replica mailbox exceeds the bound");
                return;
            }
        }
        if (cells.putIfAbsent(data.actor(), cell) != null) {
            cell.dispose();
            replicas.remove(data.actor());
            return;
        }
        Placement placement = new Placement(data.actor(), selfId, data.epoch() + 1,
                data.durable(), data.type(), data.stateCapacity(), false);
        directory.apply(placement);
        broadcast(placementMessage(placement));
        notifyListeners(listener -> listener.onPromotion(data.actor(), placement.epoch()));
        notifyListeners(listener -> listener.onPlacement(data.actor(), placement));
        String replica = data.durable() ? chooseReplica(data.actor()) : null;
        cell.replicaNode(replica);
        cell.unfreezeAndSchedule();
        if (replica != null) {
            sendSync(cell, true);
        }
        replicas.remove(data.actor());
        LOG.log(System.Logger.Level.INFO,
                "[" + selfId + "] promoted " + data.actor() + " from " + data.ownerNode() + " at version "
                        + data.version());
    }

    private void removePlacementsWithoutReplica(String deadNode) {
        for (Placement placement : directory.snapshot()) {
            if (placement.deleted()) {
                // Tombstones outlive their owner; only gcTombstones removes them.
                continue;
            }
            if (placement.nodeId().equals(deadNode) && !replicas.containsKey(placement.actor())) {
                directory.removeIf(placement.actor(), deadNode, placement.epoch());
            }
        }
    }

    private String chooseReplica(ActorId actor) {
        String best = null;
        long bestScore = Long.MIN_VALUE;
        for (String peer : peerIds) {
            if (peer.equals(selfId) || dead.contains(peer) || !alive.contains(peer)) {
                continue;
            }
            long score = rendezvousScore(actor.value(), peer);
            if (score > bestScore) {
                bestScore = score;
                best = peer;
            }
        }
        return best;
    }

    private static long rendezvousScore(String actor, String node) {
        int hash = 31 * actor.hashCode() + node.hashCode();
        hash *= 0x9E3779B1;
        hash ^= hash >>> 16;
        return Integer.toUnsignedLong(hash);
    }

    private ActorCell newCell(ActorId id, String type, String ownerNode, long epoch,
                              boolean durable, Supplier<Actor> factory) {
        return newCell(id, type, ownerNode, epoch, durable, factory, allocate(stateCapacity));
    }

    private ActorCell newCell(ActorId id, String type, String ownerNode, long epoch,
                              boolean durable, Supplier<Actor> factory, int capacity) {
        return newCell(id, type, ownerNode, epoch, durable, factory, allocate(capacity));
    }

    private ActorCell newCell(ActorId id, String type, String ownerNode, long epoch,
                              boolean durable, Supplier<Actor> factory, OffHeapBlock block) {
        Actor behavior;
        try {
            behavior = factory.get();
            if (behavior == null) {
                throw new IllegalStateException("actor factory returned null for type " + type);
            }
        } catch (RuntimeException e) {
            // The block was allocated before the factory ran; never leak it.
            free(block);
            throw e;
        }
        // The allocator zeroes every block on allocation/reuse; do not zero it a second time.
        ActorState state = new ActorState(block);
        ActorContext context = new ActorContext(id, ownerNode, state, this::tell,
                this::sendEndpoint, store == null ? null : store.store());
        return new ActorCell(id, type, ownerNode, epoch, durable, behavior, state, context,
                maxMailboxSize, maxMailboxBytes, this::schedule, this::deliverReply,
                () -> free(block));
    }

    private OffHeapBlock allocate(int requestedCapacity) {
        int capacity = SizeClasses.capacityFor(requestedCapacity);
        return allocators.computeIfAbsent(capacity,
                size -> new OffHeapAllocator(size, Math.max(size, 64 * 1024))).allocate();
    }

    private void free(OffHeapBlock block) {
        OffHeapAllocator allocator = allocators.get(block.capacity());
        if (allocator == null) {
            throw new IllegalStateException(
                    "no allocator for block capacity " + block.capacity());
        }
        allocator.free(block);
    }

    private int allocatedBlocks() {
        int total = 0;
        for (OffHeapAllocator allocator : allocators.values()) {
            total += allocator.allocatedBlocks();
        }
        return total;
    }

    private int slabCount() {
        int total = 0;
        for (OffHeapAllocator allocator : allocators.values()) {
            total += allocator.slabCount();
        }
        return total;
    }

    private void closeAllocators() {
        for (OffHeapAllocator allocator : allocators.values()) {
            allocator.close();
        }
        allocators.clear();
    }

    private void schedule(ActorCell cell) {
        try {
            actorExecutor.execute(cell::process);
        } catch (RejectedExecutionException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] executor rejected actor " + cell.id() + "; its messages will not run");
        }
    }

    /** Sends one request and waits for its reply, cleaning the pending table in every case. */
    private WireMessage exchange(String nodeId, long requestId, WireMessage request,
                                 Duration timeout, String operation) {
        CompletableFuture<WireMessage> future = new CompletableFuture<>();
        pendingReplies.put(requestId, new PendingReply(future, nodeId));
        try {
            if (!send(nodeId, request)) {
                throw new IllegalStateException("cannot reach owner for " + operation);
            }
            return awaitReply(future, timeout, operation);
        } finally {
            pendingReplies.remove(requestId);
        }
    }

    private StateSnapshot localSnapshot(ActorId actor, Duration timeout) {
        ActorCell cell = cells.get(actor);
        if (cell == null) {
            throw new IllegalStateException("actor is not on this node: " + actor);
        }
        CompletableFuture<StateSnapshot> future = new CompletableFuture<>();
        actorExecutor.execute(() -> {
            try {
                ActorCell.StateView view = cell.stateView();
                future.complete(StateSnapshot.trusted(actor, selfId, cell.epoch(), view.version(),
                        view.state(), view.mailboxSize()));
            } catch (RuntimeException e) {
                future.completeExceptionally(e);
            }
        });
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("query timed out for " + actor, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("query interrupted for " + actor, e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("query failed for " + actor, e.getCause());
        }
    }

    /** Returns false when the node-wide flush-waiter cap is reached. */
    private boolean addFlushWaiter(ActorId actor, FlushWaiter waiter, Duration timeout) {
        if (flushWaiterCount.incrementAndGet() > maxFlushWaiters) {
            flushWaiterCount.decrementAndGet();
            return false;
        }
        List<FlushWaiter> waiters = flushWaiters.computeIfAbsent(actor,
                ignored -> new ArrayList<>());
        synchronized (waiters) {
            waiters.add(waiter);
        }
        waiter.timeout = timer.schedule(() -> {
            boolean removed;
            synchronized (waiters) {
                removed = waiters.remove(waiter);
                if (waiters.isEmpty()) {
                    flushWaiters.remove(actor);
                }
            }
            if (removed) {
                flushWaiterCount.decrementAndGet();
                if (waiter.replyTo != null) {
                    send(waiter.replyTo, new WireMessage.FlushReply(waiter.requestId, false, 0,
                            "replication timed out"));
                } else {
                    waiter.future.completeExceptionally(
                            new TimeoutException("replication timed out for " + actor));
                }
            }
        }, timeout.toMillis(), TimeUnit.MILLISECONDS);
        return true;
    }

    private void removeFlushWaiter(ActorId actor, FlushWaiter waiter) {
        List<FlushWaiter> waiters = flushWaiters.get(actor);
        if (waiters == null) {
            return;
        }
        boolean removed;
        synchronized (waiters) {
            removed = waiters.remove(waiter);
            if (waiters.isEmpty()) {
                flushWaiters.remove(actor);
            }
        }
        if (removed) {
            flushWaiterCount.decrementAndGet();
        }
        cancel(waiter.timeout);
    }

    private boolean send(String nodeId, WireMessage message) {
        try {
            return transport.send(nodeId, message);
        } catch (RuntimeException e) {
            System.Logger.Level level = message instanceof WireMessage.Heartbeat
                    ? System.Logger.Level.DEBUG : System.Logger.Level.WARNING;
            LOG.log(level, "[" + selfId + "] send of " + message.getClass().getSimpleName() + " to " + nodeId
                    + " failed: " + e.getMessage());
            return false;
        }
    }

    private void broadcast(WireMessage message) {
        for (String peer : peerIds) {
            if (!peer.equals(selfId) && !dead.contains(peer)) {
                send(peer, message);
            }
        }
    }

    private void sendBroadcast(WireMessage message) {
        for (String peer : peerIds) {
            if (!peer.equals(selfId)) {
                send(peer, message);
            }
        }
    }

    private static boolean validType(String type) {
        return type != null && !type.isBlank() && type.length() <= MAX_ACTOR_TYPE_LENGTH;
    }

    private static boolean validEpoch(long epoch) {
        return epoch > 0 && epoch <= MAX_EPOCH;
    }

    /**
     * True when an epoch is not an arbitrary jump above what this node already knows.
     *
     * <p>For an actor this node has never heard of there is no anchor, so the fresh bound is the
     * largest plausible number of moves. Without it, one frame at `MAX_EPOCH` would reserve an
     * uncreated id forever; legitimate actors are created at epoch 1 and move by one.</p>
     */
    private boolean epochWithinStep(ActorId actor, long epoch) {
        Placement existing = directory.get(actor).orElse(null);
        if (existing == null) {
            return epoch <= MAX_EPOCH_STEP;
        }
        return epoch <= existing.epoch() || epoch - existing.epoch() <= MAX_EPOCH_STEP;
    }

    private static Placement toPlacement(WireMessage.Placement placement) {
        return new Placement(placement.actor(), placement.nodeId(), placement.epoch(),
                placement.durable(), placement.type(), placement.stateCapacity(),
                placement.deleted());
    }

    private static WireMessage.Placement placementMessage(Placement placement) {
        return new WireMessage.Placement(placement.actor(), placement.nodeId(),
                placement.epoch(), placement.durable(), placement.type(),
                placement.stateCapacity(), placement.deleted());
    }

    private static TellKey tellKey(ActorId actor, long messageId) {
        return new TellKey(actor, messageId);
    }

    private void ensureStarted() {
        if (!started || closed) {
            throw new IllegalStateException("node is not running");
        }
    }

    private static WireMessage awaitReply(CompletableFuture<? extends WireMessage> future,
                                     Duration timeout, String operation) {
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException(operation + " timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(operation + " interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(operation + " failed", e.getCause());
        }
    }

    private static void awaitDone(CompletableFuture<Void> future, Duration timeout, String operation) {
        try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException(operation + " timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(operation + " interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(operation + " failed", e.getCause());
        }
    }

    private record PendingTell(ActorId actor, Message message, long deadline, long nextAttempt,
                               int attempts, String targetNode) {
    }

    private record TellKey(ActorId actor, long messageId) {
    }

    private record PendingReply(CompletableFuture<WireMessage> future, String expectedNode) {
    }

    private static final class PendingAsk {
        private final ActorId actor;
        private final byte[] payload;
        private final CompletableFuture<AskResult> future;
        private final long deadlineNanos;
        private volatile long nextAttemptNanos;
        private volatile int attempts;
        private volatile String ownerNode;
        private volatile long epoch;

        private PendingAsk(ActorId actor, byte[] payload, CompletableFuture<AskResult> future,
                           long deadlineNanos, long nextAttemptNanos, String ownerNode,
                           long epoch) {
            this.actor = actor;
            this.payload = payload;
            this.future = future;
            this.deadlineNanos = deadlineNanos;
            this.nextAttemptNanos = nextAttemptNanos;
            this.ownerNode = ownerNode;
            this.epoch = epoch;
        }
    }

    private record AskKey(String requester, long requestId) {
    }

    private record PendingRemoteAsk(ActorId actor, String ownerNode, long epoch) {
    }

    private record CachedAskReply(boolean ok, String ownerNode, long epoch, byte[] payload,
                                  String error, long expiresAtNanos) {

        private int retainedBytes() {
            return payload.length + error.length() + ownerNode.length();
        }
    }

    private record PushSource(String nodeId, long epoch) {
    }

    private static final class MoveContext {
        private final ActorCell cell;
        private final String targetNode;
        private final long newEpoch;
        private final long deadlineNanos;
        private volatile ActorCell.Snapshot snapshot;
        private volatile String failureReason;
        private final CompletableFuture<Void> done = new CompletableFuture<>();
        private volatile ScheduledFuture<?> timeout;
        /** Late messages already acknowledged by the target but not yet committed. */
        private final List<Message> delivered = new ArrayList<>();
        private long nextPushId;

        private MoveContext(ActorCell cell, String targetNode, long newEpoch,
                            java.time.Duration timeout) {
            this.cell = cell;
            this.targetNode = targetNode;
            this.newEpoch = newEpoch;
            this.deadlineNanos = System.nanoTime() + timeout.toNanos();
        }
    }

    private record PendingPush(ActorId actor, String targetNode, long epoch, long pushId,
                               List<Message> messages, MoveContext context, long deadline,
                               long nextAttempt, int attempts, long mailboxVersion) {
    }

    private static final class FlushWaiter {
        private final long version;
        private final String replyTo;
        private final long requestId;
        private final CompletableFuture<Long> future;
        private final long createdAt;
        private final long snapshotId;
        private volatile ScheduledFuture<?> timeout;

        private FlushWaiter(long version, String replyTo, long requestId,
                            CompletableFuture<Long> future, long createdAt, long snapshotId) {
            this.version = version;
            this.replyTo = replyTo;
            this.requestId = requestId;
            this.future = future;
            this.createdAt = createdAt;
            this.snapshotId = snapshotId;
        }
    }

    public static final class Builder {

        private final String nodeId;
        private final int port;
        private final Map<String, PeerAddress> peers = new java.util.LinkedHashMap<>();
        private final Map<String, Supplier<Actor>> actorTypes = new ConcurrentHashMap<>();
        private int stateCapacity = 1024;
        private int maxMailboxSize = 10_000;
        private int maxMailboxBytes = 8 * 1024 * 1024;
        private int maxInboundQueue = 4_096;
        private long maxInboundQueueBytes = 64L * 1024 * 1024;
        private int maxPendingTells = 10_000;
        private long maxPendingTellBytes = 64L * 1024 * 1024;
        private int maxFlushWaiters = 10_000;
        private int maxMoves = 10_000;
        private int maxReplicas = 10_000;
        private int maxDirectoryEntries = 100_000;
        private Duration heartbeatInterval = Duration.ofMillis(200);
        private Duration failureTimeout = Duration.ofMillis(1500);
        private Duration replicationInterval = Duration.ofMillis(50);
        private Duration retryInterval = Duration.ofMillis(200);
        private Duration callTimeout = Duration.ofSeconds(5);
        private Duration directorySyncInterval = Duration.ofSeconds(10);
        private Duration directoryTombstoneTtl = Duration.ofMinutes(10);
        private String bindHost = "127.0.0.1";
        private StoreOptions storeOptions;

        private Builder(String nodeId, int port) {
            if (!TcpTransport.validNodeId(nodeId)) {
                throw new IllegalArgumentException("nodeId must be 1-"
                        + TcpTransport.MAX_NODE_ID_LENGTH
                        + " characters without control characters");
            }
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("invalid port: " + port);
            }
            this.nodeId = nodeId;
            this.port = port;
        }

        /** Adds a statically known peer that this node will connect to. */
        public Builder peer(String id, String host, int port) {
            if (!TcpTransport.validNodeId(id)) {
                throw new IllegalArgumentException("peer id must be 1-"
                        + TcpTransport.MAX_NODE_ID_LENGTH
                        + " characters without control characters");
            }
            if (id.equals(nodeId)) {
                throw new IllegalArgumentException("a node cannot peer with itself: " + id);
            }
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("peer host must not be blank");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("invalid peer port: " + port);
            }
            if (peers.putIfAbsent(id, new PeerAddress(host, port)) != null) {
                throw new IllegalArgumentException("duplicate peer id: " + id);
            }
            return this;
        }

        /** Registers a behavior factory used by create and promotion. */
        public Builder actorType(String type, Supplier<Actor> factory) {
            if (!validType(type)) {
                throw new IllegalArgumentException("actor type must be 1-"
                        + MAX_ACTOR_TYPE_LENGTH + " characters");
            }
            if (factory == null) {
                throw new IllegalArgumentException("actor type factory must not be null");
            }
            actorTypes.put(type, factory);
            return this;
        }

        /** Default off-heap state class per actor; requests are rounded up to a class. */
        public Builder stateCapacity(int bytes) {
            this.stateCapacity = SizeClasses.capacityFor(bytes);
            return this;
        }

        /** Maximum queued messages per actor; further offers are rejected. */
        public Builder maxMailboxSize(int messages) {
            if (messages < 1) {
                throw new IllegalArgumentException("maxMailboxSize must be positive");
            }
            this.maxMailboxSize = messages;
            return this;
        }

        /** Maximum queued payload bytes per actor; further offers are rejected. */
        public Builder maxMailboxBytes(int bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("maxMailboxBytes must be positive");
            }
            if (bytes >= org.openmesh.vm.transport.Codec.MAX_BYTES - 65_536) {
                throw new IllegalArgumentException(
                        "maxMailboxBytes must leave room for the wire frame overhead");
            }
            this.maxMailboxBytes = bytes;
            return this;
        }

        /** Maximum decoded frames queued per peer. */
        public Builder maxInboundQueue(int frames) {
            if (frames < 1) {
                throw new IllegalArgumentException("maxInboundQueue must be positive");
            }
            this.maxInboundQueue = frames;
            return this;
        }

        /** Maximum decoded-frame bytes retained per inbound queue (default 64 MiB). */
        public Builder maxInboundQueueBytes(long bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("maxInboundQueueBytes must be positive");
            }
            this.maxInboundQueueBytes = bytes;
            return this;
        }

        /** Maximum unacknowledged cross-node tells retained for retry. */
        public Builder maxPendingTells(int tells) {
            if (tells < 0) {
                throw new IllegalArgumentException("maxPendingTells must not be negative");
            }
            this.maxPendingTells = tells;
            return this;
        }

        /** Maximum bytes retained across unacknowledged cross-node tells. */
        public Builder maxPendingTellBytes(long bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("maxPendingTellBytes must be positive");
            }
            this.maxPendingTellBytes = bytes;
            return this;
        }

        /** Maximum simultaneous flush waiters across all actors. */
        public Builder maxFlushWaiters(int waiters) {
            if (waiters < 1) {
                throw new IllegalArgumentException("maxFlushWaiters must be positive");
            }
            this.maxFlushWaiters = waiters;
            return this;
        }

        /** Maximum concurrent in-flight moves and their retained snapshots. */
        public Builder maxMoves(int moves) {
            if (moves < 1) {
                throw new IllegalArgumentException("maxMoves must be positive");
            }
            this.maxMoves = moves;
            return this;
        }

        /** Maximum replica snapshots retained from other nodes. */
        public Builder maxReplicas(int replicas) {
            if (replicas < 0) {
                throw new IllegalArgumentException("maxReplicas must not be negative");
            }
            this.maxReplicas = replicas;
            return this;
        }

        /** Maximum placement entries retained from the cluster. */
        public Builder maxDirectoryEntries(int entries) {
            if (entries < 0) {
                throw new IllegalArgumentException("maxDirectoryEntries must not be negative");
            }
            this.maxDirectoryEntries = entries;
            return this;
        }

        /** Interval between heartbeats (default 200 ms). */
        public Builder heartbeatInterval(Duration interval) {
            this.heartbeatInterval = requirePositive(interval, "heartbeatInterval");
            return this;
        }

        /** Silence after which a peer is declared dead; must exceed the heartbeat interval. */
        public Builder failureTimeout(Duration timeout) {
            this.failureTimeout = requirePositive(timeout, "failureTimeout");
            return this;
        }

        /** Interval of the replication tick (default 50 ms). */
        public Builder replicationInterval(Duration interval) {
            this.replicationInterval = requirePositive(interval, "replicationInterval");
            return this;
        }

        /** Interval between tell retries (default 200 ms). */
        public Builder retryInterval(Duration interval) {
            this.retryInterval = requirePositive(interval, "retryInterval");
            return this;
        }

        /** Deadline for queries, flushes, moves, and tell redelivery (default 5 s). */
        public Builder callTimeout(Duration timeout) {
            this.callTimeout = requirePositive(timeout, "callTimeout");
            return this;
        }

        /** Interval of periodic directory anti-entropy per live peer (default 10 s). */
        public Builder directorySyncInterval(Duration interval) {
            this.directorySyncInterval = requirePositive(interval, "directorySyncInterval");
            return this;
        }

        /** How long a deletion tombstone is retained (default 10 minutes). */
        public Builder directoryTombstoneTtl(Duration ttl) {
            this.directoryTombstoneTtl = requirePositive(ttl, "directoryTombstoneTtl");
            return this;
        }

        /** Listener address before start (default loopback; pass {@code 0.0.0.0} to widen). */
        public Builder bindAddress(String host) {
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("bindAddress must not be blank");
            }
            this.bindHost = host;
            return this;
        }

        /** Enables the cluster-wide CRDT store with the given configuration. */
        public Builder store(StoreOptions options) {
            this.storeOptions = Objects.requireNonNull(options, "storeOptions");
            return this;
        }

        private static Duration requirePositive(Duration value, String name) {
            if (value == null) {
                throw new IllegalArgumentException(name + " must not be null");
            }
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
            return value;
        }

        /** Validates the configuration and constructs the node; call {@link #start()}. */
        public OpenMeshNode build() {
            if (failureTimeout.compareTo(heartbeatInterval) <= 0) {
                throw new IllegalArgumentException(
                        "failureTimeout must be greater than heartbeatInterval");
            }
            if (maxMailboxBytes + (long) maxMailboxSize * 64
                    >= org.openmesh.vm.transport.Codec.MAX_BYTES) {
                throw new IllegalArgumentException(
                        "mailbox byte/count limits leave no room for the wire frame");
            }
            if (stateCapacity + (long) maxMailboxBytes + 8_192
                    >= org.openmesh.vm.transport.Codec.MAX_BYTES) {
                throw new IllegalArgumentException(
                        "state and mailbox budgets leave no room for the wire frame");
            }
            return new OpenMeshNode(this);
        }
    }

    private record PeerAddress(String host, int port) {
    }
}
