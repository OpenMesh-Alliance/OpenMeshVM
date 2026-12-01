package org.openmesh.vm.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;

/**
 * One live actor: behavior, off-heap state, mailbox, and the flags that keep it single-threaded.
 *
 * <p>Two locks keep the design deadlock-free and still consistent:</p>
 * <ul>
 *   <li>{@code mailboxLock} guards mailbox, dedup window, scheduling flags, and the
 *       {@code processing} flag. Enqueueing never waits for actor code.</li>
 *   <li>{@code stateLock} guards the off-heap state, version, and replication bookkeeping. It is
 *       held while behavior runs, so a snapshot can never observe a half-written state.</li>
 * </ul>
 *
 * <p>Locks are never nested: actor A sending to actor B only touches B's mailbox lock, even while
 * A holds its own state lock. That removes the classic "actors sending to each other" deadlock.</p>
 */
final class ActorCell {

    private static final System.Logger LOG = System.getLogger(ActorCell.class.getName());
    private static final int DEDUP_WINDOW = 256;

    private record MessageKey(String sender, long messageId) {
    }

    record Snapshot(long version, long mailboxVersion, byte[] state, List<Message> mailbox) {
    }

    record StateView(long version, byte[] state, int mailboxSize) {
    }

    record MailboxView(long version, List<Message> messages) {
    }

    record FlushReservation(long snapshotId, boolean send) {
    }

    private final ActorId id;
    private final String type;
    private final String ownerNode;
    private final boolean durable;
    private final Actor behavior;
    private final ActorState state;
    private final ActorContext context;
    private final Consumer<ActorCell> scheduler;
    private final Runnable disposeAction;
    private final int maxMailboxSize;
    private final int maxMailboxBytes;
    private final AtomicBoolean disposed = new AtomicBoolean();

    private final Object mailboxLock = new Object();
    private final Object stateLock = new Object();
    private final ArrayDeque<Message> mailbox = new ArrayDeque<>();
    private final LinkedHashSet<MessageKey> recentMessageIds = new LinkedHashSet<>();

    private volatile long epoch;
    private volatile long version;
    private volatile long lastAckedVersion;
    private volatile String replicaNode;
    private volatile boolean dirty;
    private volatile int mailboxDepth;
    private volatile long mailboxBytes;
    private volatile long lastSentStateVersion;
    private volatile long lastSentMailboxVersion;
    private volatile boolean mailboxSent;
    private volatile long lastMailboxSnapshotId;
    private volatile long lastMailboxSnapshotVersion;
    private volatile long lastMailboxSnapshotMailboxVersion;
    private volatile long inFlightFullSnapshotId;
    private volatile long inFlightFullVersion;
    private volatile long inFlightFullMailboxVersion;
    private volatile long lastAckedFullSnapshotId;
    private volatile boolean replicaSynced;
    private volatile long mailboxVersion;
    private volatile long lastSyncedMailboxVersion;
    private volatile long lastFullWarningNanos;

    private boolean scheduled;
    private boolean processing;
    private boolean frozen;
    private boolean closed;
    private final AtomicBoolean syncScheduled = new AtomicBoolean();
    private final AtomicLong syncIds = new AtomicLong();
    private final Object ackLock = new Object();
    private final ReentrantLock snapshotLock = new ReentrantLock();

    ActorCell(ActorId id, String type, String ownerNode, long epoch, boolean durable,
              Actor behavior, ActorState state, ActorContext context, int maxMailboxSize,
              int maxMailboxBytes, Consumer<ActorCell> scheduler, Runnable disposeAction) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = Objects.requireNonNull(type, "type");
        this.ownerNode = Objects.requireNonNull(ownerNode, "ownerNode");
        this.epoch = epoch;
        this.durable = durable;
        this.behavior = Objects.requireNonNull(behavior, "behavior");
        this.state = Objects.requireNonNull(state, "state");
        this.context = Objects.requireNonNull(context, "context");
        this.maxMailboxSize = maxMailboxSize;
        this.maxMailboxBytes = maxMailboxBytes;
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.disposeAction = Objects.requireNonNull(disposeAction, "disposeAction");
    }

    /** Returns the off-heap block to the allocator exactly once. */
    void dispose() {
        if (disposed.compareAndSet(false, true)) {
            disposeAction.run();
        }
    }

    ActorId id() {
        return id;
    }

    String type() {
        return type;
    }

    boolean durable() {
        return durable;
    }

    long epoch() {
        return epoch;
    }

    long version() {
        return version;
    }

    void restoreVersion(long value) {
        synchronized (stateLock) {
            version = value;
        }
    }

    long lastAckedVersion() {
        return lastAckedVersion;
    }

    void markAcked(long value) {
        synchronized (ackLock) {
            lastAckedVersion = Math.max(lastAckedVersion, value);
            replicaSynced = true;
        }
    }

    String replicaNode() {
        return replicaNode;
    }

    void replicaNode(String node) {
        if (!java.util.Objects.equals(replicaNode, node)) {
            replicaNode = node;
            replicaSynced = false;
            lastAckedVersion = 0;
            lastSyncedMailboxVersion = -1;
        }
    }

    boolean replicaSynced() {
        return replicaSynced;
    }

    boolean isDirty() {
        return dirty;
    }

    void clearDirty() {
        dirty = false;
    }

    int mailboxDepth() {
        return mailboxDepth;
    }

    boolean beginSync() {
        return syncScheduled.compareAndSet(false, true);
    }

    void endSync() {
        syncScheduled.set(false);
    }

    long mailboxVersion() {
        return mailboxVersion;
    }

    boolean hasUnsyncedMailbox() {
        return mailboxVersion != lastSyncedMailboxVersion;
    }

    void markMailboxSynced(long version) {
        if (version > lastSyncedMailboxVersion) {
            lastSyncedMailboxVersion = version;
        }
    }

    long nextSnapshotId() {
        return syncIds.incrementAndGet();
    }

    synchronized void markSyncSent(long stateVersion, long mailboxVersion, boolean included,
                                    long snapshotId) {
        lastSentStateVersion = stateVersion;
        lastSentMailboxVersion = mailboxVersion;
        mailboxSent = included;
        if (included) {
            lastMailboxSnapshotId = snapshotId;
            lastMailboxSnapshotVersion = stateVersion;
            lastMailboxSnapshotMailboxVersion = mailboxVersion;
            inFlightFullSnapshotId = snapshotId;
            inFlightFullVersion = stateVersion;
            inFlightFullMailboxVersion = mailboxVersion;
        }
    }

    synchronized FlushReservation reserveFlushSnapshot(long version, long mailboxVersion) {
        if (inFlightFullSnapshotId != 0
                && inFlightFullVersion >= version
                && inFlightFullMailboxVersion >= mailboxVersion) {
            return new FlushReservation(inFlightFullSnapshotId, false);
        }
        long snapshotId = nextSnapshotId();
        inFlightFullSnapshotId = snapshotId;
        inFlightFullVersion = version;
        inFlightFullMailboxVersion = mailboxVersion;
        return new FlushReservation(snapshotId, true);
    }

    synchronized void ackFullSnapshot(long snapshotId) {
        if (snapshotId > lastAckedFullSnapshotId) {
            lastAckedFullSnapshotId = snapshotId;
        }
        if (snapshotId == inFlightFullSnapshotId) {
            inFlightFullSnapshotId = 0;
        }
    }

    /** True once the replica acknowledged this snapshot or a newer one. */
    boolean isSnapshotAcked(long snapshotId) {
        return lastAckedFullSnapshotId >= snapshotId;
    }

    /**
     * Atomically checks that the ack names the current full snapshot and then advances the synced
     * mailbox watermark. A concurrent {@link #markSyncSent} for a newer snapshot must not let an
     * older ack hide that newer mailbox.
     */
    synchronized boolean ackMailboxSnapshot(long snapshotId, long ackVersion) {
        if (snapshotId == 0 || snapshotId != lastMailboxSnapshotId
                || ackVersion < lastMailboxSnapshotVersion) {
            return false;
        }
        lastSyncedMailboxVersion = Math.max(lastSyncedMailboxVersion,
                lastMailboxSnapshotMailboxVersion);
        return true;
    }

    synchronized void abortFullSnapshot(long snapshotId) {
        if (snapshotId == inFlightFullSnapshotId) {
            inFlightFullSnapshotId = 0;
        }
    }

    long lastMailboxSnapshotId() {
        return lastMailboxSnapshotId;
    }

    long lastMailboxSnapshotVersion() {
        return lastMailboxSnapshotVersion;
    }

    long lastMailboxSnapshotMailboxVersion() {
        return lastMailboxSnapshotMailboxVersion;
    }

    long lastSentStateVersion() {
        return lastSentStateVersion;
    }

    long lastSentMailboxVersion() {
        return lastSentMailboxVersion;
    }

    boolean wasMailboxSent() {
        return mailboxSent;
    }

    boolean isFull(int incomingBytes) {
        synchronized (mailboxLock) {
            return mailbox.size() >= maxMailboxSize
                    || mailboxBytes + incomingBytes > maxMailboxBytes;
        }
    }

    /**
     * Enqueues a message. Returns false when the cell is closed (the sender must not acknowledge
     * and should retry against the new placement). Duplicates are acknowledged but not enqueued.
     */
    boolean offer(Message message) {
        boolean schedule;
        synchronized (mailboxLock) {
            if (closed) {
                return false;
            }
            MessageKey dedupKey = new MessageKey(message.sender(), message.id());
            if (recentMessageIds.contains(dedupKey)) {
                return true;
            }
            int messageBytes = message.payloadDirect().length;
            if (mailbox.size() >= maxMailboxSize
                    || mailboxBytes + messageBytes > maxMailboxBytes) {
                long now = System.nanoTime();
                if (now - lastFullWarningNanos > 1_000_000_000L) {
                    lastFullWarningNanos = now;
                    LOG.log(System.Logger.Level.WARNING,
                            "mailbox full for " + id + " (" + maxMailboxSize + " messages, "
                                    + maxMailboxBytes + " bytes); rejecting messages");
                }
                return false;
            }
            recentMessageIds.add(dedupKey);
            if (recentMessageIds.size() > DEDUP_WINDOW) {
                var iterator = recentMessageIds.iterator();
                iterator.next();
                iterator.remove();
            }
            mailbox.addLast(message);
            mailboxBytes += messageBytes;
            mailboxDepth = mailbox.size();
            mailboxVersion++;
            schedule = !scheduled && !frozen;
            if (schedule) {
                scheduled = true;
            }
        }
        if (schedule) {
            scheduler.accept(this);
        }
        return true;
    }

    /** Runs until the mailbox is empty, the cell is frozen, or the cell is closed. */
    void process() {
        while (true) {
            snapshotLock.lock();
            try {
                Message message;
                synchronized (mailboxLock) {
                    if (closed || frozen || mailbox.isEmpty()) {
                        scheduled = false;
                        return;
                    }
                    message = mailbox.pollFirst();
                    if (message != null) {
                        mailboxBytes -= message.payloadDirect().length;
                        mailboxVersion++;
                    }
                    mailboxDepth = mailbox.size();
                    processing = true;
                }
                try {
                    synchronized (stateLock) {
                        try {
                            behavior.onMessage(context, message);
                        } catch (Throwable e) {
                            LOG.log(System.Logger.Level.ERROR,
                                    "actor " + id + " failed on message " + message.id()
                                            + " from " + message.sender(), e);
                        }
                        version++;
                        dirty = true;
                    }
                } finally {
                    synchronized (mailboxLock) {
                        processing = false;
                        mailboxLock.notifyAll();
                    }
                }
            } finally {
                snapshotLock.unlock();
            }
        }
    }

    /** Blocks new processing once the in-flight message (if any) has completed. */
    void freeze() {
        freeze(java.time.Duration.ofSeconds(30));
    }

    /** Freezes the actor, failing and unfreezing if the in-flight message exceeds the deadline. */
    void freeze(java.time.Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (mailboxLock) {
            frozen = true;
            while (processing) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    frozen = false;
                    throw new IllegalStateException(
                            "timed out freezing " + id + " after " + timeout.toMillis() + " ms");
                }
                try {
                    mailboxLock.wait(Math.max(1, Math.min(1_000, remainingNanos / 1_000_000)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    frozen = false;
                    throw new IllegalStateException("interrupted while freezing " + id, e);
                }
            }
        }
    }

    /** Freezes the actor and atomically takes its state plus every message still queued. */
    Snapshot freezeAndDrain() {
        return freezeAndDrain(java.time.Duration.ofSeconds(30));
    }

    Snapshot freezeAndDrain(java.time.Duration timeout) {
        freeze(timeout);
        long snapshotVersion;
        byte[] snapshotState;
        synchronized (stateLock) {
            snapshotVersion = version;
            snapshotState = state.toByteArray();
        }
        List<Message> snapshotMailbox;
        long snapshotMailboxVersion;
        synchronized (mailboxLock) {
            snapshotMailbox = new ArrayList<>(mailbox);
            snapshotMailboxVersion = mailboxVersion;
            mailbox.clear();
            mailboxBytes = 0;
            mailboxDepth = 0;
            mailboxVersion++;
        }
        return new Snapshot(snapshotVersion, snapshotMailboxVersion, snapshotState,
                snapshotMailbox);
    }

    /**
     * Puts a drained mailbox snapshot back in front of anything that arrived during the freeze.
     * Used when a move fails after {@link #freezeAndDrain()}.
     */
    void restoreMailbox(List<Message> messages) {
        if (messages.isEmpty()) {
            return;
        }
        boolean schedule;
        synchronized (mailboxLock) {
            if (closed) {
                return;
            }
            List<Message> late = new ArrayList<>(mailbox);
            mailbox.clear();
            mailboxBytes = 0;
            int dropped = 0;
            // Messages accepted before the freeze win over messages that arrived while the
            // cell was frozen; only the latter may be shed at the bound.
            for (Message message : messages) {
                int bytes = message.payloadDirect().length;
                if (mailbox.size() >= maxMailboxSize
                        || mailboxBytes + bytes > maxMailboxBytes) {
                    dropped++;
                    continue;
                }
                mailbox.addLast(message);
                mailboxBytes += bytes;
            }
            for (Message message : late) {
                int bytes = message.payloadDirect().length;
                if (mailbox.size() >= maxMailboxSize
                        || mailboxBytes + bytes > maxMailboxBytes) {
                    dropped++;
                    continue;
                }
                mailbox.addLast(message);
                mailboxBytes += bytes;
            }
            if (dropped > 0) {
                LOG.log(System.Logger.Level.WARNING,
                        "restoring mailbox for " + id + " dropped " + dropped
                                + " late messages beyond the configured bound");
            }
            mailboxDepth = mailbox.size();
            mailboxVersion++;
            schedule = !scheduled && !frozen;
            if (schedule) {
                scheduled = true;
            }
        }
        if (schedule) {
            scheduler.accept(this);
        }
    }

    /** Returns to normal processing if a move failed before the target took over. */
    void unfreezeAndSchedule() {
        boolean schedule;
        synchronized (mailboxLock) {
            if (closed) {
                return;
            }
            frozen = false;
            schedule = !scheduled && !mailbox.isEmpty();
            if (schedule) {
                scheduled = true;
            }
        }
        if (schedule) {
            scheduler.accept(this);
        }
    }

    /** Stops accepting messages and returns whatever arrived during the transfer. */
    List<Message> closeAndDrain() {
        synchronized (mailboxLock) {
            closed = true;
            frozen = true;
            while (processing) {
                try {
                    mailboxLock.wait(1_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while closing " + id, e);
                }
            }
            List<Message> remaining = new ArrayList<>(mailbox);
            mailbox.clear();
            mailboxBytes = 0;
            mailboxDepth = 0;
            mailboxVersion++;
            return remaining;
        }
    }

    /** Copies the pending mailbox without closing the cell; used by a move before final handoff. */
    MailboxView mailboxView() {
        synchronized (mailboxLock) {
            return new MailboxView(mailboxVersion, new ArrayList<>(mailbox));
        }
    }

    Snapshot snapshot() {
        snapshotLock.lock();
        try {
            long snapshotVersion;
            byte[] snapshotState;
            synchronized (stateLock) {
                snapshotVersion = version;
                snapshotState = state.toByteArray();
            }
            List<Message> snapshotMailbox;
            long snapshotMailboxVersion;
            synchronized (mailboxLock) {
                snapshotMailbox = new ArrayList<>(mailbox);
                snapshotMailboxVersion = mailboxVersion;
            }
            return new Snapshot(snapshotVersion, snapshotMailboxVersion, snapshotState,
                    snapshotMailbox);
        } finally {
            snapshotLock.unlock();
        }
    }

    /** State-only view for queries; does not copy the mailbox. */
    StateView stateView() {
        long viewVersion;
        byte[] viewState;
        synchronized (stateLock) {
            viewVersion = version;
            viewState = state.toByteArray();
        }
        return new StateView(viewVersion, viewState, mailboxDepth);
    }

    ActorState state() {
        return state;
    }

    void restoreState(byte[] bytes) {
        synchronized (stateLock) {
            state.replaceWith(bytes);
        }
    }
}
