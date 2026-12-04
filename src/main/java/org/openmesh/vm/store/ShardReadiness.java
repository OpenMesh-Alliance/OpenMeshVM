package org.openmesh.vm.store;

import java.util.Arrays;

/**
 * Per-shard readiness, tracked independently for every shard a node may hold.
 *
 * <p>Every shard starts {@link State#UNBOOTSTRAPPED}. It becomes {@link State#SYNCING} while it
 * fetches its state from a ready replica, then {@link State#READY} once it converges and may
 * serve reads and apply forwarded writes. {@link #reset} returns a shard to
 * {@code UNBOOTSTRAPPED}, e.g. when the node leaves the shard's replica set or is fenced.</p>
 */
final class ShardReadiness {

    /** The lifecycle of one shard. */
    enum State {
        UNBOOTSTRAPPED,
        SYNCING,
        READY,
    }

    private final State[] states;

    ShardReadiness(int shardCount) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive: " + shardCount);
        }
        this.states = new State[shardCount];
        Arrays.fill(states, State.UNBOOTSTRAPPED);
    }

    /** Returns the state of {@code shard}. */
    State state(int shard) {
        return states[requireShard(shard)];
    }

    /** Marks {@code shard} as {@link State#SYNCING}. */
    void markSyncing(int shard) {
        states[requireShard(shard)] = State.SYNCING;
    }

    /** Marks {@code shard} as {@link State#READY}. */
    void markReady(int shard) {
        states[requireShard(shard)] = State.READY;
    }

    /** Returns {@code shard} to {@link State#UNBOOTSTRAPPED}. */
    void reset(int shard) {
        states[requireShard(shard)] = State.UNBOOTSTRAPPED;
    }

    /** Returns whether {@code shard} is {@link State#READY}. */
    boolean isReady(int shard) {
        return state(shard) == State.READY;
    }

    private int requireShard(int shard) {
        if (shard < 0 || shard >= states.length) {
            throw new IllegalArgumentException("shard out of range: " + shard);
        }
        return shard;
    }
}
