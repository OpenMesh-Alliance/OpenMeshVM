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
import org.openmesh.vm.api.RequestActor;

/**
 * One live actor: behavior, off-heap state, mailbox, and the flags that keep it single-threaded.
 *
 * <p>Three locks and the cell monitor keep the design consistent:</p>
 * <ul>
 *   <li>{@code mailboxLock} guards mailbox, dedup window, scheduling flags, and the
 *       {@code processing} flag. Enqueueing never waits for actor code.</li>
 *   <li>{@code stateLock} guards the off-heap state, version, and replication bookkeeping. It is
 *       held while behavior runs, so a snapshot can never observe a half-written state.</li>
 *   <li>{@code snapshotLock} serializes full snapshot copies; it is taken before
 *       {@code stateLock} and {@code mailboxLock}, never after them.</li>
 * </ul>
 *
 * <p>Actor-to-actor sends never hold the sender's {@code stateLock} while taking the target's
 * mailbox lock. The only nesting is {@code snapshotLock -> stateLock/mailboxLock}; the cell
 * monitor (synchronized methods) is never held across another lock.</p>
 */
final class ActorCell {

    private static final System.Logger LOG = System.getLogger(ActorCell.class.getName());
    private static final int DEDUP_WINDOW = 256;

    private record MessageKey(boolean ask, String sender, long messageId) {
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
    private final ReplySink replySink;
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
    private volatile int mailboxDepth;
    private volatile long mailboxBytes;
    private volatile long lastMailboxSnapshotId;
    private volatile long lastMailboxSnapshotVersion;
    private volatile long lastMailboxSnapshotMailboxVersion;
    private volatile long inFlightFullSnapshotId;
    private volatile long inFlightFullVersion;
    private volatile long inFlightFullMailboxVersion;
    private volatile boolean replicaSynced;
    private volatile long mailboxVersion;
    private volatile long lastSyncedMailboxVersion;
    private volatile long lastFullWarningNanos;
    private volatile long lastSyncSentNanos;

    private boolean scheduled;
    private boolean processing;
    private boolean frozen;
    private boolean closed;
    private final AtomicBoolean syncScheduled = new AtomicBoolean();
    private final AtomicLong syncIds = new AtomicLong();
    private final Object ackLock = new Object();
    private final ReentrantLock snapshotLock = new ReentrantLock();

    /** Test/legacy constructor: asks are rejected because there is no reply sink. */
    ActorCell(ActorId id, String type, String ownerNode, long epoch, boolean durable,
              Actor behavior, ActorState state, ActorContext context, int maxMailboxSize,
              int maxMailboxBytes, Consumer<ActorCell> scheduler, Runnable disposeAction) {
        this(id, type, ownerNode, epoch, durable, behavior, state, context, maxMailboxSize,
                maxMailboxBytes, scheduler, (messageId, sender, payload, error) -> {
                }, disposeAction);
    }

    ActorCell(ActorId id, String type, String ownerNode, long epoch, boolean durable,
              Actor behavior, ActorState state, ActorContext context, int maxMailboxSize,
              int maxMailboxBytes, Consumer<ActorCell> scheduler, ReplySink replySink,
              Runnable disposeAction) {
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
        this.replySink = Objects.requireNonNull(replySink, "replySink");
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

    /** The replica node restarted and lost its copy; force a fresh full snapshot. */
    void replicaRestarted() {
        replicaSynced = false;
        lastAckedVersion = 0;
        lastSyncedMailboxVersion = -1;
    }

    boolean replicaSynced() {
        return replicaSynced;
    }

    /** True after {@link #closeAndDrain()}; a failed move may still reopen the cell. */
    boolean isClosed() {
        synchronized (mailboxLock) {
            return closed;
        }
    }

    /** When the last replication snapshot for this cell was handed to the transport. */
    long lastSyncSentNanos() {
        return lastSyncSentNanos;
    }

    boolean isDirty() {
        // Dirty means "a processed version has not been acknowledged". Deriving it from the
        // two counters removes the read-then-clear race: an ack for an older version can never
        // hide a newer one. Read the acknowledgement first so a version that advances in
        // between is still seen as dirty.
        long acked = lastAckedVersion;
        return version > acked;
    }

    int mailboxDepth() {
        return mailboxDepth;
    }

    /** Cheap upper-bound estimate of the bytes a full snapshot will copy right now. */
    long estimatedSnapshotBytes() {
        return (long) state.capacity() + mailboxBytes;
    }

    /** Capacity of the off-heap state in bytes; used to size a query reply before copying it. */
    long stateCapacity() {
        return state.capacity();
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

    /** Diagnostic: the snapshot id the next flush would reuse, or 0 when none is in flight. */
    long inFlightFullSnapshotId() {
        return inFlightFullSnapshotId;
    }

    void markSyncSent(long stateVersion, long mailboxVersion, boolean included, long snapshotId) {
        lastSyncSentNanos = System.nanoTime();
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
        if (snapshotId == inFlightFullSnapshotId) {
            inFlightFullSnapshotId = 0;
        }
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
            MessageKey dedupKey = new MessageKey(message.expectsReply(), message.sender(),
                    message.id());
            if (recentMessageIds.contains(dedupKey)) {
                return true;
            }
            int messageBytes = message.retainedBytes();
            if (mailbox.size() >= maxMailboxSize
                    || mailboxBytes + messageBytes > maxMailboxBytes) {
                long now = System.nanoTime();
                if (now - lastFullWarningNanos > 1_000_000_000L) {
                    lastFullWarningNanos = now;
                    LOG.log(System.Logger.Level.WARNING,
                            "[" + ownerNode + "] mailbox full for " + id + " (" + maxMailboxSize + " messages, "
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
                        mailboxBytes -= message.retainedBytes();
                        mailboxVersion++;
                    }
                    mailboxDepth = mailbox.size();
                    processing = true;
                }
                ReplyHandle reply = message.expectsReply()
                        ? new ReplyHandle(replySink, message.id(), message.sender()) : null;
                try {
                    synchronized (stateLock) {
                        try {
                            if (reply != null) {
                                if (behavior instanceof RequestActor requestActor) {
                                    requestActor.onRequest(context, message, reply);
                                } else {
                                    reply.fail("failed");
                                }
                            } else {
                                behavior.onMessage(context, message);
                            }
                        } catch (Throwable e) {
                            LOG.log(System.Logger.Level.ERROR,
                                    "[" + ownerNode + "] actor " + id + " failed on message " + message.id()
                                            + " from " + message.sender(), e);
                            if (reply != null) {
                                try {
                                    reply.fail("failed");
                                } catch (RuntimeException ignored) {
                                    // the actor already answered before it threw
                                }
                            }
                        }
                        version++;
                    }
                } finally {
                    synchronized (mailboxLock) {
                        processing = false;
                        mailboxLock.notifyAll();
                    }
                }
                if (reply != null) {
                    try {
                        // Outside stateLock: a host continuation may query the same actor.
                        reply.flush();
                    } catch (RuntimeException e) {
                        LOG.log(System.Logger.Level.ERROR,
                                "[" + ownerNode + "] cannot deliver the reply for " + id + ": " + e);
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
            snapshotMailbox = visibleMailbox();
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
     * Used when a move fails after {@link #freezeAndDrain()}. A failed move may have already
     * closed the cell while its last push was outstanding, so this also reopens it: the caller
     * holds the move-context lock and is the only writer.
     */
    void restoreMailbox(List<Message> messages) {
        boolean schedule;
        synchronized (mailboxLock) {
            closed = false;
            List<Message> late = new ArrayList<>(mailbox);
            mailbox.clear();
            mailboxBytes = 0;
            int dropped = 0;
            // Messages accepted before the freeze win over messages that arrived while the
            // cell was frozen; only the latter may be shed at the bound.
            for (Message message : messages) {
                int bytes = message.retainedBytes();
                if (mailbox.size() >= maxMailboxSize
                        || mailboxBytes + bytes > maxMailboxBytes) {
                    dropped++;
                    continue;
                }
                mailbox.addLast(message);
                mailboxBytes += bytes;
            }
            for (Message message : late) {
                int bytes = message.retainedBytes();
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
                        "[" + ownerNode + "] restoring mailbox for " + id + " dropped " + dropped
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
            List<Message> remaining = visibleMailbox();
            mailbox.clear();
            mailboxBytes = 0;
            mailboxDepth = 0;
            mailboxVersion++;
            return remaining;
        }
    }

    /** Mailbox messages that may leave the node; queued asks are owner-local. */
    private List<Message> visibleMailbox() {
        List<Message> visible = new ArrayList<>(mailbox.size());
        for (Message message : mailbox) {
            if (!message.expectsReply()) {
                visible.add(message);
            }
        }
        return visible;
    }

    /** Copies the pending mailbox without closing the cell; used by a move before final handoff. */
    MailboxView mailboxView() {
        synchronized (mailboxLock) {
            return new MailboxView(mailboxVersion, visibleMailbox());
        }
    }

    /**
     * Removes messages the target acknowledged from a late-mailbox push and returns whatever is
     * still pending (messages that arrived while the push was in flight). The source stays open:
     * if the move fails after this point, {@link #restoreMailbox} can still unwind it.
     */
    MailboxView removeDelivered(List<Message> delivered) {
        synchronized (mailboxLock) {
            if (!delivered.isEmpty()) {
                mailbox.removeIf(message -> {
                    for (Message acknowledged : delivered) {
                        if (message == acknowledged) {
                            return true;
                        }
                    }
                    return false;
                });
                mailboxBytes = 0;
                for (Message message : mailbox) {
                    mailboxBytes += message.retainedBytes();
                }
                mailboxDepth = mailbox.size();
                mailboxVersion++;
            }
            return new MailboxView(mailboxVersion, visibleMailbox());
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
                snapshotMailbox = visibleMailbox();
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

    void restoreState(byte[] bytes) {
        synchronized (stateLock) {
            state.replaceWith(bytes);
        }
    }
}
