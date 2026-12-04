package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.ProtocolException;
import org.openmesh.vm.transport.WireMessage;

/**
 * Round-trips and bounds checks for the store wire frames (type bytes 23-35).
 *
 * <p>The codec stays package-agnostic: HLC stamps and version vectors are carried as {@code byte[]},
 * the CRDT type / read mode / opcode as {@code int}. This test lives in the store package so it can
 * reference the package-private {@link StoreOpcode} constants.</p>
 */
class StoreCodecTest {

    private static final byte[] EMPTY = new byte[0];
    private static final byte[] KEY = {0x01, 'k', 'e', 'y'};
    private static final byte[] DELTA = {1, 2, 3, 4, 5};
    private static final byte[] HLC = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
    private static final byte[] VERSIONS = {0, 0, 0, 1, 0, 0, 0, 5};
    private static final byte[] MAX_VALUE;

    static {
        // The documented default value bound is 1 MiB; a "maximal" value exercises the codec's
        // non-trivial byte path without allocating a 16 MiB frame.
        MAX_VALUE = new byte[1 << 20];
        Arrays.fill(MAX_VALUE, (byte) 0x5a);
    }

    private static final WireMessage.StoreOpId OP_ID =
            new WireMessage.StoreOpId("a", 7L, 11L);

    @Test
    void roundTripsEveryStoreRecord() {
        List<WireMessage> messages = List.of(
                new WireMessage.StoreHello("a", 9L, 3, 1024, List.of(1, 2, 3)),
                new WireMessage.StoreOp(OP_ID, KEY, StoreOpcode.PUT, DELTA),
                new WireMessage.StoreOpAck(KEY, OP_ID, true, ""),
                new WireMessage.StoreRead(KEY, 12L, 0),
                new WireMessage.StoreReadReply(12L, true, 1, HLC, DELTA, VERSIONS, 99L),
                new WireMessage.StoreReadBatch(13L, 2, List.of(KEY, new byte[] {0x01, 'x'}), 4096),
                new WireMessage.StoreReadBatchReply(13L,
                        List.of(new WireMessage.StoreReadReply(13L, true, 1, HLC, DELTA, VERSIONS, 1L)),
                        true),
                new WireMessage.StoreShardDigest(14L, 0x1122334455667788L,
                        new long[] {1L, 2L, 3L, 4L}),
                new WireMessage.StoreKeyDigest(15L, 3, 128,
                        List.of(new WireMessage.StoreKeyDigestEntry(KEY, 5L))),
                new WireMessage.StoreState(16L, KEY, 1, HLC, DELTA, VERSIONS, 17L),
                new WireMessage.StoreStateAck(16L, KEY, VERSIONS),
                new WireMessage.StoreRangeSync(18L, 1, 0, 4, 2,
                        List.of(new WireMessage.StoreState(18L, KEY, 1, HLC, DELTA, VERSIONS, 17L))),
                new WireMessage.StoreRangeSyncAck(18L, 0, 4, 2));
        for (WireMessage message : messages) {
            WireMessage decoded = Codec.decode(Codec.encode(message));
            assertDeeplyEquals(message, decoded, message.getClass().getSimpleName());
        }
    }

    @Test
    void roundTripsEmptyAndMaximalByteArrays() {
        List<WireMessage> messages = List.of(
                new WireMessage.StoreOp(OP_ID, EMPTY, StoreOpcode.DELETE, EMPTY),
                new WireMessage.StoreOp(OP_ID, KEY, StoreOpcode.PUT, MAX_VALUE),
                new WireMessage.StoreReadReply(1L, false, 1, EMPTY, EMPTY, EMPTY, 0L),
                new WireMessage.StoreReadReply(2L, true, 2, HLC, MAX_VALUE, VERSIONS, Long.MAX_VALUE),
                new WireMessage.StoreState(3L, EMPTY, 1, EMPTY, EMPTY, EMPTY, 0L),
                new WireMessage.StoreState(4L, KEY, 1, HLC, MAX_VALUE, VERSIONS, Long.MAX_VALUE));
        for (WireMessage message : messages) {
            WireMessage decoded = Codec.decode(Codec.encode(message));
            assertDeeplyEquals(message, decoded, message.getClass().getSimpleName());
        }
    }

    @Test
    void roundTripsEmptyLists() {
        List<WireMessage> messages = List.of(
                new WireMessage.StoreHello("a", 1L, 3, 1024, List.of()),
                new WireMessage.StoreReadBatch(1L, 0, List.of(), 0),
                new WireMessage.StoreReadBatchReply(1L, List.of(), false),
                new WireMessage.StoreShardDigest(1L, 0L, new long[0]),
                new WireMessage.StoreKeyDigest(1L, 0, 0, List.of()),
                new WireMessage.StoreRangeSync(1L, 1, 0, 0, 0, List.of()));
        for (WireMessage message : messages) {
            WireMessage decoded = Codec.decode(Codec.encode(message));
            assertDeeplyEquals(message, decoded, message.getClass().getSimpleName());
        }
    }

    @Test
    void roundTripsAllOpcodes() {
        int[] opcodes = {StoreOpcode.PUT, StoreOpcode.DELETE, StoreOpcode.INCR, StoreOpcode.SET_ADD,
                StoreOpcode.SET_REMOVE, StoreOpcode.EXPIRE, StoreOpcode.PERSIST};
        for (int opcode : opcodes) {
            WireMessage message = new WireMessage.StoreOp(OP_ID, KEY, opcode, DELTA);
            WireMessage decoded = Codec.decode(Codec.encode(message));
            assertDeeplyEquals(message, decoded, "StoreOp(opcode=" + opcode + ")");
        }
    }

    @Test
    void roundTripsMultiEntryRangeSyncAndBatchReply() {
        List<WireMessage.StoreState> states = List.of(
                new WireMessage.StoreState(1L, KEY, 1, HLC, DELTA, VERSIONS, 0L),
                new WireMessage.StoreState(1L, new byte[] {0x01, 'b'}, 2, HLC, MAX_VALUE, VERSIONS, 5L),
                new WireMessage.StoreState(1L, EMPTY, 3, EMPTY, EMPTY, EMPTY, Long.MAX_VALUE));
        WireMessage rangeSync = new WireMessage.StoreRangeSync(1L, 2, 0, 4, 3, states);
        assertDeeplyEquals(rangeSync, Codec.decode(Codec.encode(rangeSync)), "StoreRangeSync");

        List<WireMessage.StoreReadReply> replies = List.of(
                new WireMessage.StoreReadReply(1L, true, 1, HLC, DELTA, VERSIONS, 0L),
                new WireMessage.StoreReadReply(1L, false, 0, EMPTY, EMPTY, EMPTY, 0L),
                new WireMessage.StoreReadReply(1L, true, 3, HLC, MAX_VALUE, VERSIONS, 7L));
        WireMessage batchReply = new WireMessage.StoreReadBatchReply(1L, replies, true);
        assertDeeplyEquals(batchReply, Codec.decode(Codec.encode(batchReply)), "StoreReadBatchReply");
    }

    @Test
    void unknownTypeStillDecodesToUnknown() {
        assertEquals(new WireMessage.Unknown(99), Codec.decode(new byte[] {99}));
        assertEquals(new WireMessage.Unknown(40), Codec.decode(new byte[] {40}));
        assertThrows(ProtocolException.class, () -> Codec.encode(new WireMessage.Unknown(99)));
    }

    @Test
    void rejectsTruncatedFrames() {
        // STORE_HELLO with no field bytes at all.
        assertThrows(ProtocolException.class, () -> Codec.decode(new byte[] {STORE_HELLO}));
        // STORE_READ_BATCH with only 3 of the 8 requestId bytes.
        assertThrows(ProtocolException.class, () -> Codec.decode(new byte[] {24, 0, 0, 0}));
    }

    @Test
    void rejectsNegativeCounts() {
        // STORE_READ_BATCH: requestId, mode, then a negative key count (a bytes-list).
        assertThrows(ProtocolException.class, () -> Codec.decode(batchWithKeyCount(-1)));
        // STORE_HELLO: a negative codec id count (an int-list).
        assertThrows(ProtocolException.class, () -> Codec.decode(storeHelloWithCodecCount(-1)));
        // STORE_SHARD_DIGEST: a negative shard-hash count (a long array).
        assertThrows(ProtocolException.class, () -> Codec.decode(shardDigestWithHashCount(-1)));
    }

    @Test
    void rejectsOversizedCounts() {
        // A key count that exceeds the 1_000_000 hard cap even though it fits the payload bound.
        assertThrows(ProtocolException.class, () -> Codec.decode(batchWithKeyCount(1_000_001)));
        // A count within the hard cap but larger than the remaining payload can contain.
        assertThrows(ProtocolException.class, () -> Codec.decode(batchWithKeyCount(1000)));
    }

    @Test
    void rejectsTrailingBytes() {
        byte[] encoded = Codec.encode(new WireMessage.StoreHello("a", 1L, 3, 1024, List.of()));
        byte[] withTail = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(ProtocolException.class, () -> Codec.decode(withTail));
    }

    @Test
    void rejectsNestedRecordsAsStandaloneFrames() {
        assertThrows(ProtocolException.class, () -> Codec.encode(OP_ID));
        assertThrows(ProtocolException.class,
                () -> Codec.encode(new WireMessage.StoreKeyDigestEntry(KEY, 1L)));
    }

    private static final int STORE_HELLO = 23;

    /** Builds a STORE_READ_BATCH frame with a fixed requestId/mode and the given key count. */
    private static byte[] batchWithKeyCount(int count) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(28);
        out.writeLong(1L);
        out.writeInt(0);
        out.writeInt(count);
        out.flush();
        return bytes.toByteArray();
    }

    /** Builds a STORE_HELLO frame with a fixed nodeId/epoch/factors and the given codec count. */
    private static byte[] storeHelloWithCodecCount(int count) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(23);
        out.writeInt(1);
        out.writeByte('a');
        out.writeLong(9L);
        out.writeInt(3);
        out.writeInt(1024);
        out.writeInt(count);
        out.flush();
        return bytes.toByteArray();
    }

    /** Builds a STORE_SHARD_DIGEST frame with a fixed syncId/rootHash and the given hash count. */
    private static byte[] shardDigestWithHashCount(int count) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(30);
        out.writeLong(1L);
        out.writeLong(2L);
        out.writeInt(count);
        out.flush();
        return bytes.toByteArray();
    }

    private static void assertDeeplyEquals(Object expected, Object actual, String path) {
        if (expected instanceof byte[] expectedBytes) {
            assertArrayEquals(expectedBytes, (byte[]) actual, path);
            return;
        }
        if (expected instanceof long[] expectedLongs) {
            assertArrayEquals(expectedLongs, (long[]) actual, path);
            return;
        }
        if (expected instanceof List<?> expectedList) {
            List<?> actualList = (List<?>) actual;
            assertEquals(expectedList.size(), actualList.size(), path + ".size");
            for (int i = 0; i < expectedList.size(); i++) {
                assertDeeplyEquals(expectedList.get(i), actualList.get(i), path + "[" + i + "]");
            }
            return;
        }
        if (expected != null && expected.getClass().isRecord()) {
            assertEquals(expected.getClass(), actual.getClass(), path + ".type");
            for (RecordComponent component : expected.getClass().getRecordComponents()) {
                try {
                    assertDeeplyEquals(component.getAccessor().invoke(expected),
                            component.getAccessor().invoke(actual), path + "." + component.getName());
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError("cannot read record component", e);
                }
            }
            return;
        }
        assertEquals(expected, actual, path);
    }
}
