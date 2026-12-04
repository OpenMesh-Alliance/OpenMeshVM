package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import org.openmesh.vm.transport.WireMessage;

/**
 * The private, self-describing entry-state envelope carried in a {@code StoreState}'s state bytes
 * and in the internal {@code APPLY_STATE} op body. It wraps the raw CRDT state with the metadata
 * the wire {@code StoreState} frame cannot carry: the key-level tombstone flag and its liveness
 * stamp, and the deadline HLC.
 *
 * <p><strong>State envelope</strong> (the {@code StoreState.state} bytes; also the "state" portion
 * of the {@code APPLY_STATE} body):</p>
 *
 * <pre>
 *   int    magic        = 0x534E5631 ("SNV1")
 *   int    stateLen
 *   byte[] state        raw LwwRegister/PnCounter/OrSet bytes (empty if none)
 *   byte   deleted      0 or 1
 *   int    tombstoneHlcLen
 *   byte[] tombstoneHlc encoded {@link Hlc} liveness stamp (0-length when unknown/legacy)
 *   int    deadlineHlcLen
 *   byte[] deadlineHlc  encoded {@link Hlc} (0-length when never decided/unknown)
 * </pre>
 *
 * <p><strong>APPLY_STATE body</strong> ({@code StoreOp.delta} for {@code StoreOpcode#APPLY_STATE}):
 * {@code type (int)} + length-prefixed {@code typeHlc} + length-prefixed state envelope +
 * length-prefixed {@code versions} + {@code deadlineMillis (long)}. A body whose {@code type} is 0
 * means "absent key" (a no-op apply); the receiver acks without merging.</p>
 *
 * <p>A {@code StoreState} whose state bytes do not begin with {@link #MAGIC} is a legacy/absent
 * snapshot: it is decoded as raw CRDT state with no tombstone or deadline metadata, and a merge
 * treats the unknown metadata conservatively (it never clears a local tombstone or deadline).</p>
 */
final class EntryState {

    /** Magic prefix of the state envelope: ASCII "SNV1". */
    static final int MAGIC = 0x534E5631;

    private static final byte[] EMPTY = new byte[0];

    final int type;
    final byte[] typeHlc;
    final byte[] state;
    final byte[] versions;
    final long deadlineMillis;
    final byte[] deadlineHlc;   // encoded Hlc, or null when unknown
    final boolean deleted;
    final byte[] tombstoneHlc;  // encoded liveness stamp, or null when unknown

    EntryState(int type, byte[] typeHlc, byte[] state, byte[] versions, long deadlineMillis,
            byte[] deadlineHlc, boolean deleted, byte[] tombstoneHlc) {
        this.type = type;
        this.typeHlc = Objects.requireNonNull(typeHlc, "typeHlc");
        this.state = Objects.requireNonNull(state, "state");
        this.versions = Objects.requireNonNull(versions, "versions");
        this.deadlineMillis = deadlineMillis;
        this.deadlineHlc = deadlineHlc;
        this.deleted = deleted;
        this.tombstoneHlc = tombstoneHlc;
    }

    /** Snapshots a {@link StoreEntry}. The liveness stamp is always present. */
    static EntryState snapshot(StoreEntry entry) {
        return new EntryState(
                entry.type().id(),
                entry.typeHlc().encode(),
                entry.state() == null ? EMPTY : entry.state().toByteArray(),
                entry.versions().encode(),
                entry.deadlineMillis(),
                entry.deadlineHlc() == null ? null : entry.deadlineHlc().encode(),
                entry.deleted(),
                entry.tombstoneHlc().encode());
    }

    /** Encodes the full {@code APPLY_STATE} body. */
    byte[] encodeBody() {
        byte[] envelope = encodeEnvelope();
        int size = Integer.BYTES + intBytes(typeHlc) + intBytes(envelope) + intBytes(versions)
                + Long.BYTES;
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(type);
        putBytes(buffer, typeHlc);
        putBytes(buffer, envelope);
        putBytes(buffer, versions);
        buffer.putLong(deadlineMillis);
        return buffer.array();
    }

    /** Decodes an {@code APPLY_STATE} body. A {@code type} of 0 means "absent key". */
    static EntryState decodeBody(byte[] body) {
        ByteBuffer buffer = ByteBuffer.wrap(body);
        int type = buffer.getInt();
        if (type == 0) {
            return absent();
        }
        byte[] typeHlc = readBytes(buffer);
        byte[] envelope = readBytes(buffer);
        byte[] versions = readBytes(buffer);
        long deadlineMillis = buffer.getLong();
        StateMeta meta = decodeEnvelope(envelope);
        return new EntryState(type, typeHlc, meta.state(), versions, deadlineMillis,
                meta.deadlineHlc(), meta.deleted(), meta.tombstoneHlc());
    }

    /** The absent/no-op marker: a body whose leading {@code type} is 0 (the 4-byte {@code ABSENT_BODY}). */
    private static EntryState absent() {
        return new EntryState(0, EMPTY, EMPTY, EMPTY, StoreEntry.NO_DEADLINE, null, false, null);
    }

    /** Encodes the state envelope carried in {@code StoreState.state}. */
    byte[] encodeEnvelope() {
        int size = Integer.BYTES + intBytes(state) + 1 + intBytes(tombstoneHlc) + intBytes(deadlineHlc);
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(MAGIC);
        putBytes(buffer, state);
        buffer.put((byte) (deleted ? 1 : 0));
        putBytes(buffer, tombstoneHlc);
        putBytes(buffer, deadlineHlc);
        return buffer.array();
    }

    /** Builds the {@link WireMessage.StoreState} that represents this entry. */
    WireMessage.StoreState toStoreState(long syncId, byte[] key) {
        return new WireMessage.StoreState(syncId, key, type, typeHlc, encodeEnvelope(), versions,
                deadlineMillis);
    }

    /**
     * Decodes a {@link WireMessage.StoreState}. A state that does not carry the envelope magic is
     * treated as legacy raw CRDT state with no tombstone/deadline metadata ({@code tombstoneHlc}
     * and {@code deadlineHlc} are {@code null}, so a merge is conservative).
     */
    static EntryState fromStoreState(WireMessage.StoreState s) {
        StateMeta meta = decodeEnvelope(s.state());
        return new EntryState(s.type(), s.typeHlc(), meta.state(), s.versions(), s.deadline(),
                meta.deadlineHlc(), meta.deleted(), meta.tombstoneHlc());
    }

    /**
     * Pure, commutative, idempotent merge of two entry states, either of which may be {@code null}
     * for an absent key. The type envelope resolves by the higher {@code typeHlc}, the CRDT state
     * merges per type, the version vectors merge per-origin, and the tombstone and deadline
     * resolve by their HLC stamps — the same rules {@link KeyspaceBackend#mergeEntry} applies to
     * the keyspace, without touching any entry.
     */
    static EntryState merge(EntryState a, EntryState b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        CrdtType aType = CrdtType.of(a.type);
        CrdtType bType = CrdtType.of(b.type);
        Hlc aTypeHlc = Hlc.decode(a.typeHlc);
        Hlc bTypeHlc = Hlc.decode(b.typeHlc);

        int type;
        byte[] typeHlc;
        byte[] state;
        if (aType == bType) {
            type = a.type;
            typeHlc = aTypeHlc.compareTo(bTypeHlc) >= 0 ? a.typeHlc : b.typeHlc;
            state = mergeState(aType, a.state, b.state);
        } else if (aTypeHlc.compareTo(bTypeHlc) >= 0) {
            type = a.type;
            typeHlc = a.typeHlc;
            state = a.state;
        } else {
            type = b.type;
            typeHlc = b.typeHlc;
            state = b.state;
        }

        byte[] versions = VersionVector.decode(a.versions)
                .merge(VersionVector.decode(b.versions)).encode();

        boolean deleted;
        byte[] tombstoneHlc;
        Hlc aTomb = a.tombstoneHlc == null ? null : Hlc.decode(a.tombstoneHlc);
        Hlc bTomb = b.tombstoneHlc == null ? null : Hlc.decode(b.tombstoneHlc);
        if (aTomb == null) {
            deleted = b.deleted;
            tombstoneHlc = b.tombstoneHlc;
        } else if (bTomb == null) {
            deleted = a.deleted;
            tombstoneHlc = a.tombstoneHlc;
        } else if (bTomb.compareTo(aTomb) > 0) {
            deleted = b.deleted;
            tombstoneHlc = b.tombstoneHlc;
        } else {
            deleted = a.deleted;
            tombstoneHlc = a.tombstoneHlc;
        }

        long deadline;
        byte[] deadlineHlc;
        Hlc aDead = a.deadlineHlc == null ? null : Hlc.decode(a.deadlineHlc);
        Hlc bDead = b.deadlineHlc == null ? null : Hlc.decode(b.deadlineHlc);
        if (aDead == null) {
            deadline = b.deadlineMillis;
            deadlineHlc = b.deadlineHlc;
        } else if (bDead == null) {
            deadline = a.deadlineMillis;
            deadlineHlc = a.deadlineHlc;
        } else if (bDead.compareTo(aDead) > 0) {
            deadline = b.deadlineMillis;
            deadlineHlc = b.deadlineHlc;
        } else {
            deadline = a.deadlineMillis;
            deadlineHlc = a.deadlineHlc;
        }

        return new EntryState(type, typeHlc, state, versions, deadline, deadlineHlc, deleted,
                tombstoneHlc);
    }

    /**
     * Returns whether {@code a} and {@code b} carry identical content (used to decide whether a
     * read-merger must repair a replica). Two {@code null} (absent) states are equal; a null and
     * a non-null state are not.
     */
    static boolean sameContent(EntryState a, EntryState b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.type == b.type
                && Arrays.equals(a.typeHlc, b.typeHlc)
                && Arrays.equals(a.state, b.state)
                && Arrays.equals(a.versions, b.versions)
                && a.deadlineMillis == b.deadlineMillis
                && sameBytes(a.deadlineHlc, b.deadlineHlc)
                && a.deleted == b.deleted
                && sameBytes(a.tombstoneHlc, b.tombstoneHlc);
    }

    /** Merges raw CRDT state bytes for one type, treating an empty side as absent. */
    private static byte[] mergeState(CrdtType type, byte[] aState, byte[] bState) {
        if (aState.length == 0) {
            return bState;
        }
        if (bState.length == 0) {
            return aState;
        }
        switch (type) {
            case BYTES -> {
                LwwRegister.Value merged = LwwRegister.merge(LwwRegister.decode(aState),
                        LwwRegister.decode(bState));
                return LwwRegister.encode(merged);
            }
            case COUNTER -> {
                return PnCounter.decode(aState).merge(PnCounter.decode(bState)).encode();
            }
            case SET -> {
                return OrSet.decode(aState).merge(OrSet.decode(bState)).encode();
            }
            default -> throw new UnsupportedOperationException(
                    "collection entry merge is not supported at key level: " + type);
        }
    }

    private static boolean sameBytes(byte[] a, byte[] b) {
        return a == null ? b == null : Arrays.equals(a, b);
    }

    private static StateMeta decodeEnvelope(byte[] envelope) {
        if (envelope.length < Integer.BYTES) {
            // Too short to be an envelope: legacy raw CRDT state, unknown metadata.
            return new StateMeta(envelope, false, null, null);
        }
        ByteBuffer buffer = ByteBuffer.wrap(envelope);
        int magic = buffer.getInt();
        if (magic != MAGIC) {
            // Legacy raw CRDT state: no metadata, unknown liveness/deadline.
            return new StateMeta(envelope, false, null, null);
        }
        byte[] state = readBytes(buffer);
        boolean deleted = buffer.get() == 1;
        byte[] tombstoneHlc = readNullableBytes(buffer);
        byte[] deadlineHlc = readNullableBytes(buffer);
        return new StateMeta(state, deleted, tombstoneHlc, deadlineHlc);
    }

    private record StateMeta(byte[] state, boolean deleted, byte[] tombstoneHlc,
            byte[] deadlineHlc) {
    }

    private static int intBytes(byte[] bytes) {
        return Integer.BYTES + (bytes == null ? 0 : bytes.length);
    }

    private static void putBytes(ByteBuffer buffer, byte[] bytes) {
        if (bytes == null) {
            buffer.putInt(0);
            return;
        }
        buffer.putInt(bytes.length);
        buffer.put(bytes);
    }

    private static byte[] readBytes(ByteBuffer buffer) {
        int length = buffer.getInt();
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return bytes;
    }

    /** Reads a length-prefixed byte array, mapping a 0 length back to {@code null}. */
    private static byte[] readNullableBytes(ByteBuffer buffer) {
        int length = buffer.getInt();
        if (length == 0) {
            return null;
        }
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return bytes;
    }
}
