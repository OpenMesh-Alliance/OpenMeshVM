package org.openmesh.vm.store;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import org.openmesh.vm.transport.WireMessage;

/**
 * Deterministic 64-bit hashing of store state for anti-entropy digests.
 *
 * <p>The unit is one entry's full {@link EntryState}, hashed over the exact fields
 * {@link EntryState#sameContent} compares — the type envelope, CRDT state bytes, version vector,
 * deadline, deadline stamp, and the key-level tombstone flag and its liveness stamp. Two replicas
 * that hold merge-identical entries therefore hash identically, while any difference (a lost
 * delta, a tombstone vs. a live value, a version-vector gap) changes the hash. A shard hash
 * combines its keys' state hashes with the key bytes themselves, and a root hash combines every
 * per-shard hash, so a key missing on one side changes the shard hash as surely as a differing
 * value.</p>
 *
 * <p>The tombstone flag and liveness stamp are <em>required</em> inputs: a deleted key keeps its
 * last value bytes, so hashing state alone could not tell a tombstone from a live entry and a
 * delete would never be repaired.</p>
 */
final class StoreDigest {

    private StoreDigest() {
    }

    /**
     * Returns the state hash of {@code state}, or {@code 0} for an absent key. {@code 0} is the
     * "absent" hash by convention: an empty key digest never carries an explicit absent entry.
     */
    static long stateHash(EntryState state) {
        if (state == null) {
            return 0L;
        }
        int size = Integer.BYTES
                + intBytes(state.typeHlc)
                + intBytes(state.state)
                + intBytes(state.versions)
                + Long.BYTES
                + intBytes(state.deadlineHlc)
                + 1
                + intBytes(state.tombstoneHlc);
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(state.type);
        putBytes(buffer, state.typeHlc);
        putBytes(buffer, state.state);
        putBytes(buffer, state.versions);
        buffer.putLong(state.deadlineMillis);
        putBytes(buffer, state.deadlineHlc);
        buffer.put((byte) (state.deleted ? 1 : 0));
        putBytes(buffer, state.tombstoneHlc);
        return Hashes.hash64(buffer.array());
    }

    /**
     * Returns the shard hash of {@code entries}, a list of {@code (key, stateHash)} pairs. The
     * hash covers each key's bytes <em>and</em> state hash in unsigned key order, so both a
     * differing value and a key present on only one side change the shard hash. The caller is
     * responsible for supplying the entries in a stable, deterministic order (the shard scan
     * already sorts by unsigned key bytes).
     */
    static long shardHash(List<WireMessage.StoreKeyDigestEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        int size = Integer.BYTES; // entry count, so an empty shard differs from a missing one
        for (WireMessage.StoreKeyDigestEntry entry : entries) {
            size += Integer.BYTES + entry.key().length + Long.BYTES;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(entries.size());
        for (WireMessage.StoreKeyDigestEntry entry : entries) {
            putBytes(buffer, entry.key());
            buffer.putLong(entry.stateHash());
        }
        return Hashes.hash64(buffer.array());
    }

    /**
     * Combines the per-shard hashes of {@code shardHashes} (indexed by shard) into one root hash.
     * Non-replica shards are {@code 0}, so they do not affect the root.
     */
    static long rootHash(long[] shardHashes) {
        Objects.requireNonNull(shardHashes, "shardHashes");
        ByteBuffer buffer = ByteBuffer.allocate(Long.BYTES * shardHashes.length);
        for (long hash : shardHashes) {
            buffer.putLong(hash);
        }
        return Hashes.hash64(buffer.array());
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
}
