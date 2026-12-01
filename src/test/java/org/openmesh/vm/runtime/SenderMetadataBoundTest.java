package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.ProtocolException;

/** Sender metadata is attacker-controlled and must be bounded and budgeted like the payload. */
class SenderMetadataBoundTest {

    @Test
    void adoptingAPayloadAvoidsASecondCopy() {
        byte[] payload = {1, 2, 3};
        Message adopted = Message.adopt(1, "a", payload);
        org.junit.jupiter.api.Assertions.assertSame(payload, adopted.payloadDirect(),
                "the codec's fresh array must not be cloned again");
        Message copied = new Message(2, "a", payload);
        org.junit.jupiter.api.Assertions.assertNotSame(payload, copied.payloadDirect(),
                "the public constructor still copies caller-owned arrays");
        byte[] returned = copied.payload();
        returned[0] = 9;
        org.junit.jupiter.api.Assertions.assertEquals(1, copied.payloadDirect()[0],
                "payload() must stay a defensive copy");
    }

    @Test
    void aNonAsciiSenderRoundTripsThroughEveryMailboxFrame() {
        // 65 characters, 130 UTF-8 bytes: valid per the character contract and per validNodeId.
        String sender = "ä".repeat(65);
        org.junit.jupiter.api.Assertions.assertTrue(
                org.openmesh.vm.transport.TcpTransport.validNodeId(sender),
                "a non-ASCII node id within the character limit is valid");
        Message message = new Message(1, sender, new byte[] {7});
        ActorId actor = ActorId.of("actor");
        List<org.openmesh.vm.transport.WireMessage> frames = List.of(
                new org.openmesh.vm.transport.WireMessage.StateSync(actor, "owner", 1, true,
                        "counter", 1, true, 1, new byte[0], List.of(message), 1),
                new org.openmesh.vm.transport.WireMessage.Transfer(actor, 2, true, "counter", 1,
                        new byte[0], List.of(message)),
                new org.openmesh.vm.transport.WireMessage.MailboxPush(actor, 2, 7,
                        List.of(message)));
        for (org.openmesh.vm.transport.WireMessage frame : frames) {
            org.openmesh.vm.transport.WireMessage decoded =
                    Codec.decode(Codec.encode(frame));
            List<Message> mailbox = switch (decoded) {
                case org.openmesh.vm.transport.WireMessage.StateSync sync -> sync.mailbox();
                case org.openmesh.vm.transport.WireMessage.Transfer transfer ->
                        transfer.mailbox();
                case org.openmesh.vm.transport.WireMessage.MailboxPush push -> push.mailbox();
                default -> throw new IllegalStateException("unexpected frame " + decoded);
            };
            org.junit.jupiter.api.Assertions.assertEquals(sender, mailbox.get(0).sender());
        }
    }

    @Test
    void aMessageRejectsAnOversizedSender() {
        assertThrows(IllegalArgumentException.class,
                () -> new Message(1, "s".repeat(Message.MAX_SENDER_LENGTH + 1), new byte[0]));
    }

    @Test
    void theCodecRejectsAnOversizedSenderInAMailbox() {
        assertThrows(ProtocolException.class, () -> Codec.decode(stateSyncWithSender(1_000_000)));
    }

    @Test
    void theMailboxBudgetCountsSenderBytes() {
        try (OffHeapAllocator allocator = new OffHeapAllocator(64, 64 * 1024)) {
            OffHeapBlock block = allocator.allocate();
            ActorState state = new ActorState(block);
            ActorId id = ActorId.of("a");
            ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
            });
            ActorCell cell = new ActorCell(id, "counter", "a", 1, false,
                    (ctx, message) -> {
                    }, state, context, 10, 64, ignored -> {
                    }, () -> allocator.free(block));

            assertFalse(cell.offer(new Message(1, "s".repeat(40), new byte[30])),
                    "40 sender bytes + 30 payload bytes exceed the 64-byte budget");
            assertTrue(cell.offer(new Message(2, "s".repeat(5), new byte[50])),
                    "small sender metadata fits the 64-byte budget");
        }
    }

    /** Builds a STATE_SYNC frame whose single mailbox entry carries an oversized sender. */
    private static byte[] stateSyncWithSender(int senderLength) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(7); // STATE_SYNC
        writeString(out, "victim");
        writeString(out, "a");
        out.writeLong(1);
        out.writeBoolean(false);
        writeString(out, "counter");
        out.writeLong(0);
        out.writeBoolean(true);
        out.writeLong(0);
        out.writeInt(0); // state bytes
        out.writeInt(1); // mailbox count
        out.writeLong(1); // message id
        writeString(out, "x".repeat(senderLength));
        out.writeInt(0); // payload
        out.writeLong(1); // snapshot id
        out.flush();
        return bytes.toByteArray();
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(encoded.length);
        out.write(encoded);
    }
}
