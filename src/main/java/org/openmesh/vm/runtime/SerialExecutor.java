package org.openmesh.vm.runtime;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * Runs submitted tasks one after another on a delegate executor.
 *
 * <p>Used per peer so that a handler waiting on an actor lock does not block the transport
 * reader (and therefore heartbeats), while preserving wire order for that peer.</p>
 */
final class SerialExecutor implements Executor {

    private final Executor delegate;
    private final int maxTasks;
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private boolean running;

    SerialExecutor(Executor delegate) {
        this(delegate, 10_000);
    }

    SerialExecutor(Executor delegate, int maxTasks) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.maxTasks = maxTasks;
    }

    /** Returns false when the queue is at its bound; the caller should drop and log. */
    boolean submit(Runnable task) {
        Objects.requireNonNull(task, "task");
        synchronized (this) {
            if (tasks.size() >= maxTasks) {
                return false;
            }
            tasks.addLast(task);
            if (running) {
                return true;
            }
            running = true;
        }
        delegate.execute(this::drain);
        return true;
    }

    @Override
    public void execute(Runnable task) {
        if (!submit(task)) {
            throw new IllegalStateException("inbound queue is full");
        }
    }

    private void drain() {
        while (true) {
            Runnable task;
            synchronized (this) {
                task = tasks.pollFirst();
                if (task == null) {
                    running = false;
                    return;
                }
            }
            try {
                task.run();
            } catch (RuntimeException e) {
                // A handler must not stop the per-peer queue.
                System.getLogger(SerialExecutor.class.getName())
                        .log(System.Logger.Level.ERROR, "inbound task failed: " + e, e);
            }
        }
    }
}
