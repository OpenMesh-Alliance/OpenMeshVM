package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TypeEnvelopeTest {

    @Test
    void higherTypeHlcWins() {
        TypeEnvelope older = new TypeEnvelope(CrdtType.BYTES, new Hlc(1_000L, 0, "node-a"));
        TypeEnvelope newer = new TypeEnvelope(CrdtType.COUNTER, new Hlc(1_001L, 0, "node-a"));

        assertEquals(newer, older.merge(newer));
        assertEquals(newer, newer.merge(older));
    }

    @Test
    void equalHlcAndSameTypeMergeIsIdempotent() {
        TypeEnvelope envelope = new TypeEnvelope(CrdtType.SET, new Hlc(1_000L, 3, "node-a"));
        TypeEnvelope same = new TypeEnvelope(CrdtType.SET, new Hlc(1_000L, 3, "node-a"));

        assertSame(envelope, envelope.merge(envelope));
        assertEquals(envelope, envelope.merge(same));
        assertEquals(envelope, same.merge(envelope));
    }

    @Test
    void differentTypeWithEqualHlcBreaksTiesByNodeIdThroughHlc() {
        TypeEnvelope first = new TypeEnvelope(CrdtType.BYTES, new Hlc(1_000L, 2, "node-a"));
        TypeEnvelope second = new TypeEnvelope(CrdtType.SET, new Hlc(1_000L, 2, "node-b"));

        assertEquals(second, first.merge(second));
        assertEquals(second, second.merge(first));
    }

    @Test
    void olderHlcNeverOverridesTheCurrentType() {
        TypeEnvelope current = new TypeEnvelope(CrdtType.MAP, new Hlc(2_000L, 0, "node-z"));
        TypeEnvelope stale = new TypeEnvelope(CrdtType.LIST, new Hlc(1_999L, 9, "node-a"));

        assertEquals(current, current.merge(stale));
        assertEquals(current, stale.merge(current));
    }

    @Test
    void crdtTypeIdsRoundTripAndRejectUnknownValues() {
        for (CrdtType type : CrdtType.values()) {
            assertEquals(type, CrdtType.of(type.id()));
        }
        assertThrows(IllegalArgumentException.class, () -> CrdtType.of(0));
        assertThrows(IllegalArgumentException.class, () -> CrdtType.of(99));
    }
}
