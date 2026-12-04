package org.openmesh.vm.transport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

/**
 * Hand-written binary codec for {@link WireMessage}.
 *
 * <p>One message is one flat payload; framing (the length prefix) belongs to the transport. The
 * format is intentionally explicit and versioned by the {@code HELLO} protocol version.
 * An unknown type byte decodes to {@link WireMessage.Unknown} and is skipped by the transport;
 * only <em>encoding</em> an unknown type is rejected.</p>
 */
public final class Codec {

    public static final int MAX_BYTES = 16 * 1024 * 1024;
    /** Wire protocol version carried by every {@code HELLO}; mixed versions are rejected. */
    public static final int PROTOCOL_VERSION = 2;
    private static final int WRITE_CHUNK_BYTES = 32 * 1024;

    private static final int HELLO = 1;
    private static final int HEARTBEAT = 2;
    private static final int LEAVE = 3;
    private static final int PLACEMENT = 4;
    private static final int TELL = 5;
    private static final int TELL_ACK = 6;
    private static final int STATE_SYNC = 7;
    private static final int STATE_ACK = 8;
    private static final int TRANSFER = 9;
    private static final int TRANSFER_ACK = 10;
    private static final int MAILBOX_PUSH = 11;
    private static final int MOVE = 12;
    private static final int MOVE_REPLY = 13;
    private static final int QUERY = 14;
    private static final int QUERY_REPLY = 15;
    private static final int FLUSH = 16;
    private static final int FLUSH_REPLY = 17;
    private static final int MAILBOX_PUSH_ACK = 18;
    private static final int ASK = 19;
    private static final int ASK_REPLY = 20;
    private static final int DELETE = 21;
    private static final int DELETE_REPLY = 22;

    private static final ThreadLocal<Encoder> ENCODERS = ThreadLocal.withInitial(Encoder::new);
    private static final ThreadLocal<Decoder> DECODERS = ThreadLocal.withInitial(Decoder::new);

    private Codec() {
    }

    private static final class EncoderBuffer extends ByteArrayOutputStream {
        private byte[] array() {
            return buf;
        }
    }

    private static final class Encoder {
        private final EncoderBuffer bytes = new EncoderBuffer();
        private final DataOutputStream out = new DataOutputStream(bytes);

        private void reset() {
            bytes.reset();
        }
    }

    private static final class ResettableInput extends ByteArrayInputStream {
        private ResettableInput() {
            super(new byte[0]);
        }

        private void reset(byte[] data) {
            this.buf = data;
            this.pos = 0;
            this.count = data.length;
        }
    }

    private static final class Decoder {
        private final ResettableInput bytes = new ResettableInput();
        private final DataInputStream in = new DataInputStream(bytes);

        private void reset(byte[] payload) {
            bytes.reset(payload);
        }
    }

    public static byte[] encode(WireMessage message) {
        Encoder encoder = encodeInto(message);
        return encoder.bytes.toByteArray();
    }

    /**
     * Writes one length-prefixed frame directly from the thread-local buffer. The transport uses
     * this to avoid the full-frame array copy that {@link #encode} performs for callers, and the
     * callback reports write progress so a watchdog can distinguish a slow reader from a stalled
     * one.
     */
    public static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
        writeFrame(out, message, () -> {
        });
    }

    public static void writeFrame(DataOutputStream out, WireMessage message, Runnable onProgress)
            throws IOException {
        Encoder encoder = encodeInto(message);
        int size = encoder.bytes.size();
        out.writeInt(size);
        byte[] buffer = encoder.bytes.array();
        int offset = 0;
        while (offset < size) {
            int chunk = Math.min(WRITE_CHUNK_BYTES, size - offset);
            out.write(buffer, offset, chunk);
            offset += chunk;
            onProgress.run();
        }
        out.flush();
    }

    private static Encoder encodeInto(WireMessage message) {
        try {
            Encoder encoder = ENCODERS.get();
            encoder.reset();
            DataOutputStream out = encoder.out;
            {
                switch (message) {
                    case WireMessage.Hello hello -> {
                        out.writeByte(HELLO);
                        writeString(out, hello.nodeId());
                        out.writeInt(hello.protocolVersion());
                    }
                    case WireMessage.Heartbeat heartbeat -> {
                        out.writeByte(HEARTBEAT);
                        writeString(out, heartbeat.nodeId());
                        out.writeLong(heartbeat.incarnation());
                    }
                    case WireMessage.Leave leave -> {
                        out.writeByte(LEAVE);
                        writeString(out, leave.nodeId());
                        out.writeLong(leave.incarnation());
                    }
                    case WireMessage.Placement placement -> {
                        out.writeByte(PLACEMENT);
                        writeString(out, placement.actor().value());
                        writeString(out, placement.nodeId());
                        out.writeLong(placement.epoch());
                        out.writeBoolean(placement.durable());
                        writeString(out, placement.type());
                        out.writeInt(placement.stateCapacity());
                        out.writeBoolean(placement.deleted());
                    }
                    case WireMessage.Tell tell -> {
                        out.writeByte(TELL);
                        writeString(out, tell.actor().value());
                        out.writeLong(tell.messageId());
                        writeBytes(out, tell.payload());
                    }
                    case WireMessage.TellAck ack -> {
                        out.writeByte(TELL_ACK);
                        writeString(out, ack.actor().value());
                        out.writeLong(ack.messageId());
                    }
                    case WireMessage.StateSync sync -> {
                        out.writeByte(STATE_SYNC);
                        writeString(out, sync.actor().value());
                        writeString(out, sync.ownerNode());
                        out.writeLong(sync.epoch());
                        out.writeBoolean(sync.durable());
                        writeString(out, sync.type());
                        out.writeInt(sync.stateCapacity());
                        out.writeLong(sync.version());
                        out.writeBoolean(sync.mailboxIncluded());
                        out.writeLong(sync.mailboxVersion());
                        writeBytes(out, sync.state());
                        writeMailbox(out, sync.mailbox());
                        out.writeLong(sync.snapshotId());
                    }
                    case WireMessage.StateAck ack -> {
                        out.writeByte(STATE_ACK);
                        writeString(out, ack.actor().value());
                        out.writeLong(ack.version());
                        out.writeLong(ack.snapshotId());
                    }
                    case WireMessage.Transfer transfer -> {
                        out.writeByte(TRANSFER);
                        writeString(out, transfer.actor().value());
                        out.writeLong(transfer.epoch());
                        out.writeBoolean(transfer.durable());
                        writeString(out, transfer.type());
                        out.writeInt(transfer.stateCapacity());
                        out.writeLong(transfer.version());
                        writeBytes(out, transfer.state());
                        writeMailbox(out, transfer.mailbox());
                    }
                    case WireMessage.TransferAck ack -> {
                        out.writeByte(TRANSFER_ACK);
                        writeString(out, ack.actor().value());
                        out.writeLong(ack.epoch());
                    }
                    case WireMessage.MailboxPush push -> {
                        out.writeByte(MAILBOX_PUSH);
                        writeString(out, push.actor().value());
                        out.writeLong(push.epoch());
                        out.writeLong(push.pushId());
                        writeMailbox(out, push.mailbox());
                    }
                    case WireMessage.MailboxPushAck ack -> {
                        out.writeByte(MAILBOX_PUSH_ACK);
                        writeString(out, ack.actor().value());
                        out.writeLong(ack.epoch());
                        out.writeLong(ack.pushId());
                    }
                    case WireMessage.Move move -> {
                        out.writeByte(MOVE);
                        writeString(out, move.actor().value());
                        writeString(out, move.targetNode());
                        out.writeLong(move.requestId());
                    }
                    case WireMessage.MoveReply reply -> {
                        out.writeByte(MOVE_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.ok());
                        writeString(out, reply.error());
                    }
                    case WireMessage.Query query -> {
                        out.writeByte(QUERY);
                        writeString(out, query.actor().value());
                        out.writeLong(query.requestId());
                    }
                    case WireMessage.QueryReply reply -> {
                        out.writeByte(QUERY_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.found());
                        writeString(out, reply.actor().value());
                        writeString(out, reply.ownerNode());
                        out.writeLong(reply.epoch());
                        out.writeLong(reply.version());
                        writeBytes(out, reply.state());
                        out.writeInt(reply.mailboxSize());
                    }
                    case WireMessage.Flush flush -> {
                        out.writeByte(FLUSH);
                        writeString(out, flush.actor().value());
                        out.writeLong(flush.requestId());
                    }
                    case WireMessage.FlushReply reply -> {
                        out.writeByte(FLUSH_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.ok());
                        out.writeLong(reply.version());
                        writeString(out, reply.error());
                    }
                    case WireMessage.Ask ask -> {
                        out.writeByte(ASK);
                        writeString(out, ask.actor().value());
                        out.writeLong(ask.requestId());
                        writeBytes(out, ask.payload());
                    }
                    case WireMessage.AskReply reply -> {
                        out.writeByte(ASK_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.ok());
                        writeString(out, reply.ownerNode());
                        out.writeLong(reply.epoch());
                        writeBytes(out, reply.payload());
                        writeString(out, reply.error());
                    }
                    case WireMessage.Delete delete -> {
                        out.writeByte(DELETE);
                        writeString(out, delete.actor().value());
                        out.writeLong(delete.requestId());
                    }
                    case WireMessage.DeleteReply reply -> {
                        out.writeByte(DELETE_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.ok());
                        writeString(out, reply.error());
                    }
                    case WireMessage.Unknown unknown -> throw new ProtocolException(
                            "cannot encode unknown message type " + unknown.type());
                }
            }
            out.flush();
            if (encoder.bytes.size() > MAX_BYTES) {
                throw new ProtocolException("encoded message exceeds the wire frame limit: "
                        + encoder.bytes.size());
            }
            return encoder;
        } catch (IOException e) {
            throw new ProtocolException("failed to encode message", e);
        }
    }

    public static WireMessage decode(byte[] payload) {
        Decoder decoder = DECODERS.get();
        decoder.reset(payload);
        DataInputStream in = decoder.in;
        try {
            int type = in.readUnsignedByte();
            WireMessage message = switch (type) {
                case HELLO -> new WireMessage.Hello(readString(in), in.readInt());
                case HEARTBEAT -> new WireMessage.Heartbeat(readString(in), in.readLong());
                case LEAVE -> new WireMessage.Leave(readString(in), in.readLong());
                case PLACEMENT -> new WireMessage.Placement(
                        ActorId.of(readString(in)),
                        readString(in),
                        in.readLong(),
                        in.readBoolean(),
                        readString(in),
                        in.readInt(),
                        in.readBoolean());
                case TELL -> new WireMessage.Tell(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        readBytes(in));
                case TELL_ACK -> new WireMessage.TellAck(
                        ActorId.of(readString(in)),
                        in.readLong());
                case STATE_SYNC -> new WireMessage.StateSync(
                        ActorId.of(readString(in)),
                        readString(in),
                        in.readLong(),
                        in.readBoolean(),
                        readString(in),
                        in.readInt(),
                        in.readLong(),
                        in.readBoolean(),
                        in.readLong(),
                        readBytes(in),
                        readMailbox(in),
                        in.readLong());
                case STATE_ACK -> new WireMessage.StateAck(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        in.readLong());
                case TRANSFER -> new WireMessage.Transfer(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        in.readBoolean(),
                        readString(in),
                        in.readInt(),
                        in.readLong(),
                        readBytes(in),
                        readMailbox(in));
                case TRANSFER_ACK -> new WireMessage.TransferAck(
                        ActorId.of(readString(in)),
                        in.readLong());
                case MAILBOX_PUSH -> new WireMessage.MailboxPush(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        in.readLong(),
                        readMailbox(in));
                case MAILBOX_PUSH_ACK -> new WireMessage.MailboxPushAck(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        in.readLong());
                case MOVE -> new WireMessage.Move(
                        ActorId.of(readString(in)),
                        readString(in),
                        in.readLong());
                case MOVE_REPLY -> new WireMessage.MoveReply(
                        in.readLong(),
                        in.readBoolean(),
                        readString(in));
                case QUERY -> new WireMessage.Query(
                        ActorId.of(readString(in)),
                        in.readLong());
                case QUERY_REPLY -> new WireMessage.QueryReply(
                        in.readLong(),
                        in.readBoolean(),
                        ActorId.of(readString(in)),
                        readString(in),
                        in.readLong(),
                        in.readLong(),
                        readBytes(in),
                        in.readInt());
                case FLUSH -> new WireMessage.Flush(
                        ActorId.of(readString(in)),
                        in.readLong());
                case FLUSH_REPLY -> new WireMessage.FlushReply(
                        in.readLong(),
                        in.readBoolean(),
                        in.readLong(),
                        readString(in));
                case ASK -> new WireMessage.Ask(
                        ActorId.of(readString(in)),
                        in.readLong(),
                        readBytes(in));
                case ASK_REPLY -> new WireMessage.AskReply(
                        in.readLong(),
                        in.readBoolean(),
                        readString(in),
                        in.readLong(),
                        readBytes(in),
                        readString(in));
                case DELETE -> new WireMessage.Delete(
                        ActorId.of(readString(in)),
                        in.readLong());
                case DELETE_REPLY -> new WireMessage.DeleteReply(
                        in.readLong(),
                        in.readBoolean(),
                        readString(in));
                default -> new WireMessage.Unknown(type);
            };
            if (!(message instanceof WireMessage.Unknown) && in.available() > 0) {
                throw new ProtocolException("trailing bytes after message type " + type);
            }
            return message;
        } catch (IOException e) {
            throw new ProtocolException("failed to decode message", e);
        } catch (IllegalArgumentException e) {
            throw new ProtocolException("invalid actor id in message", e);
        }
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        String safe = value == null ? "" : value;
        byte[] bytes = safe.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new ProtocolException("string exceeds maximum length");
        }
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        return readString(in, MAX_BYTES);
    }

    private static String readString(DataInputStream in, int maxLength) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxLength || length > in.available()) {
            throw new ProtocolException("invalid string length: " + length
                    + " (available " + in.available() + ")");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeBytes(DataOutputStream out, byte[] value) throws IOException {
        if (value.length > MAX_BYTES) {
            throw new ProtocolException("byte array exceeds maximum length");
        }
        out.writeInt(value.length);
        out.write(value);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        checkLength(length, in.available());
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }

    private static void writeMailbox(DataOutputStream out, List<Message> mailbox) throws IOException {
        out.writeInt(mailbox.size());
        for (Message message : mailbox) {
            out.writeLong(message.id());
            writeString(out, message.sender());
            writeBytes(out, message.payloadDirect());
        }
    }

    private static List<Message> readMailbox(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > 1_000_000 || count > in.available() / 16) {
            // Every entry needs at least id(8) + senderLen(4) + payloadLen(4) bytes; reject
            // before allocating a list larger than the payload can possibly contain.
            throw new ProtocolException("invalid mailbox size: " + count
                    + " (available " + in.available() + ")");
        }
        List<Message> mailbox = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            mailbox.add(Message.adopt(in.readLong(),
                    readString(in, Message.MAX_SENDER_BYTES), readBytes(in)));
        }
        return mailbox;
    }

    private static void checkLength(int length, int available) {
        if (length < 0 || length > MAX_BYTES || length > available) {
            throw new ProtocolException("invalid length: " + length + " (available " + available + ")");
        }
    }
}
