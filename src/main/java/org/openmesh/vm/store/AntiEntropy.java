package org.openmesh.vm.store;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.openmesh.vm.transport.WireMessage;

/**
 * Shard-scoped anti-entropy: compares two replicas' state by digest and repairs what differs.
 *
 * <p>The exchange is driven by the node that owns this collaborator (the <em>initiator</em>) and
 * runs once per {@code antiEntropyInterval} per live peer. Each exchange is one
 * {@code syncId}: the initiator sends a {@link WireMessage.StoreShardDigest} carrying a root hash
 * plus a per-shard state hash over the shards where <em>both</em> peers are replicas; the
 * responder echoes its own digest. Equal roots end the exchange with no further traffic (idle
 * silence). For a mismatching shard each side pages its key-level digest
 * ({@link WireMessage.StoreKeyDigest}, bounded by {@code maxBatchKeys} and terminated by a
 * {@code cursor == -1} page); on the terminator a side compares the peer's digest against its own
 * keys and pushes a full {@link WireMessage.StoreState} for every key the peer is missing or holds
 * differently, which the receiver merges and acks with {@link WireMessage.StoreStateAck}.</p>
 *
 * <p>Because each side both <em>sends</em> its key digest and <em>pushes</em> its full states for
 * keys the other side lacks, a single exchange converges both directions: a key present only on A
 * is pushed by A to B, a key present only on B is pushed by B to A, and a key both hold
 * differently is pushed both ways and merged idempotently. A delete is repaired as a tombstone
 * because the state hash covers the liveness stamp and the merge resolves it by HLC.</p>
 *
 * <p><strong>Threading.</strong> The message handlers ({@link #onShardDigest}, {@link #onKeyDigest},
 * {@link #onState}) run on the peer's inbound data-queue thread, which must never block on a full
 * keyspace scan. They therefore do the minimal bookkeeping inline (correlating the reply, buffering
 * a bounded key-digest page) and offload every O(keys) scan — the shard digest, the key-digest
 * pages, and the repair scan — to a dedicated {@link ExecutorService} the owning store provides and
 * shuts down. The scan is chunked and checks {@link #closed} so a close interrupts it, and it
 * retries only briefly against a full outbound queue.</p>
 *
 * <p><strong>Bounding.</strong> Pending work — the outstanding shard digests and the in-progress
 * key-digest accumulators — is bounded by one exchange per peer and the exchange timeout
 * ({@link #setExchangeTimeoutMillis}), which {@link #runRound} enforces each round so a lost reply
 * is retried within one interval rather than waiting for the hint sweep.</p>
 */
final class AntiEntropy {

    private static final System.Logger LOG = System.getLogger(AntiEntropy.class.getName());

    /** Default how long an exchange may stay pending before it is abandoned and retried. */
    static final long DEFAULT_EXCHANGE_TIMEOUT_MILLIS = 10_000L;

    /** How many times a paced send retries a full outbound queue before giving up. */
    private static final int SEND_RETRIES = 8;

    /** Upper bound on full states pushed per shard per exchange, so a divergent shard cannot
     * saturate the peer in one round; the next round continues where this one stopped. */
    private static final int MAX_REPAIR_KEYS_PER_SHARD = 4096;

    private final StoreOptions options;
    private final String selfId;
    private final Ring ring;
    private final StoreMembership membership;
    private final ShardReadiness readiness;
    private final KeyspaceBackend backend;
    private final NodeServices services;
    private final Consumer<byte[]> onData; // markReadyOnData semantics
    private final AckSink ackSink;         // records a peer's acknowledged shard frontier
    private final AtomicLong syncSeq;
    private final ExecutorService scanExecutor;

    /** Outstanding shard-digest exchanges this node initiated, keyed by sync id (for reply
     * correlation and timeout). */
    private final Map<Long, Exchange> exchanges = new ConcurrentHashMap<>();

    /** In-progress key-digest accumulation for a mismatching shard, keyed by (syncId, shard). */
    private final Map<SyncShard, KeyAcc> keyDigests = new ConcurrentHashMap<>();

    /** Full-state repairs pushed to peers. */
    private final AtomicLong repairs = new AtomicLong();
    /** Bytes of key digest this node has sent. */
    private final AtomicLong digestBytes = new AtomicLong();

    /** Exchange timeout, overridable for tests. */
    private volatile long exchangeTimeoutMillis = DEFAULT_EXCHANGE_TIMEOUT_MILLIS;

    private volatile boolean closed;

    AntiEntropy(StoreOptions options, String selfId, Ring ring, StoreMembership membership,
            ShardReadiness readiness, KeyspaceBackend backend, NodeServices services,
            Consumer<byte[]> onData, AckSink ackSink, AtomicLong syncSeq, ExecutorService scanExecutor) {
        this.options = Objects.requireNonNull(options, "options");
        this.selfId = Objects.requireNonNull(selfId, "selfId");
        this.ring = Objects.requireNonNull(ring, "ring");
        this.membership = Objects.requireNonNull(membership, "membership");
        this.readiness = Objects.requireNonNull(readiness, "readiness");
        this.backend = Objects.requireNonNull(backend, "backend");
        this.services = Objects.requireNonNull(services, "services");
        this.onData = Objects.requireNonNull(onData, "onData");
        this.ackSink = Objects.requireNonNull(ackSink, "ackSink");
        this.syncSeq = Objects.requireNonNull(syncSeq, "syncSeq");
        this.scanExecutor = Objects.requireNonNull(scanExecutor, "scanExecutor");
    }

    /**
     * Receives a peer's acknowledged version vector for a shard, so the owning store can gate
     * tombstone GC on every current replica having converged on the shard.
     */
    @FunctionalInterface
    interface AckSink {
        void ack(int shard, String peer, VersionVector frontier);
    }

    /** Initiates one exchange with every live peer. Called on the node's maintenance scheduler. */
    void runRound() {
        if (closed) {
            return;
        }
        // Enforce the exchange timeout from the round path, not the hint sweep, so a lost reply
        // cannot block a peer for minutes.
        expire();
        for (String peer : membership.liveStoreNodes()) {
            if (peer.equals(selfId)) {
                continue;
            }
            initiate(peer);
        }
    }

    /** Test/observability hook: initiates a single exchange with {@code peer}. The scan runs on the
     * scan executor, so an in-memory test observes convergence by awaiting it. */
    void runOnce(String peer) {
        if (closed) {
            return;
        }
        initiate(peer);
    }

    /** Handles a {@code StoreShardDigest}: correlate the reply inline, then offload the digest scan. */
    void onShardDigest(String from, WireMessage.StoreShardDigest digest) {
        System.err.println("[DEBUG] onShardDigest from " + from + " closed=" + closed
                + " syncId=" + digest.syncId());
        if (closed) {
            return;
        }
        long syncId = digest.syncId();
        boolean isReply = exchanges.remove(syncId) != null;
        submit(() -> {
            if (closed) {
                return;
            }
            ShardDigest mine = computeDigest(from);
            if (closed) {
                return;
            }
            if (!isReply) {
                // A new exchange initiated by the peer: echo our digest back.
                sendPaced(from, new WireMessage.StoreShardDigest(syncId, mine.root(), mine.shardHashes()));
            }
            if (mine.root() == digest.rootHash()) {
                // Equal roots: both sides hold identical state, so the peer has converged on every
                // shared shard. Record its acknowledged frontier for tombstone GC.
                Set<String> live = membership.liveStoreNodes();
                for (int shard = 0; shard < options.shardCount(); shard++) {
                    if (closed) {
                        return;
                    }
                    if (isShared(shard, from, live)) {
                        ackSink.ack(shard, from, mine.frontiers().getOrDefault(shard,
                                VersionVector.empty()));
                    }
                }
                return; // idle silence
            }
            long[] theirs = digest.shardHashes();
            Set<String> live = membership.liveStoreNodes();
            for (int shard = 0; shard < options.shardCount(); shard++) {
                if (closed) {
                    return;
                }
                if (shard < theirs.length && theirs[shard] != mine.shardHashes()[shard]
                        && isShared(shard, from, live)) {
                    sendKeyDigest(from, syncId, shard);
                }
            }
        });
    }

    /** Handles a {@code StoreKeyDigest}: buffer the bounded page inline, offload the repair scan. */
    void onKeyDigest(String from, WireMessage.StoreKeyDigest digest) {
        if (closed) {
            return;
        }
        SyncShard key = new SyncShard(digest.syncId(), digest.shard());
        if (digest.cursor() == -1) {
            // Terminator: the peer's key digest is complete (possibly empty — a peer with no keys
            // sends only the terminator). Repair against whatever was accumulated, off the queue.
            KeyAcc acc = keyDigests.remove(key);
            List<WireMessage.StoreKeyDigestEntry> remote = acc == null ? List.of() : acc.entries;
            submit(() -> {
                if (closed) {
                    return;
                }
                pushDiffs(from, digest.syncId(), digest.shard(), remote);
            });
            return;
        }
        keyDigests.compute(key, (ignored, existing) -> {
            KeyAcc acc = existing == null ? new KeyAcc(System.currentTimeMillis()) : existing;
            acc.entries.addAll(digest.entries());
            return acc;
        });
    }

    /** Merges a full-state repair, marks the shard ready on data, and acks the sender. */
    void onState(String from, WireMessage.StoreState state) {
        if (closed) {
            return;
        }
        try {
            backend.merge(state);
            onData.accept(state.key());
            services.send(from, new WireMessage.StoreStateAck(state.syncId(), state.key(),
                    state.versions()));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "[" + selfId + "] failed to merge anti-entropy repair from " + from + ": " + e);
        }
    }

    /** Handles a {@code StoreStateAck}: fold the peer's merged vector into its shard frontier. */
    void onStateAck(String from, WireMessage.StoreStateAck ack) {
        LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] anti-entropy repair of "
                + describe(ack.key()) + " acked by " + from + " (sync " + ack.syncId() + ")");
        // The peer merged a pushed state and acked with its merged version vector for that key.
        // Fold it into the peer's acknowledged shard frontier so tombstone GC can observe that the
        // peer has converged on the repaired key.
        try {
            ackSink.ack(ring.shard(ack.key()), from, VersionVector.decode(ack.versions()));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "[" + selfId + "] dropped store state ack from "
                    + from + ": " + e);
        }
    }

    /** Abandons exchanges and key-digest accumulators that have outlived the exchange timeout. */
    void expire() {
        long cutoff = System.currentTimeMillis() - exchangeTimeoutMillis;
        exchanges.entrySet().removeIf(entry -> entry.getValue().startedAtMillis < cutoff);
        keyDigests.entrySet().removeIf(entry -> entry.getValue().startedAtMillis < cutoff);
    }

    /** Drops every pending exchange. Idempotent; called from the store's close. */
    void close() {
        closed = true;
        exchanges.clear();
        keyDigests.clear();
    }

    /** Test hook: shortens the exchange timeout so a retry can be observed quickly. */
    void setExchangeTimeoutMillis(long millis) {
        this.exchangeTimeoutMillis = millis;
    }

    /** Number of full-state repairs pushed. */
    long repairs() {
        return repairs.get();
    }

    /** Bytes of key digest sent. */
    long digestBytes() {
        return digestBytes.get();
    }

    /** Age of the oldest pending repair/exchange in millis, or {@code 0} when nothing is pending. */
    long repairAgeMillis() {
        long oldest = Long.MAX_VALUE;
        for (Exchange exchange : exchanges.values()) {
            oldest = Math.min(oldest, exchange.startedAtMillis);
        }
        for (KeyAcc acc : keyDigests.values()) {
            oldest = Math.min(oldest, acc.startedAtMillis);
        }
        return oldest == Long.MAX_VALUE ? 0 : Math.max(0, System.currentTimeMillis() - oldest);
    }

    /** Test/observability hook: the number of in-flight exchanges plus key-digest accumulators. */
    int pendingCount() {
        return exchanges.size() + keyDigests.size();
    }

    // ---- Internals ----

    /** Submits a scan task to the scan executor, dropping it when the store is closed. */
    private void submit(Runnable task) {
        if (closed) {
            return;
        }
        try {
            scanExecutor.execute(task);
        } catch (RejectedExecutionException e) {
            // The store is closing and the executor is shut down: drop the scan.
        }
    }

    /** Computes this node's digest over the shards shared with {@code peer}. Interruptible on close. */
    private ShardDigest computeDigest(String peer) {
        Set<String> live = membership.liveStoreNodes();
        long[] shardHashes = new long[options.shardCount()];
        Map<Integer, VersionVector> frontiers = new HashMap<>();
        for (int shard = 0; shard < options.shardCount(); shard++) {
            if (closed) {
                // interrupted; caller re-checks closed
                return new ShardDigest(0L, shardHashes, Map.copyOf(frontiers));
            }
            if (isShared(shard, peer, live)) {
                shardHashes[shard] = shardHash(shard);
                frontiers.put(shard, backend.shardFrontier(shard));
            }
        }
        return new ShardDigest(StoreDigest.rootHash(shardHashes), shardHashes,
                Map.copyOf(frontiers));
    }

    /** Whether both this node and {@code peer} are replicas of {@code shard} over {@code live}. */
    private boolean isShared(int shard, String peer, Set<String> live) {
        List<String> replicas = ring.replicas(shard, live);
        return replicas.contains(selfId) && replicas.contains(peer);
    }

    /** The state hash of one shard, combined over its keys in unsigned key order. */
    private long shardHash(int shard) {
        List<byte[]> keys = backend.shardKeys(shard);
        List<WireMessage.StoreKeyDigestEntry> entries = new ArrayList<>(keys.size());
        for (byte[] key : keys) {
            if (closed) {
                return 0L; // interrupted
            }
            EntryState state = backend.snapshotFull(key);
            if (state == null) {
                continue; // removed concurrently with the scan
            }
            entries.add(new WireMessage.StoreKeyDigestEntry(key, StoreDigest.stateHash(state)));
        }
        return StoreDigest.shardHash(entries);
    }

    /** Starts an exchange with {@code peer} if none is already in flight with it. */
    private void initiate(String peer) {
        if (closed || !membership.liveStoreNodes().contains(peer)) {
            return;
        }
        for (Exchange exchange : exchanges.values()) {
            if (exchange.peer.equals(peer)) {
                return; // one exchange per peer in flight at a time
            }
        }
        long syncId = syncSeq.incrementAndGet();
        exchanges.put(syncId, new Exchange(peer, System.currentTimeMillis()));
        submit(() -> {
            if (closed) {
                exchanges.remove(syncId);
                return;
            }
            ShardDigest digest = computeDigest(peer);
            if (closed) {
                exchanges.remove(syncId);
                return;
            }
            if (!sendPaced(peer, new WireMessage.StoreShardDigest(syncId, digest.root(),
                    digest.shardHashes()))) {
                exchanges.remove(syncId);
            }
        });
    }

    /** Pages this node's key digest for {@code shard} to {@code peer}, terminated by cursor -1. */
    private void sendKeyDigest(String peer, long syncId, int shard) {
        List<byte[]> keys = backend.shardKeys(shard);
        int limit = options.maxBatchKeys();
        for (int offset = 0; offset < keys.size(); offset += limit) {
            if (closed) {
                return;
            }
            int end = Math.min(offset + limit, keys.size());
            List<WireMessage.StoreKeyDigestEntry> page = new ArrayList<>(end - offset);
            long pageBytes = 0;
            for (int i = offset; i < end; i++) {
                byte[] key = keys.get(i);
                EntryState state = backend.snapshotFull(key);
                if (state == null) {
                    continue;
                }
                page.add(new WireMessage.StoreKeyDigestEntry(key, StoreDigest.stateHash(state)));
                pageBytes += 4L + key.length + Long.BYTES;
            }
            if (!page.isEmpty()) {
                sendPaced(peer, new WireMessage.StoreKeyDigest(syncId, shard, offset, page));
                digestBytes.addAndGet(pageBytes);
            }
        }
        sendPaced(peer, new WireMessage.StoreKeyDigest(syncId, shard, -1, List.of()));
    }

    /**
     * Compares the peer's complete key digest for {@code shard} against this node's keys and pushes
     * a full state for every key the peer is missing or holds differently. The symmetric exchange
     * — the peer runs the same comparison against this node's digest — covers the reverse direction.
     */
    private void pushDiffs(String peer, long syncId, int shard, List<WireMessage.StoreKeyDigestEntry> remote) {
        Map<ByteKey, Long> remoteByKey = new HashMap<>(remote.size() * 2);
        for (WireMessage.StoreKeyDigestEntry entry : remote) {
            remoteByKey.put(new ByteKey(entry.key()), entry.stateHash());
        }
        List<byte[]> keys = backend.shardKeys(shard);
        int pushed = 0;
        for (byte[] key : keys) {
            if (closed) {
                return; // interrupted
            }
            EntryState own = backend.snapshotFull(key);
            if (own == null) {
                continue;
            }
            Long remoteHash = remoteByKey.get(new ByteKey(key));
            if (remoteHash != null && remoteHash.longValue() == StoreDigest.stateHash(own)) {
                continue;
            }
            if (!sendPaced(peer, own.toStoreState(syncId, key))) {
                break; // outbound pressure: stop and continue next round
            }
            pushed++;
            repairs.incrementAndGet();
            if (pushed >= MAX_REPAIR_KEYS_PER_SHARD) {
                break;
            }
        }
    }

    /** Sends one frame, retrying briefly against a full outbound queue. */
    private boolean sendPaced(String peer, WireMessage message) {
        for (int attempt = 0; attempt < SEND_RETRIES; attempt++) {
            if (services.send(peer, message)) {
                return true;
            }
            Thread.yield();
        }
        return false;
    }

    private static String describe(byte[] key) {
        int skip = key.length > 1 && key[0] >= 1 && key[0] <= 5 ? 1 : 0;
        int shown = Math.min(key.length - skip, 32);
        return "\"" + new String(key, skip, shown, java.nio.charset.StandardCharsets.UTF_8) + "\"";
    }

    private record ShardDigest(long root, long[] shardHashes, Map<Integer, VersionVector> frontiers) {
    }

    private record ShardState(long hash, VersionVector frontier) {
    }

    private record Exchange(String peer, long startedAtMillis) {
    }

    private record SyncShard(long syncId, int shard) {
    }

    private static final class KeyAcc {
        private final long startedAtMillis;
        private final List<WireMessage.StoreKeyDigestEntry> entries = new ArrayList<>();

        KeyAcc(long startedAtMillis) {
            this.startedAtMillis = startedAtMillis;
        }
    }
}
