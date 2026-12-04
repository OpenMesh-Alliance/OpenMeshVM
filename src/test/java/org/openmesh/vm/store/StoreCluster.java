package org.openmesh.vm.store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.openmesh.vm.transport.WireMessage;

/**
 * An in-memory cluster of {@link Store} instances wired through a synchronous router.
 *
 * <p>Cluster tests that need frame-level control — dropping a replication frame to create a
 * lagging replica, or observing how a batch read splits and truncates — use this instead of real
 * {@code OpenMeshNode}s. Delivery is synchronous on the calling thread, and a
 * {@link #block(String, String)} pair silently drops every frame from one node to another, so a
 * test can create a partition deterministically. It mirrors the {@code FakeNodeServices} seam the
 * write-path tests already use, but routes instead of always dropping.</p>
 */
final class StoreCluster implements AutoCloseable {

    private final StoreOptions options;
    private final Map<String, Store> stores = new LinkedHashMap<>();
    private final Map<String, Router> routers = new java.util.HashMap<>();
    private final Set<String> blocked = ConcurrentHashMap.newKeySet();
    private final Set<String> down = ConcurrentHashMap.newKeySet();
    private final Set<String> dead = ConcurrentHashMap.newKeySet();
    private final Set<String> notAlive = ConcurrentHashMap.newKeySet();
    private final List<WireMessage> sent = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "store-cluster-timer");
        thread.setDaemon(true);
        return thread;
    });

    StoreCluster(StoreOptions options, String... ids) {
        this.options = options;
        Set<String> all = Set.of(ids);
        for (String id : ids) {
            routers.put(id, new Router(id, all));
            Store store = new Store(options, routers.get(id));
            store.start();
            stores.put(id, store);
        }
    }

    Store node(String id) {
        return stores.get(id);
    }

    /** Exchanges hellos and marks every node alive, so each sees the full ring. */
    void connect() {
        int replicaFactor = options.replicaFactor();
        int shardCount = options.shardCount();
        for (String from : stores.keySet()) {
            Store store = stores.get(from);
            for (String to : stores.keySet()) {
                if (from.equals(to)) {
                    continue;
                }
                // Deliver each node's actual store epoch, so a later re-hello with the same epoch
                // classifies as a fence and a new epoch as a restart.
                store.onMessage(to, new WireMessage.StoreHello(to, stores.get(to).storeEpoch(),
                        replicaFactor, shardCount, List.of()));
            }
        }
        for (String from : stores.keySet()) {
            Store store = stores.get(from);
            for (String to : stores.keySet()) {
                if (from.equals(to)) {
                    continue;
                }
                store.onHeartbeat(to);
            }
        }
    }

    /** Silently drops every frame from {@code from} to {@code to} until unblocked. */
    void block(String from, String to) {
        blocked.add(from + "->" + to);
    }

    void unblock(String from, String to) {
        blocked.remove(from + "->" + to);
    }

    /** Makes {@code from -> to} sends fail (unreachable), like a closed socket. */
    void down(String from, String to) {
        down.add(from + "->" + to);
    }

    /** Restores delivery for {@code from -> to} and notifies {@code from} that {@code to} reconnected. */
    void up(String from, String to) {
        down.remove(from + "->" + to);
    }

    /** Notifies {@code from} that a fresh session with {@code to} opened. */
    void reconnect(String from, String to) {
        stores.get(from).onPeerConnected(to);
    }

    /** Marks {@code peers} dead in the shared membership view every router reads. */
    void markDead(String... peers) {
        for (String peer : peers) {
            dead.add(peer);
        }
    }

    /** Marks {@code peers} live again in the shared membership view. */
    void markAlive(String... peers) {
        for (String peer : peers) {
            dead.remove(peer);
            notAlive.remove(peer);
        }
    }

    /** Marks {@code peers} enabled-but-not-alive: excluded from the live set, not declared dead. */
    void markNotAlive(String... peers) {
        for (String peer : peers) {
            notAlive.add(peer);
        }
    }

    /** Delivers one {@code STORE_HELLO} from {@code to} into {@code from}'s store. */
    void hello(String from, String to) {
        hello(from, to, 1L);
    }

    /** Delivers one {@code STORE_HELLO} (with {@code epoch}) from {@code to} into {@code from}'s store. */
    void hello(String from, String to, long epoch) {
        stores.get(from).onMessage(to, new WireMessage.StoreHello(to, epoch, options.replicaFactor(),
                options.shardCount(), List.of()));
    }

    /** Delivers {@code to}'s actual current epoch into {@code from}, for a restart that changes epochs. */
    void helloActual(String from, String to) {
        stores.get(from).onMessage(to, new WireMessage.StoreHello(to, epochOf(to),
                options.replicaFactor(), options.shardCount(), List.of()));
    }

    /** Returns {@code id}'s current store epoch (random per process life). */
    long epochOf(String id) {
        return stores.get(id).storeEpoch();
    }

    /**
     * Replaces {@code id}'s store with a fresh instance (a new random store epoch), simulating a
     * process restart: the new store starts empty and must resync its shards. Returns the fresh
     * store; the previous one is closed to free its off-heap state.
     */
    Store restart(String id) {
        Store previous = stores.get(id);
        if (previous != null) {
            previous.close();
        }
        Store fresh = new Store(options, routers.get(id));
        fresh.start();
        stores.put(id, fresh);
        return fresh;
    }

    /** Delivers one heartbeat from {@code to} into {@code from}'s store. */
    void heartbeat(String from, String to) {
        stores.get(from).onHeartbeat(to);
    }

    /** Counts the frames of {@code type} the router has delivered (or dropped). */
    long framesOf(Class<? extends WireMessage> type) {
        return sent.stream().filter(type::isInstance).count();
    }

    /** Returns every frame of {@code type} the router has seen, in send order. */
    @SuppressWarnings("unchecked")
    <T extends WireMessage> List<T> frames(Class<T> type) {
        List<T> result = new ArrayList<>();
        for (WireMessage message : sent) {
            if (type.isInstance(message)) {
                result.add((T) message);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public void close() {
        for (Store store : stores.values()) {
            store.close();
        }
        scheduler.shutdownNow();
    }

    private final class Router implements NodeServices {
        private final String selfId;
        private final Set<String> others;

        Router(String selfId, Set<String> all) {
            this.selfId = selfId;
            Set<String> peers = new HashSet<>(all);
            peers.remove(selfId);
            this.others = Set.copyOf(peers);
        }

        @Override
        public String selfId() {
            return selfId;
        }

        @Override
        public Set<String> configuredPeers() {
            return others;
        }

        @Override
        public Set<String> alivePeers() {
            Set<String> alive = new HashSet<>(others);
            alive.removeAll(dead);
            alive.removeAll(notAlive);
            return Set.copyOf(alive);
        }

        @Override
        public Set<String> deadPeers() {
            return Set.copyOf(dead);
        }

        @Override
        public boolean send(String peer, WireMessage message) {
            sent.add(message);
            if (down.contains(selfId + "->" + peer)) {
                return false; // unreachable, like a closed socket
            }
            if (blocked.contains(selfId + "->" + peer)) {
                return true; // dropped silently, like a lost frame
            }
            Store target = stores.get(peer);
            if (target == null) {
                return false;
            }
            target.onMessage(selfId, message);
            return true;
        }

        @Override
        public ScheduledExecutorService maintenanceScheduler() {
            return scheduler;
        }
    }
}
