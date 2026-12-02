package org.openmesh.vm.store;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.openmesh.vm.transport.WireMessage;

/**
 * A bounded, per-target buffer of anti-entropy hints.
 *
 * <p>A hint is the full {@link WireMessage.StoreState} of an entry that was applied locally but
 * could not be replicated to a target replica (its {@code send} failed, or the replica was not
 * live). Replaying a hint is just sending the {@code StoreState} back to the target, whose merge is
 * idempotent and commutative, so a replay that races a later delta still converges. Hints are an
 * optimization: anti-entropy is the fallback that repairs anything a dropped hint missed.</p>
 *
 * <p>Hints are bounded by a global count and a global byte budget; the oldest hint is dropped
 * first (oldest across targets, by expiry stamp, which is monotonic for a monotonic clock). Each
 * hint expires after the configured TTL; expiry is lazy (before {@link #add} and {@link #drain})
 * and swept by the node-owned maintenance task. {@link #discard} drops a target's hints outright,
 * used when the target reconnects as fenced (or restarted) and its queued deltas must not be
 * replayed.</p>
 *
 * <p>Thread safety: the global count and byte totals are atomics. A target's queue is mutated only
 * through {@link ConcurrentHashMap#compute}/{@link ConcurrentHashMap#computeIfPresent} (which hold
 * the bin lock) or, for {@link #drain}/{@link #discard}, a {@code remove} that takes exclusive
 * ownership of the queue, so {@link #expire} can never drop a hint that a concurrent {@link #add}
 * just re-inserted, and {@code dropOldest} re-fetches its target under the bin lock rather than
 * dereferencing a stale queue.</p>
 */
final class HintStore {

    private final long ttlMillis;
    private final int maxHints;
    private final long maxBytes;
    private final LongSupplier nowMillis;
    private final Map<String, ArrayDeque<Hint>> hints = new ConcurrentHashMap<>();
    private final AtomicInteger count = new AtomicInteger();
    private final AtomicLong bytes = new AtomicLong();

    HintStore(long ttlMillis, int maxHints, long maxBytes) {
        this(ttlMillis, maxHints, maxBytes, System::currentTimeMillis);
    }

    HintStore(long ttlMillis, int maxHints, long maxBytes, LongSupplier nowMillis) {
        if (ttlMillis <= 0) {
            throw new IllegalArgumentException("ttlMillis must be positive: " + ttlMillis);
        }
        if (maxHints <= 0) {
            throw new IllegalArgumentException("maxHints must be positive: " + maxHints);
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        this.ttlMillis = ttlMillis;
        this.maxHints = maxHints;
        this.maxBytes = maxBytes;
        this.nowMillis = Objects.requireNonNull(nowMillis, "nowMillis");
    }

    /**
     * Buffers {@code state} for {@code target}. A hint larger than the whole byte budget is
     * dropped immediately; otherwise the hint is appended and the oldest hints are evicted until
     * the global count and byte budgets are met.
     */
    void add(String target, WireMessage.StoreState state) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(state, "state");
        long now = nowMillis.getAsLong();
        expire(now);
        long size = estimate(state);
        if (size > maxBytes) {
            return; // a single oversized hint can never fit
        }
        hints.compute(target, (key, queue) -> {
            ArrayDeque<Hint> q = queue == null ? new ArrayDeque<>() : queue;
            synchronized (q) {
                q.addLast(new Hint(state, now + ttlMillis, size));
            }
            count.incrementAndGet();
            bytes.addAndGet(size);
            return q;
        });
        enforceBounds();
    }

    /** Returns and clears the buffered hints for {@code target}, in insertion order. */
    List<WireMessage.StoreState> drain(String target) {
        Objects.requireNonNull(target, "target");
        expire();
        ArrayDeque<Hint> queue = hints.remove(target);
        if (queue == null) {
            return List.of();
        }
        synchronized (queue) {
            List<WireMessage.StoreState> result = new ArrayList<>(queue.size());
            for (Hint hint : queue) {
                result.add(hint.state);
                count.decrementAndGet();
                bytes.addAndGet(-hint.size);
            }
            queue.clear();
            return List.copyOf(result);
        }
    }

    /** Drops the buffered hints for {@code target} without replaying them (a fenced peer). */
    void discard(String target) {
        Objects.requireNonNull(target, "target");
        ArrayDeque<Hint> queue = hints.remove(target);
        if (queue == null) {
            return;
        }
        synchronized (queue) {
            for (Hint hint : queue) {
                count.decrementAndGet();
                bytes.addAndGet(-hint.size);
            }
            queue.clear();
        }
    }

    /** Drops every expired hint. */
    void expire() {
        expire(nowMillis.getAsLong());
    }

    /** Returns the number of buffered hints across all targets. */
    int size() {
        return count.get();
    }

    /** Returns the approximate bytes retained by buffered hints. */
    long bytes() {
        return bytes.get();
    }

    private void expire(long now) {
        for (String target : List.copyOf(hints.keySet())) {
            // computeIfPresent holds the bin lock, so the drop-expired-and-remove-if-empty is
            // atomic with respect to a concurrent add for the same target: an add that re-fills
            // the queue either runs before this (queue non-empty, kept) or after (fresh queue).
            hints.computeIfPresent(target, (key, queue) -> {
                synchronized (queue) {
                    while (!queue.isEmpty() && queue.peekFirst().expiresAt <= now) {
                        Hint hint = queue.pollFirst();
                        count.decrementAndGet();
                        bytes.addAndGet(-hint.size);
                    }
                    return queue.isEmpty() ? null : queue;
                }
            });
        }
    }

    /** Evicts the oldest hints until the global count and byte budgets are met. */
    private void enforceBounds() {
        while (count.get() > maxHints || bytes.get() > maxBytes) {
            if (!dropOldest()) {
                break;
            }
        }
    }

    /** Drops the oldest hint across all targets; returns {@code false} when there is none. */
    private boolean dropOldest() {
        String oldestTarget = null;
        long oldestStamp = Long.MAX_VALUE;
        for (Map.Entry<String, ArrayDeque<Hint>> entry : hints.entrySet()) {
            ArrayDeque<Hint> queue = entry.getValue();
            synchronized (queue) {
                Hint head = queue.peekFirst();
                if (head != null && head.expiresAt < oldestStamp) {
                    oldestStamp = head.expiresAt;
                    oldestTarget = entry.getKey();
                }
            }
        }
        if (oldestTarget == null) {
            return false;
        }
        AtomicBoolean dropped = new AtomicBoolean(false);
        // Re-resolve the target under the bin lock: the queue may have been drained or expired
        // since the peek above, so a plain get() could be null or already-empty.
        hints.computeIfPresent(oldestTarget, (key, queue) -> {
            synchronized (queue) {
                if (!queue.isEmpty()) {
                    Hint removed = queue.pollFirst();
                    count.decrementAndGet();
                    bytes.addAndGet(-removed.size);
                    dropped.set(true);
                }
                return queue.isEmpty() ? null : queue;
            }
        });
        return dropped.get();
    }

    /** Rough retained-byte estimate for a {@code StoreState}: the array payloads plus overhead. */
    private static long estimate(WireMessage.StoreState state) {
        return 64L + state.key().length + state.typeHlc().length + state.state().length
                + state.versions().length;
    }

    private record Hint(WireMessage.StoreState state, long expiresAt, long size) {
    }
}
