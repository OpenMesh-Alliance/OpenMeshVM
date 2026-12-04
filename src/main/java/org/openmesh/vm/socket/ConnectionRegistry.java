package org.openmesh.vm.socket;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Live connections and the admission counter.
 *
 * <p>Reservation and removal take the same lock {@link #awaitEmpty} waits on, so a connection
 * cannot slip past a drain snapshot: it either counts before the snapshot or is refused after.</p>
 */
final class ConnectionRegistry {

    private final Object lock = new Object();
    private final Set<Connection> live = new LinkedHashSet<>();
    private final Map<java.net.InetAddress, Integer> perSource = new java.util.HashMap<>();
    private int active;
    private boolean accepting = true;

    boolean tryReserve(int max, java.net.InetAddress source, int maxPerSource) {
        synchronized (lock) {
            if (!accepting || active >= max) {
                return false;
            }
            if (source != null) {
                int fromSource = perSource.getOrDefault(source, 0);
                if (fromSource >= maxPerSource) {
                    return false;
                }
                perSource.put(source, fromSource + 1);
            }
            active++;
            return true;
        }
    }

    /** Stops admitting new connections; reservations still count until released. */
    void stopAccepting() {
        synchronized (lock) {
            accepting = false;
            lock.notifyAll();
        }
    }

    boolean accepting() {
        synchronized (lock) {
            return accepting;
        }
    }

    void release(java.net.InetAddress source) {
        synchronized (lock) {
            active--;
            if (source != null) {
                perSource.computeIfPresent(source, (ignored, count) -> count <= 1 ? null : count - 1);
            }
            lock.notifyAll();
        }
    }

    boolean addIfAccepting(Connection connection) {
        synchronized (lock) {
            if (!accepting) {
                return false;
            }
            live.add(connection);
            lock.notifyAll();
            return true;
        }
    }

    void remove(Connection connection) {
        synchronized (lock) {
            live.remove(connection);
            lock.notifyAll();
        }
    }

    int activeCount() {
        synchronized (lock) {
            return active;
        }
    }

    boolean isEmpty() {
        synchronized (lock) {
            return live.isEmpty();
        }
    }

    /** Closes every live connection with the given reason; returns how many were open. */
    int closeAll(CloseReason reason) {
        List<Connection> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(live);
        }
        // Closing a socket is a syscall; never do it while holding the monitor that admission and
        // every finishing connection thread needs.
        int closed = 0;
        for (Connection connection : snapshot) {
            if (connection.isOpen()) {
                connection.closeAs(reason, null);
                closed++;
            }
        }
        return closed;
    }

    /** Waits until no connection is live and no reservation is pending, or the deadline passes. */
    boolean awaitEmpty(long deadlineNanos) {
        synchronized (lock) {
            while (!live.isEmpty() || active > 0) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    return false;
                }
                try {
                    lock.wait(Math.max(1, Math.min(50, remainingNanos / 1_000_000L)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return live.isEmpty() && active == 0;
                }
            }
            return true;
        }
    }
}
