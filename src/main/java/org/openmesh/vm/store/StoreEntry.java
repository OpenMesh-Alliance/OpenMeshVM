package org.openmesh.vm.store;

import java.util.Objects;

/**
 * One key's entry in the keyspace: the CRDT type envelope, off-heap state, version vector,
 * deadline register, and key-level tombstone.
 *
 * <p>The key, type, and type stamp are fixed for the entry's life; the state, version vector,
 * deadline, and tombstone are mutable. The state is {@code null} until the first
 * {@link #replaceState}; once set it lives off-heap in a buffer leased from the allocator.
 * {@link #replaceState} moves the state to a larger size class when it outgrows the current
 * buffer and frees the old one. {@link #retainedBytes()} reports the off-heap bytes this entry
 * currently holds (the state buffer's capacity).</p>
 *
 * <p>The tombstone is key-level and orthogonal to the type and state. Its flag and stamp form a
 * last-writer-wins register: {@link #markDeleted} flags the key as deleted at a stamp while the
 * type and state remain as history, and {@link #markLive} clears it at a (newer) stamp. The stamp
 * is always non-null once the entry exists — it is the entry's <em>liveness stamp</em>, initialized
 * to the creation {@code typeHlc} and advanced by every delete and recreate — so a merge can
 * resolve a concurrent delete against a recreate by HLC. Reads treat a tombstoned entry as
 * absent.</p>
 */
final class StoreEntry {

    /** Sentinel for "no deadline": the entry never expires. */
    static final long NO_DEADLINE = -1L;

    private final ByteKey key;
    private final CrdtType type;
    private final Hlc typeHlc;
    private OffHeapBuffer state;
    private VersionVector versions;
    private long deadlineMillis;
    private Hlc deadlineHlc;
    private boolean deleted;
    private Hlc tombstoneHlc;

    StoreEntry(ByteKey key, CrdtType type, Hlc typeHlc) {
        this.key = Objects.requireNonNull(key, "key");
        this.type = Objects.requireNonNull(type, "type");
        this.typeHlc = Objects.requireNonNull(typeHlc, "typeHlc");
        this.versions = VersionVector.empty();
        this.deadlineMillis = NO_DEADLINE;
        this.tombstoneHlc = typeHlc; // live as of creation
    }

    ByteKey key() {
        return key;
    }

    CrdtType type() {
        return type;
    }

    Hlc typeHlc() {
        return typeHlc;
    }

    /** Returns the off-heap state buffer, or {@code null} before the first write. */
    OffHeapBuffer state() {
        return state;
    }

    VersionVector versions() {
        return versions;
    }

    /** Returns the expiry deadline in epoch millis, or {@link #NO_DEADLINE} if none. */
    long deadlineMillis() {
        return deadlineMillis;
    }

    /** Returns the stamp of the deadline, or {@code null} when there is no deadline. */
    Hlc deadlineHlc() {
        return deadlineHlc;
    }

    /** Returns whether the key is tombstoned (deleted) and therefore reads as absent. */
    boolean deleted() {
        return deleted;
    }

    /** Returns the liveness stamp (the last delete-or-recreate HLC), never null after creation. */
    Hlc tombstoneHlc() {
        return tombstoneHlc;
    }

    /** Marks the key as deleted at the given stamp, retaining the type and state as history. */
    void markDeleted(Hlc tombstoneHlc) {
        this.deleted = true;
        this.tombstoneHlc = Objects.requireNonNull(tombstoneHlc, "tombstoneHlc");
    }

    /** Marks the key as live again at the given stamp, which must beat any prior delete. */
    void markLive(Hlc tombstoneHlc) {
        this.deleted = false;
        this.tombstoneHlc = Objects.requireNonNull(tombstoneHlc, "tombstoneHlc");
    }

    /**
     * Replaces the state bytes, allocating a larger size class from {@code allocator} when the
     * bytes no longer fit and freeing the previous buffer.
     */
    void replaceState(byte[] stateBytes, StoreAllocator allocator) {
        Objects.requireNonNull(stateBytes, "stateBytes");
        Objects.requireNonNull(allocator, "allocator");
        OffHeapBuffer current = state;
        if (current == null || stateBytes.length > current.capacity()) {
            OffHeapBuffer next = allocator.allocate(stateBytes.length);
            next.replaceWith(stateBytes);
            if (current != null) {
                allocator.free(current);
            }
            state = next;
        } else {
            current.replaceWith(stateBytes);
        }
    }

    /** Returns the off-heap bytes retained by this entry's state, or 0 before the first write. */
    long retainedBytes() {
        return state == null ? 0L : state.capacity();
    }

    void versions(VersionVector versions) {
        this.versions = Objects.requireNonNull(versions, "versions");
    }

    void deadline(long deadlineMillis, Hlc deadlineHlc) {
        this.deadlineMillis = deadlineMillis;
        this.deadlineHlc = deadlineHlc;
    }
}
