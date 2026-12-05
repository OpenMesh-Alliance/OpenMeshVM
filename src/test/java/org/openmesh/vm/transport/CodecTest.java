package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class CodecTest {

    private static final ActorId ACTOR = ActorId.of("counter-1");
    private static final List<Message> MAILBOX =
            List.of(new Message(7L, "a", new byte[] {1, 2, 3}),
                    new Message(8L, "b", new byte[0]));

    @Test
    void roundTripsEveryMessageType() {
        List<WireMessage> messages = List.of(
                new WireMessage.Hello("a", Codec.PROTOCOL_VERSION),
                new WireMessage.Heartbeat("a", 4L),
                new WireMessage.Leave("a", 0),
                new WireMessage.Placement(ACTOR, "b", 3L, true, "counter", 4096, false),
                new WireMessage.Placement(ACTOR, "b", 4L, true, "counter", 4096, true),
                new WireMessage.Tell(ACTOR, 42L, new byte[] {9, 8, 7}),
                new WireMessage.TellAck(ACTOR, 42L),
                new WireMessage.StateSync(ACTOR, "a", 3L, true, "counter", 4096, 11L, true, 4L,
                        new byte[] {4, 5}, MAILBOX, 0L),
                new WireMessage.StateAck(ACTOR, 11L),
                new WireMessage.Transfer(ACTOR, 12L, true, "counter", 4096, 11L,
                        new byte[] {4, 5}, MAILBOX),
                new WireMessage.TransferAck(ACTOR, 12L),
                new WireMessage.MailboxPush(ACTOR, 12L, 7L, MAILBOX),
                new WireMessage.MailboxPushAck(ACTOR, 12L, 7L),
                new WireMessage.Move(ACTOR, "b", 55L),
                new WireMessage.MoveReply(55L, false, "not owner"),
                new WireMessage.Query(ACTOR, 56L),
                new WireMessage.QueryReply(56L, true, ACTOR, "b", 3L, 11L, new byte[] {4, 5}, 2),
                new WireMessage.Flush(ACTOR, 57L),
                new WireMessage.FlushReply(57L, true, 11L, ""),
                new WireMessage.Ask(ACTOR, 58L, new byte[] {6}),
                new WireMessage.AskReply(58L, true, "b", 3L, new byte[] {7}, ""),
                new WireMessage.AskReply(59L, false, "", 0L, new byte[0], "failed"),
                new WireMessage.Delete(ACTOR, 60L),
                new WireMessage.DeleteReply(60L, true, ""),
                new WireMessage.HealthRequest(61L, "b"),
                new WireMessage.HealthReply(61L, false, "b", "boom", null));
        for (WireMessage message : messages) {
            WireMessage decoded = Codec.decode(Codec.encode(message));
            assertDeeplyEquals(message, decoded, message.getClass().getSimpleName());
        }
    }

    @Test
    void representsUnknownTypeByteForForwardCompatibility() {
        assertEquals(new WireMessage.Unknown(99), Codec.decode(new byte[] {99}));
        assertThrows(ProtocolException.class,
                () -> Codec.encode(new WireMessage.Unknown(99)));
    }

    @Test
    void rejectsTrailingBytes() {
        byte[] encoded = Codec.encode(new WireMessage.Hello("a"));
        byte[] withTail = new byte[encoded.length + 1];
        System.arraycopy(encoded, 0, withTail, 0, encoded.length);
        assertThrows(ProtocolException.class, () -> Codec.decode(withTail));
    }

    @Test
    void rejectsMailboxCountBeyondTheRemainingPayload() {
        // MAILBOX_PUSH, actor "a", epoch 1, count 1_000_000, no entries.
        byte[] payload = new byte[] {
                11,
                0, 0, 0, 1, 'a',
                0, 0, 0, 0, 0, 0, 0, 1,
                0, 15, 66, 64
        };
        assertThrows(ProtocolException.class, () -> Codec.decode(payload));
    }

    @Test
    void rejectsNegativeLengths() {
        // type TELL + actor string length -1
        byte[] broken = {5, 0, 0, 0, -1};
        assertThrows(ProtocolException.class, () -> Codec.decode(broken));
    }

    @Test
    void roundTripsHealthRequestAndReplyWithoutStore() throws Exception {
        WireMessage.HealthRequest request = new WireMessage.HealthRequest(7L, "b");
        assertEquals(request, Codec.decode(Codec.encode(request)));

        WireMessage.WireHealth health = new WireMessage.WireHealth("b", true, false,
                3, 1, 0, 2, 1, 1, List.of("c"), 1200L, 4, 300L, 2, 0, 9, 1, 40L,
                0, 1, 12, 5, 6L, 7L, 8L, 9L, 10L, 0, 0L, 11, 1, 2L, 3L, 4L, 5, null);
        WireMessage.HealthReply reply = new WireMessage.HealthReply(7L, true, "b", "", health);
        assertEquals(reply, Codec.decode(Codec.encode(reply)));
    }

    @Test
    void roundTripsHealthReplyWithStore() throws Exception {
        WireMessage.WireStoreStats store = new WireMessage.WireStoreStats(
                100L, 2048L, 64, 64, 0, 1, 10L, 0L, 0L, 0L, 2L, 0L, 0L, 0L, 0L, 3L, 2);
        WireMessage.WireHealth health = new WireMessage.WireHealth("c", true, false,
                0, 0, 0, 0, 0, 0, List.of(), 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, store);
        WireMessage.HealthReply reply = new WireMessage.HealthReply(8L, true, "c", "", health);
        assertEquals(reply, Codec.decode(Codec.encode(reply)));
    }

    @Test
    void roundTripsFailedHealthReply() throws Exception {
        WireMessage.HealthReply reply = new WireMessage.HealthReply(7L, false, "b", "boom", null);
        assertEquals(reply, Codec.decode(Codec.encode(reply)));
    }

    @Test
    void rejectsHealthReplyStatusAndHealthMismatches() {
        assertThrows(IllegalArgumentException.class,
                () -> new WireMessage.HealthReply(7L, true, "b", "", null));
        WireMessage.WireHealth health = new WireMessage.WireHealth("b", true, false,
                0, 0, 0, 0, 0, 0, List.of(), 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, null);
        assertThrows(IllegalArgumentException.class,
                () -> new WireMessage.HealthReply(7L, false, "b", "boom", health));
    }

    @Test
    void rejectsHealthFieldsBeyondTheWireBounds() {
        List<String> peers = IntStream.range(0, 1025).mapToObj(i -> "p" + i).toList();
        assertThrows(IllegalArgumentException.class, () -> new WireMessage.WireHealth(
                "b", true, false, 0, 0, 0, 0, 0, 0, peers, 0L,
                0, 0L, 0, 0, 0, 0, 0L, 0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L,
                0, 0, 0L, 0L, 0L, 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new WireMessage.HealthRequest(1L, "x".repeat(256)));
        assertThrows(IllegalArgumentException.class, () -> new WireMessage.WireHealth(
                "b", true, false, 0, 0, 0, 0, 0, 0, List.of("x".repeat(256)), 0L,
                0, 0L, 0, 0, 0, 0, 0L, 0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L,
                0, 0, 0L, 0L, 0L, 0, null));
    }

    @Test
    void decodeRejectsAnOversizedPeerCountWithoutTheConstructor() {
        WireMessage.WireHealth health = new WireMessage.WireHealth("b", true, false,
                0, 0, 0, 0, 0, 0, List.of(), 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, null);
        byte[] payload = Codec.encode(new WireMessage.HealthReply(1L, true, "b", "", health));
        // Only the decoder sees this frame; the record constructor never runs. The count sits
        // after type(1), requestId(8), ok(1), reply id "b"(5), error ""(4), presence(1),
        // health id "b"(5), started/closed(2), and the six ints before the peer list.
        int peerCountOffset = 1 + Long.BYTES + 1 + Integer.BYTES + 1 + Integer.BYTES
                + 1 + Integer.BYTES + 1 + 2 + 6 * Integer.BYTES;
        java.nio.ByteBuffer.wrap(payload).putInt(peerCountOffset, 1025);

        assertThrows(ProtocolException.class, () -> Codec.decode(payload));
    }

    @Test
    void writeFrameProducesTheSameBytesAsEncode() throws Exception {
        WireMessage message = new WireMessage.QueryReply(7, true, ActorId.of("actor"), "node-a",
                2, 3, new byte[] {1, 2, 3}, 4);
        byte[] payload = Codec.encode(message);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        Codec.writeFrame(out, message);
        byte[] written = bytes.toByteArray();

        assertEquals(payload.length + Integer.BYTES, written.length);
        assertEquals(payload.length, java.nio.ByteBuffer.wrap(written).getInt());
        assertArrayEquals(payload, java.util.Arrays.copyOfRange(written, Integer.BYTES,
                written.length));
    }

    @Test
    void writeFrameReportsProgressInChunks() throws Exception {
        WireMessage message = new WireMessage.Tell(ActorId.of("x"), 1, new byte[100_000]);
        java.util.concurrent.atomic.AtomicInteger progress =
                new java.util.concurrent.atomic.AtomicInteger();
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        Codec.writeFrame(new java.io.DataOutputStream(bytes), message,
                progress::incrementAndGet);
        assertTrue(progress.get() >= 3,
                "a large frame must report progress before it fully completes");
        byte[] expected = Codec.encode(message);
        assertArrayEquals(expected, java.util.Arrays.copyOfRange(bytes.toByteArray(),
                Integer.BYTES, bytes.size()));
    }

    private static void assertDeeplyEquals(Object expected, Object actual, String path) {
        if (expected instanceof byte[] expectedBytes) {
            assertArrayEquals(expectedBytes, (byte[]) actual, path);
            return;
        }
        if (expected instanceof Message expectedMessage) {
            assertEquals(expectedMessage, actual, path);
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
                    Object expectedValue = component.getAccessor().invoke(expected);
                    Object actualValue = component.getAccessor().invoke(actual);
                    assertDeeplyEquals(expectedValue, actualValue, path + "." + component.getName());
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError("cannot read record component", e);
                }
            }
            return;
        }
        assertEquals(expected, actual, path);
    }
}
