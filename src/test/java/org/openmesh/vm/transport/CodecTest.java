package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.RecordComponent;
import java.util.List;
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
                new WireMessage.DeleteReply(60L, true, ""));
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
