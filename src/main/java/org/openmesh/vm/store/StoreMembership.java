package org.openmesh.vm.store;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Tracks which peers participate in the store and their lifecycle transitions.
 *
 * <p>Each node has a random, process-scoped {@code storeEpoch} that identifies its current life.
 * A configured peer becomes store-enabled only after it sends a matching
 * {@code STORE_HELLO} — one whose {@code replicaFactor} and {@code shardCount} equal this node's;
 * a mismatched peer is excluded from placement and store traffic. Liveness is fed in from the
 * node's own failure detector via {@link #tick} and {@link #onTimeout}.</p>
 *
 * <p>Three re-hello outcomes are distinguished. A peer that re-hellos with a <em>new</em> epoch
 * restarted, so its previous life's sequences are discarded. A peer that was declared dead and
 * re-hellos with the <em>same</em> epoch is fenced, so it must resync before serving. A short
 * disconnect that was never declared dead is neither. The fenced and restarted peers are drained
 * with {@link #takeFenced()} and {@link #takeRestarted()}, so a caller processes each transition
 * exactly once.</p>
 *
 * <p><strong>Thread safety.</strong> The runtime feeds membership from several executors
 * ({@code onPeerConnected}, {@code onPeerDisconnected}, {@code onHeartbeat}, {@code onLeave},
 * {@code onMessage}), so {@link #onHello}, {@link #onTimeout}, and {@link #tick} may run on
 * different threads. Every method that reads or mutates the membership state is
 * {@code synchronized} on the instance; readers build an immutable snapshot under the lock and
 * never call out while holding it. {@link #storeEpoch()} is the one exception: it reads a final
 * field and is safe without locking.</p>
 */
final class StoreMembership {

    private final String selfId;
    private final Set<String> configuredPeers;
    private final int shardCount;
    private final int replicaFactor;
    private final long storeEpoch;

    private final Set<String> enabled = new LinkedHashSet<>();
    private final Set<String> alive = new LinkedHashSet<>();
    private final Set<String> dead = new LinkedHashSet<>();
    private final Set<String> fenced = new LinkedHashSet<>();
    private final Set<String> restarted = new LinkedHashSet<>();
    private final Map<String, Long> lastEpoch = new HashMap<>();

    StoreMembership(String selfId, Set<String> configuredPeers, int shardCount, int replicaFactor) {
        this.selfId = Objects.requireNonNull(selfId, "selfId");
        this.configuredPeers = Set.copyOf(Objects.requireNonNull(configuredPeers, "configuredPeers"));
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive: " + shardCount);
        }
        if (replicaFactor <= 0) {
            throw new IllegalArgumentException("replicaFactor must be positive: " + replicaFactor);
        }
        this.shardCount = shardCount;
        this.replicaFactor = replicaFactor;
        this.storeEpoch = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    }

    /** Returns this node's process-scoped store epoch. Safe without locking: it reads a final field. */
    long storeEpoch() {
        return storeEpoch;
    }

    /**
     * Handles a {@code STORE_HELLO} from {@code peer}. A non-configured peer is ignored. A peer
     * whose advertised topology differs from this node's is disabled and excluded. A matching
     * peer is enabled and classified as a restart (new epoch), a fence (was dead, same epoch), or
     * neither.
     */
    synchronized void onHello(String peer, long peerEpoch, int peerReplicaFactor, int peerShardCount) {
        Objects.requireNonNull(peer, "peer");
        if (!configuredPeers.contains(peer)) {
            return;
        }
        if (peerReplicaFactor != replicaFactor || peerShardCount != shardCount) {
            enabled.remove(peer);
            return;
        }
        Long previous = lastEpoch.put(peer, peerEpoch);
        boolean wasDead = dead.remove(peer);
        alive.add(peer);
        enabled.add(peer);
        if (previous == null) {
            // First matching hello, even after a timeout: the peer never attributed data to this
            // epoch, so there is no prior life to fence and no restart to record. Classifying it
            // as "neither" is safe — it holds no stale state for this epoch.
            return;
        }
        if (previous != peerEpoch) {
            restarted.add(peer);
        } else if (wasDead) {
            fenced.add(peer);
        }
    }

    /** Marks a configured peer as dead and removes it from the live view. */
    synchronized void onTimeout(String peer) {
        Objects.requireNonNull(peer, "peer");
        if (!configuredPeers.contains(peer)) {
            return;
        }
        dead.add(peer);
        alive.remove(peer);
    }

    /**
     * Drops {@code peer} from the store ring without touching its lifecycle observations. It
     * leaves {@code lastEpoch}, {@code alive}, {@code dead}, {@code fenced} and {@code restarted}
     * intact, so a later re-hello with the same epoch still classifies as {@code fenced} (when it
     * was declared dead) and a newer epoch still classifies as {@code restarted}. Used when a peer
     * stops participating, e.g. a store hello that never arrives within the deadline.
     */
    synchronized void exclude(String peer) {
        Objects.requireNonNull(peer, "peer");
        if (!configuredPeers.contains(peer)) {
            return;
        }
        enabled.remove(peer);
    }

    /**
     * Replaces the live view with {@code alivePeers} and records {@code deadPeers}. A peer that was
     * declared dead stays dead until it re-hellos, even if a later tick lists it as alive.
     */
    synchronized void tick(Set<String> alivePeers, Set<String> deadPeers) {
        Objects.requireNonNull(alivePeers, "alivePeers");
        Objects.requireNonNull(deadPeers, "deadPeers");
        alive.clear();
        for (String peer : alivePeers) {
            if (configuredPeers.contains(peer)) {
                alive.add(peer);
            }
        }
        for (String peer : deadPeers) {
            if (configuredPeers.contains(peer)) {
                dead.add(peer);
            }
        }
    }

    /** Returns this node plus every enabled peer. */
    synchronized Set<String> storeEnabledNodes() {
        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        nodes.add(selfId);
        nodes.addAll(enabled);
        return Collections.unmodifiableSet(nodes);
    }

    /** Returns this node plus every enabled peer that is alive and not declared dead. */
    synchronized Set<String> liveStoreNodes() {
        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        nodes.add(selfId);
        for (String peer : enabled) {
            if (alive.contains(peer) && !dead.contains(peer)) {
                nodes.add(peer);
            }
        }
        return Collections.unmodifiableSet(nodes);
    }

    /** Returns whether {@code peer} is currently fenced (not yet drained). */
    synchronized boolean fenced(String peer) {
        return fenced.contains(peer);
    }

    /** Returns whether {@code peer} has been declared dead (and not yet re-hello'd). */
    synchronized boolean isDead(String peer) {
        return dead.contains(peer);
    }

    /** Returns and clears the fenced peers. */
    synchronized Set<String> takeFenced() {
        return drain(fenced);
    }

    /** Returns and clears the restarted peers. */
    synchronized Set<String> takeRestarted() {
        return drain(restarted);
    }

    private static Set<String> drain(Set<String> source) {
        Set<String> drained = Set.copyOf(source);
        source.clear();
        return drained;
    }
}
