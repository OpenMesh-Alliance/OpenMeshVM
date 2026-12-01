package org.openmesh.vm.store;

import java.util.Objects;

/**
 * Last-writer-wins type envelope carried by every store entry.
 *
 * <p>A merge keeps the higher {@link Hlc} and discards the loser, including the loser's state.
 * Because the clock's node id is part of the comparison, two writes with the same physical time
 * and logical counter still resolve the same way on every replica. An exact tie (same node id,
 * physical time and logical counter) keeps the receiver; one clock cannot produce two different
 * types for the same stamp.</p>
 */
record TypeEnvelope(CrdtType type, Hlc hlc) {

    TypeEnvelope {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(hlc, "hlc");
    }

    /** Returns the envelope with the later stamp. */
    TypeEnvelope merge(TypeEnvelope other) {
        Objects.requireNonNull(other, "other");
        return other.hlc.compareTo(hlc) > 0 ? other : this;
    }
}
