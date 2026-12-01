package org.openmesh.vm.store;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic mapping of keys to shards and shards to replica sets.
 *
 * <p>A key maps to a shard with {@code Math.floorMod(Hashes.hash64(key), shardCount)}, so a
 * negative hash still lands in {@code [0, shardCount)}. A shard's replica set is the top
 * {@code R} nodes by rendezvous score over {@code "shard:<shard>:<node>"} encoded as UTF-8 and
 * hashed with {@link Hashes#hash64(byte[])}, where {@code R} is {@code replicaFactor} capped at
 * the number of candidate nodes.</p>
 *
 * <p>The score is stable and pure, so the same shard and node set always produce the same
 * replica list in the same order (descending score, ties broken by node id). Removing a node
 * therefore only changes the replica sets of the shards that had it: for every other shard the
 * set is untouched.</p>
 */
final class Ring {

    private final int shardCount;
    private final int replicaFactor;

    Ring(int shardCount, int replicaFactor) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive: " + shardCount);
        }
        if (replicaFactor <= 0) {
            throw new IllegalArgumentException("replicaFactor must be positive: " + replicaFactor);
        }
        this.shardCount = shardCount;
        this.replicaFactor = replicaFactor;
    }

    /** Returns the number of shards in the ring. */
    int shardCount() {
        return shardCount;
    }

    /** Returns the configured replica factor. */
    int replicaFactor() {
        return replicaFactor;
    }

    /** Returns the shard that owns {@code key}. */
    int shard(byte[] key) {
        Objects.requireNonNull(key, "key");
        return Math.floorMod(Hashes.hash64(key), shardCount);
    }

    /**
     * Returns the ordered replica set of {@code shard} over {@code liveNodes}: the top {@code R}
     * nodes by rendezvous score, highest first, where {@code R} is {@code replicaFactor} capped at
     * {@code liveNodes.size()}.
     */
    List<String> replicas(int shard, Set<String> liveNodes) {
        requireShard(shard);
        Objects.requireNonNull(liveNodes, "liveNodes");
        int r = Math.min(replicaFactor, liveNodes.size());
        if (r == 0) {
            return List.of();
        }
        List<ScoredNode> scored = new ArrayList<>(liveNodes.size());
        for (String node : liveNodes) {
            scored.add(new ScoredNode(node, score(shard, node)));
        }
        scored.sort((left, right) -> {
            int byScore = Long.compareUnsigned(right.score, left.score);
            return byScore != 0 ? byScore : left.node.compareTo(right.node);
        });
        List<String> result = new ArrayList<>(r);
        for (int i = 0; i < r; i++) {
            result.add(scored.get(i).node);
        }
        return List.copyOf(result);
    }

    /** Returns whether {@code node} is in the replica set of {@code shard} over {@code liveNodes}. */
    boolean isReplica(int shard, String node, Set<String> liveNodes) {
        return replicas(shard, liveNodes).contains(node);
    }

    private long score(int shard, String node) {
        String key = "shard:" + shard + ":" + node;
        return Hashes.hash64(key.getBytes(StandardCharsets.UTF_8));
    }

    private void requireShard(int shard) {
        if (shard < 0 || shard >= shardCount) {
            throw new IllegalArgumentException("shard out of range: " + shard);
        }
    }

    private record ScoredNode(String node, long score) {
    }
}
