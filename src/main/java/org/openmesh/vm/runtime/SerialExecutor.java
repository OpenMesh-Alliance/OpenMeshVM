package org.openmesh.vm.runtime;

import java.util.ArrayDeque;
import java.util.Objects;

/**
 * Runs submitted tasks one after another on a delegate executor.
 *
 * <p>Used per peer so that a handler waiting on an actor lock does not block the transport
 * reader (and therefore heartbeats), while preserving wire order for that peer. Both the task
 * count and the bytes retained by queued frames are bounded: a decoded frame can hold up to
 * {@code Codec.MAX_BYTES}, so a count-only bound does not bound memory.</p>
 */
final class SerialExecutor {

    private record Queued(Runnable task, long bytes) {
    }

    private final java.util.concurrent.Executor delegate;
    private final int maxTasks;
    private final long maxBytes;
    private final String label;
    private final ArrayDeque<Queued> tasks = new ArrayDeque<>();
    private long queuedBytes;
    private boolean running;

    SerialExecutor(java.util.concurrent.Executor delegate, int maxTasks, long maxBytes,
                   String label) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.maxTasks = maxTasks;
        this.maxBytes = maxBytes;
        this.label = label == null ? "inbound" : label;
    }

    /** Returns false when the queue is at its bound; the caller should drop and log. */
    boolean submit(Runnable task) {
        return submit(task, 0L);
    }

    /**
     * Submits a task that retains {@code bytes} of decoded frame data. Returns false when either
     * the task count or the retained-byte budget would be exceeded.
     */
    boolean submit(Runnable task, long bytes) {
        Objects.requireNonNull(task, "task");
        synchronized (this) {
            if (tasks.size() >= maxTasks || queuedBytes + bytes > maxBytes) {
                return false;
            }
            tasks.addLast(new Queued(task, Math.max(0L, bytes)));
            queuedBytes += Math.max(0L, bytes);
            if (running) {
                return true;
            }
            running = true;
        }
        delegate.execute(this::drain);
        return true;
    }

    private void drain() {
        while (true) {
            Queued queued;
            synchronized (this) {
                queued = tasks.pollFirst();
                if (queued == null) {
                    running = false;
                    return;
                }
                queuedBytes -= queued.bytes;
            }
            try {
                queued.task.run();
            } catch (RuntimeException | Error e) {
                // A handler must not stop the per-peer queue, not even with an Error: the
                // queue carries every non-liveness frame for that peer.
                System.getLogger(SerialExecutor.class.getName())
                        .log(System.Logger.Level.ERROR, "[" + label + "] task failed: " + e, e);
            }
        }
    }
}
