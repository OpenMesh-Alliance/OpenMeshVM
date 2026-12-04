package org.openmesh.vm.store;

/**
 * An immutable snapshot of a store's metrics.
 *
 * <p>Most fields describe the replicated, sharded plane and stay zero on the single-node
 * backend until the cluster tasks wire them. {@link #keys()}, {@link #bytes()}, and
 * {@link #shards()} are meaningful on a single node.</p>
 *
 * @param keys number of live entries in the keyspace
 * @param bytes off-heap bytes retained by the keyspace's entries
 * @param shards number of fixed virtual shards
 * @param readyShards shards this node currently serves as {@code READY}
 * @param syncShards shards this node is currently bootstrapping
 * @param replicas number of replicas in the current placement
 * @param deltasOut deltas sent to peers
 * @param deltasDropped deltas dropped for backpressure
 * @param hints hint entries buffered for unreachable replicas
 * @param hintBytes bytes retained by buffered hints
 * @param repairs anti-entropy full-state repairs performed
 * @param repairAgeMillis age of the oldest pending repair, in millis
 * @param digestBytes bytes of digest exchanged by anti-entropy
 * @param collections live collection metadata entries
 * @param indexBytes bytes retained by collection index buckets
 * @param sweeps background sweeps performed
 * @param liveNodes number of store-enabled live nodes in the current view, including this node
 */
public record StoreStats(
        long keys,
        long bytes,
        int shards,
        int readyShards,
        int syncShards,
        int replicas,
        long deltasOut,
        long deltasDropped,
        long hints,
        long hintBytes,
        long repairs,
        long repairAgeMillis,
        long digestBytes,
        long collections,
        long indexBytes,
        long sweeps,
        int liveNodes) {
}
