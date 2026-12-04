package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.WireMessage;

/**
 * Deduplication of retried, origin-stamped ops. The {@link KeyspaceBackend} applies an op at most
 * once: the entry's {@link VersionVector} is the authoritative sequence check, backed by a bounded
 * {@link DeltaLog}. A retried {@code INCR}/{@code SET_ADD}/{@code PUT} with the same
 * {@code StoreOpId} is a no-op, a new op id applies again, and the dedupe window is bounded.
 */
class DedupeTest {

    private static StoreOptions options() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    private static KeyspaceBackend backend() {
        return new KeyspaceBackend("applier", 42L, options(), System::currentTimeMillis);
    }

    @Test
    void incrRetriedThreeTimesIncrementsExactlyOnce() {
        KeyspaceBackend backend = backend();
        WireMessage.StoreOpId opId = new WireMessage.StoreOpId("accepting", 7L, 11L);

        assertTrue(backend.apply(bytes("c"), opId, StoreOpcode.INCR, longBytes(3)),
                "first apply is new");
        assertFalse(backend.apply(bytes("c"), opId, StoreOpcode.INCR, longBytes(3)),
                "first retry is a duplicate");
        assertFalse(backend.apply(bytes("c"), opId, StoreOpcode.INCR, longBytes(3)),
                "second retry is a duplicate");

        assertEquals(3L, backend.getCounter(bytes("c")));
    }

    @Test
    void retriedSaddAddsTheMemberOnce() {
        KeyspaceBackend backend = backend();
        WireMessage.StoreOpId opId = new WireMessage.StoreOpId("accepting", 7L, 11L);

        assertTrue(backend.apply(bytes("s"), opId, StoreOpcode.SET_ADD, bytes("m")));
        assertFalse(backend.apply(bytes("s"), opId, StoreOpcode.SET_ADD, bytes("m")));

        List<byte[]> members = backend.members(bytes("s"));
        assertEquals(1, members.size());
        assertArrayEquals(bytes("m"), members.get(0));
    }

    @Test
    void retriedPutIsIdempotent() {
        KeyspaceBackend backend = backend();
        WireMessage.StoreOpId opId = new WireMessage.StoreOpId("accepting", 7L, 11L);

        assertTrue(backend.apply(bytes("k"), opId, StoreOpcode.PUT, bytes("v1")));
        assertFalse(backend.apply(bytes("k"), opId, StoreOpcode.PUT, bytes("v1")));

        assertArrayEquals(bytes("v1"), backend.get(bytes("k")));
    }

    @Test
    void aNewOpIdAppliesAgain() {
        KeyspaceBackend backend = backend();
        WireMessage.StoreOpId first = new WireMessage.StoreOpId("accepting", 7L, 11L);
        WireMessage.StoreOpId second = new WireMessage.StoreOpId("accepting", 7L, 12L);

        assertTrue(backend.apply(bytes("c"), first, StoreOpcode.INCR, longBytes(5)));
        assertFalse(backend.apply(bytes("c"), first, StoreOpcode.INCR, longBytes(5)));
        assertTrue(backend.apply(bytes("c"), second, StoreOpcode.INCR, longBytes(5)));

        assertEquals(10L, backend.getCounter(bytes("c")));
    }

    @Test
    void aRetryOnAnotherReplicaCannotAddASecondDot() {
        // Two replicas both apply the same forwarded op; merging their state must not double the
        // counter because the dot is stamped with the op's origin, not the applier's id.
        KeyspaceBackend replica1 = backend();
        KeyspaceBackend replica2 = backend();
        WireMessage.StoreOpId opId = new WireMessage.StoreOpId("accepting", 7L, 11L);

        replica1.apply(bytes("c"), opId, StoreOpcode.INCR, longBytes(7));
        replica2.apply(bytes("c"), opId, StoreOpcode.INCR, longBytes(7));

        WireMessage.StoreState state = replica1.snapshot(bytes("c"));
        replica2.merge(state);

        assertEquals(7L, replica2.getCounter(bytes("c")), "the retried dot must not double-count");
    }

    @Test
    void theDedupeWindowIsBounded() {
        DeltaLog log = new DeltaLog(2);
        assertTrue(log.apply(new WireMessage.StoreOpId("n", 1L, 1L)));
        assertTrue(log.apply(new WireMessage.StoreOpId("n", 1L, 2L)));
        assertTrue(log.apply(new WireMessage.StoreOpId("n", 1L, 3L)), "evicts seq 1");

        assertTrue(log.apply(new WireMessage.StoreOpId("n", 1L, 1L)),
                "seq 1 was evicted, so it applies again");
        assertFalse(log.apply(new WireMessage.StoreOpId("n", 1L, 3L)),
                "seq 3 is still within the window");
    }
}
