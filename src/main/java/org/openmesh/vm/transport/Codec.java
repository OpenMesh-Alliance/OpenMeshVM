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
    public static final int PROTOCOL_VERSION = 3;
    private static final int WRITE_CHUNK_BYTES = 32 * 1024;
    /** Node and peer ids are short cluster names; inbound values are bounded before allocation. */
    private static final int MAX_NODE_ID_BYTES = 255;
    private static final int MAX_HEALTH_PEERS = 1024;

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

    // Store frames (CRDT store plane), numbered after the actor-plane types above. The numeric
    // values are the stable wire type bytes and must not change once assigned.
    private static final int STORE_HELLO = 23;
    private static final int STORE_OP = 24;
    private static final int STORE_OP_ACK = 25;
    private static final int STORE_READ = 26;
    private static final int STORE_READ_REPLY = 27;
    private static final int STORE_READ_BATCH = 28;
    private static final int STORE_READ_BATCH_REPLY = 29;
    private static final int STORE_SHARD_DIGEST = 30;
    private static final int STORE_KEY_DIGEST = 31;
    private static final int STORE_STATE = 32;
    private static final int STORE_STATE_ACK = 33;
    private static final int STORE_RANGE_SYNC = 34;
    private static final int STORE_RANGE_SYNC_ACK = 35;

    // Types 36-39 are reserved for the cluster event bus and telemetry frames. Health is numbered
    // after that reservation so both designs can land independently under protocol version 3.
    private static final int HEALTH_REQUEST = 40;
    private static final int HEALTH_REPLY = 41;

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
                    case WireMessage.HealthRequest request -> {
                        out.writeByte(HEALTH_REQUEST);
                        out.writeLong(request.requestId());
                        writeString(out, request.nodeId());
                    }
                    case WireMessage.HealthReply reply -> {
                        out.writeByte(HEALTH_REPLY);
                        out.writeLong(reply.requestId());
                        out.writeBoolean(reply.ok());
                        writeString(out, reply.nodeId());
                        writeString(out, reply.error());
                        if (reply.health() == null) {
                            out.writeBoolean(false);
                        } else {
                            out.writeBoolean(true);
                            writeHealth(out, reply.health());
                        }
                    }
                    case WireMessage.StoreHello hello -> {
                        out.writeByte(STORE_HELLO);
                        writeString(out, hello.nodeId());
                        out.writeLong(hello.storeEpoch());
                        out.writeInt(hello.replicaFactor());
                        out.writeInt(hello.shardCount());
                        writeIntList(out, hello.codecIds());
                    }
                    case WireMessage.StoreOp op -> {
                        out.writeByte(STORE_OP);
                        writeStoreOpId(out, op.opId());
                        writeBytes(out, op.key());
                        out.writeInt(op.opcode());
                        writeBytes(out, op.delta());
                    }
                    case WireMessage.StoreOpAck ack -> {
                        out.writeByte(STORE_OP_ACK);
                        writeBytes(out, ack.key());
                        writeStoreOpId(out, ack.opId());
                        out.writeBoolean(ack.ok());
                        writeString(out, ack.error());
                    }
                    case WireMessage.StoreRead read -> {
                        out.writeByte(STORE_READ);
                        writeBytes(out, read.key());
                        out.writeLong(read.requestId());
                        out.writeInt(read.mode());
                    }
                    case WireMessage.StoreReadReply reply -> {
                        out.writeByte(STORE_READ_REPLY);
                        writeStoreReadReply(out, reply);
                    }
                    case WireMessage.StoreReadBatch batch -> {
                        out.writeByte(STORE_READ_BATCH);
                        out.writeLong(batch.requestId());
                        out.writeInt(batch.mode());
                        writeBytesList(out, batch.keys());
                        out.writeInt(batch.maxBytes());
                    }
                    case WireMessage.StoreReadBatchReply reply -> {
                        out.writeByte(STORE_READ_BATCH_REPLY);
                        out.writeLong(reply.requestId());
                        writeStoreReadReplyList(out, reply.entries());
                        out.writeBoolean(reply.truncated());
                    }
                    case WireMessage.StoreShardDigest digest -> {
                        out.writeByte(STORE_SHARD_DIGEST);
                        out.writeLong(digest.syncId());
                        out.writeLong(digest.rootHash());
                        writeLongArray(out, digest.shardHashes());
                    }
                    case WireMessage.StoreKeyDigest digest -> {
                        out.writeByte(STORE_KEY_DIGEST);
                        out.writeLong(digest.syncId());
                        out.writeInt(digest.shard());
                        out.writeInt(digest.cursor());
                        writeStoreKeyDigestEntryList(out, digest.entries());
                    }
                    case WireMessage.StoreState state -> {
                        out.writeByte(STORE_STATE);
                        writeStoreState(out, state);
                    }
                    case WireMessage.StoreStateAck ack -> {
                        out.writeByte(STORE_STATE_ACK);
                        out.writeLong(ack.syncId());
                        writeBytes(out, ack.key());
                        writeBytes(out, ack.versions());
                    }
                    case WireMessage.StoreRangeSync sync -> {
                        out.writeByte(STORE_RANGE_SYNC);
                        out.writeLong(sync.syncId());
                        out.writeInt(sync.reason());
                        out.writeInt(sync.shardFrom());
                        out.writeInt(sync.shardCount());
                        out.writeInt(sync.phase());
                        writeStoreStateList(out, sync.entries());
                    }
                    case WireMessage.StoreRangeSyncAck ack -> {
                        out.writeByte(STORE_RANGE_SYNC_ACK);
                        out.writeLong(ack.syncId());
                        out.writeInt(ack.shardFrom());
                        out.writeInt(ack.shardCount());
                        out.writeInt(ack.phase());
                    }
                    case WireMessage.StoreOpId opId -> throw new ProtocolException(
                            "StoreOpId is not a standalone frame");
                    case WireMessage.StoreKeyDigestEntry entry -> throw new ProtocolException(
                            "StoreKeyDigestEntry is not a standalone frame");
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
                case HEALTH_REQUEST -> new WireMessage.HealthRequest(
                        in.readLong(),
                        readString(in, MAX_NODE_ID_BYTES));
                case HEALTH_REPLY -> readHealthReply(in);
                case STORE_HELLO -> new WireMessage.StoreHello(
                        readString(in),
                        in.readLong(),
                        in.readInt(),
                        in.readInt(),
                        readIntList(in));
                case STORE_OP -> new WireMessage.StoreOp(
                        readStoreOpId(in),
                        readBytes(in),
                        in.readInt(),
                        readBytes(in));
                case STORE_OP_ACK -> new WireMessage.StoreOpAck(
                        readBytes(in),
                        readStoreOpId(in),
                        in.readBoolean(),
                        readString(in));
                case STORE_READ -> new WireMessage.StoreRead(
                        readBytes(in),
                        in.readLong(),
                        in.readInt());
                case STORE_READ_REPLY -> readStoreReadReply(in);
                case STORE_READ_BATCH -> new WireMessage.StoreReadBatch(
                        in.readLong(),
                        in.readInt(),
                        readBytesList(in),
                        in.readInt());
                case STORE_READ_BATCH_REPLY -> new WireMessage.StoreReadBatchReply(
                        in.readLong(),
                        readStoreReadReplyList(in),
                        in.readBoolean());
                case STORE_SHARD_DIGEST -> new WireMessage.StoreShardDigest(
                        in.readLong(),
                        in.readLong(),
                        readLongArray(in));
                case STORE_KEY_DIGEST -> new WireMessage.StoreKeyDigest(
                        in.readLong(),
                        in.readInt(),
                        in.readInt(),
                        readStoreKeyDigestEntryList(in));
                case STORE_STATE -> readStoreState(in);
                case STORE_STATE_ACK -> new WireMessage.StoreStateAck(
                        in.readLong(),
                        readBytes(in),
                        readBytes(in));
                case STORE_RANGE_SYNC -> new WireMessage.StoreRangeSync(
                        in.readLong(),
                        in.readInt(),
                        in.readInt(),
                        in.readInt(),
                        in.readInt(),
                        readStoreStateList(in));
                case STORE_RANGE_SYNC_ACK -> new WireMessage.StoreRangeSyncAck(
                        in.readLong(),
                        in.readInt(),
                        in.readInt(),
                        in.readInt());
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

    // ---- Health frame helpers ----

    private static WireMessage.HealthReply readHealthReply(DataInputStream in) throws IOException {
        long requestId = in.readLong();
        boolean ok = in.readBoolean();
        String nodeId = readString(in, MAX_NODE_ID_BYTES);
        String error = readString(in);
        boolean hasHealth = in.readBoolean();
        if (hasHealth != ok) {
            throw new ProtocolException("health presence does not match reply status");
        }
        WireMessage.WireHealth health = hasHealth ? readHealth(in) : null;
        return new WireMessage.HealthReply(requestId, ok, nodeId, error, health);
    }

    private static void writeHealth(DataOutputStream out, WireMessage.WireHealth health)
            throws IOException {
        writeString(out, health.nodeId());
        out.writeBoolean(health.started());
        out.writeBoolean(health.closed());
        out.writeInt(health.localActors());
        out.writeInt(health.heldReplicas());
        out.writeInt(health.unreplicatedDurableActors());
        out.writeInt(health.peers());
        out.writeInt(health.alivePeers());
        out.writeInt(health.deadPeers());
        writePeerIds(out, health.deadPeerIds());
        out.writeLong(health.oldestDeadPeerAgeMillis());
        out.writeInt(health.pendingTells());
        out.writeLong(health.oldestPendingTellAgeMillis());
        out.writeInt(health.pendingPushes());
        out.writeInt(health.pendingMoves());
        out.writeInt(health.directoryEntries());
        out.writeInt(health.pendingFlushes());
        out.writeLong(health.oldestPendingFlushAgeMillis());
        out.writeInt(health.unsyncedMailboxes());
        out.writeInt(health.replicationLagActors());
        out.writeInt(health.mailboxDepth());
        out.writeInt(health.outboundQueueDepth());
        out.writeLong(health.droppedFrames());
        out.writeLong(health.inboundDroppedFrames());
        out.writeLong(health.inboundRejections());
        out.writeLong(health.acceptFailures());
        out.writeLong(health.outboundQueuedBytes());
        out.writeInt(health.pendingRepairs());
        out.writeLong(health.oldestPendingRepairAgeMillis());
        out.writeInt(health.allocatedBlocks());
        out.writeInt(health.slabCount());
        out.writeLong(health.mailboxRejected());
        out.writeLong(health.endpointDropped());
        out.writeLong(health.askTimeouts());
        out.writeInt(health.tombstones());
        if (health.store() == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            writeStoreStats(out, health.store());
        }
    }

    private static WireMessage.WireHealth readHealth(DataInputStream in) throws IOException {
        String nodeId = readString(in, MAX_NODE_ID_BYTES);
        boolean started = in.readBoolean();
        boolean closed = in.readBoolean();
        int localActors = in.readInt();
        int heldReplicas = in.readInt();
        int unreplicatedDurableActors = in.readInt();
        int peers = in.readInt();
        int alivePeers = in.readInt();
        int deadPeers = in.readInt();
        List<String> deadPeerIds = readPeerIds(in);
        long oldestDeadPeerAgeMillis = in.readLong();
        int pendingTells = in.readInt();
        long oldestPendingTellAgeMillis = in.readLong();
        int pendingPushes = in.readInt();
        int pendingMoves = in.readInt();
        int directoryEntries = in.readInt();
        int pendingFlushes = in.readInt();
        long oldestPendingFlushAgeMillis = in.readLong();
        int unsyncedMailboxes = in.readInt();
        int replicationLagActors = in.readInt();
        int mailboxDepth = in.readInt();
        int outboundQueueDepth = in.readInt();
        long droppedFrames = in.readLong();
        long inboundDroppedFrames = in.readLong();
        long inboundRejections = in.readLong();
        long acceptFailures = in.readLong();
        long outboundQueuedBytes = in.readLong();
        int pendingRepairs = in.readInt();
        long oldestPendingRepairAgeMillis = in.readLong();
        int allocatedBlocks = in.readInt();
        int slabCount = in.readInt();
        long mailboxRejected = in.readLong();
        long endpointDropped = in.readLong();
        long askTimeouts = in.readLong();
        int tombstones = in.readInt();
        WireMessage.WireStoreStats store = in.readBoolean() ? readStoreStats(in) : null;
        return new WireMessage.WireHealth(nodeId, started, closed, localActors, heldReplicas,
                unreplicatedDurableActors, peers, alivePeers, deadPeers, deadPeerIds,
                oldestDeadPeerAgeMillis, pendingTells, oldestPendingTellAgeMillis, pendingPushes,
                pendingMoves, directoryEntries, pendingFlushes, oldestPendingFlushAgeMillis,
                unsyncedMailboxes, replicationLagActors, mailboxDepth, outboundQueueDepth,
                droppedFrames, inboundDroppedFrames, inboundRejections, acceptFailures,
                outboundQueuedBytes, pendingRepairs, oldestPendingRepairAgeMillis, allocatedBlocks,
                slabCount, mailboxRejected, endpointDropped, askTimeouts, tombstones, store);
    }

    private static void writePeerIds(DataOutputStream out, List<String> peerIds) throws IOException {
        out.writeInt(peerIds.size());
        for (String peerId : peerIds) {
            writeString(out, peerId);
        }
    }

    private static List<String> readPeerIds(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > MAX_HEALTH_PEERS) {
            throw new ProtocolException("invalid peer count: " + count);
        }
        if (count > in.available() / Integer.BYTES) {
            throw new ProtocolException("invalid peer count: " + count
                    + " (available " + in.available() + ")");
        }
        List<String> peerIds = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            peerIds.add(readString(in, MAX_NODE_ID_BYTES));
        }
        return peerIds;
    }

    private static void writeStoreStats(DataOutputStream out, WireMessage.WireStoreStats store)
            throws IOException {
        out.writeLong(store.keys());
        out.writeLong(store.bytes());
        out.writeInt(store.shards());
        out.writeInt(store.readyShards());
        out.writeInt(store.syncShards());
        out.writeInt(store.replicas());
        out.writeLong(store.deltasOut());
        out.writeLong(store.deltasDropped());
        out.writeLong(store.hints());
        out.writeLong(store.hintBytes());
        out.writeLong(store.repairs());
        out.writeLong(store.repairAgeMillis());
        out.writeLong(store.digestBytes());
        out.writeLong(store.collections());
        out.writeLong(store.indexBytes());
        out.writeLong(store.sweeps());
        out.writeInt(store.liveNodes());
    }

    private static WireMessage.WireStoreStats readStoreStats(DataInputStream in) throws IOException {
        return new WireMessage.WireStoreStats(in.readLong(), in.readLong(), in.readInt(),
                in.readInt(), in.readInt(), in.readInt(), in.readLong(), in.readLong(),
                in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(),
                in.readLong(), in.readLong(), in.readLong(), in.readInt());
    }

    // ---- Store frame helpers ----

    private static void writeIntList(DataOutputStream out, List<Integer> values) throws IOException {
        out.writeInt(values.size());
        for (int value : values) {
            out.writeInt(value);
        }
    }

    private static List<Integer> readIntList(DataInputStream in) throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), Integer.BYTES);
        List<Integer> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(in.readInt());
        }
        return values;
    }

    private static void writeBytesList(DataOutputStream out, List<byte[]> values)
            throws IOException {
        out.writeInt(values.size());
        for (byte[] value : values) {
            writeBytes(out, value);
        }
    }

    private static List<byte[]> readBytesList(DataInputStream in) throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), Integer.BYTES);
        List<byte[]> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(readBytes(in));
        }
        return values;
    }

    private static void writeLongArray(DataOutputStream out, long[] values) throws IOException {
        out.writeInt(values.length);
        for (long value : values) {
            out.writeLong(value);
        }
    }

    private static long[] readLongArray(DataInputStream in) throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), Long.BYTES);
        long[] values = new long[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.readLong();
        }
        return values;
    }

    private static void writeStoreOpId(DataOutputStream out, WireMessage.StoreOpId opId)
            throws IOException {
        writeString(out, opId.nodeId());
        out.writeLong(opId.storeEpoch());
        out.writeLong(opId.seq());
    }

    private static WireMessage.StoreOpId readStoreOpId(DataInputStream in) throws IOException {
        return new WireMessage.StoreOpId(readString(in), in.readLong(), in.readLong());
    }

    private static void writeStoreKeyDigestEntry(DataOutputStream out,
            WireMessage.StoreKeyDigestEntry entry) throws IOException {
        writeBytes(out, entry.key());
        out.writeLong(entry.stateHash());
    }

    private static WireMessage.StoreKeyDigestEntry readStoreKeyDigestEntry(DataInputStream in)
            throws IOException {
        return new WireMessage.StoreKeyDigestEntry(readBytes(in), in.readLong());
    }

    private static void writeStoreKeyDigestEntryList(DataOutputStream out,
            List<WireMessage.StoreKeyDigestEntry> entries) throws IOException {
        out.writeInt(entries.size());
        for (WireMessage.StoreKeyDigestEntry entry : entries) {
            writeStoreKeyDigestEntry(out, entry);
        }
    }

    private static List<WireMessage.StoreKeyDigestEntry> readStoreKeyDigestEntryList(
            DataInputStream in) throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), 12);
        List<WireMessage.StoreKeyDigestEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(readStoreKeyDigestEntry(in));
        }
        return entries;
    }

    private static void writeStoreReadReply(DataOutputStream out, WireMessage.StoreReadReply reply)
            throws IOException {
        out.writeLong(reply.requestId());
        out.writeBoolean(reply.found());
        out.writeInt(reply.type());
        writeBytes(out, reply.typeHlc());
        writeBytes(out, reply.state());
        writeBytes(out, reply.versions());
        out.writeLong(reply.deadline());
    }

    private static WireMessage.StoreReadReply readStoreReadReply(DataInputStream in)
            throws IOException {
        return new WireMessage.StoreReadReply(in.readLong(), in.readBoolean(), in.readInt(),
                readBytes(in), readBytes(in), readBytes(in), in.readLong());
    }

    private static void writeStoreReadReplyList(DataOutputStream out,
            List<WireMessage.StoreReadReply> entries) throws IOException {
        out.writeInt(entries.size());
        for (WireMessage.StoreReadReply entry : entries) {
            writeStoreReadReply(out, entry);
        }
    }

    private static List<WireMessage.StoreReadReply> readStoreReadReplyList(DataInputStream in)
            throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), 33);
        List<WireMessage.StoreReadReply> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(readStoreReadReply(in));
        }
        return entries;
    }

    private static void writeStoreState(DataOutputStream out, WireMessage.StoreState state)
            throws IOException {
        out.writeLong(state.syncId());
        writeBytes(out, state.key());
        out.writeInt(state.type());
        writeBytes(out, state.typeHlc());
        writeBytes(out, state.state());
        writeBytes(out, state.versions());
        out.writeLong(state.deadline());
    }

    private static WireMessage.StoreState readStoreState(DataInputStream in) throws IOException {
        return new WireMessage.StoreState(in.readLong(), readBytes(in), in.readInt(),
                readBytes(in), readBytes(in), readBytes(in), in.readLong());
    }

    private static void writeStoreStateList(DataOutputStream out, List<WireMessage.StoreState> entries)
            throws IOException {
        out.writeInt(entries.size());
        for (WireMessage.StoreState entry : entries) {
            writeStoreState(out, entry);
        }
    }

    private static List<WireMessage.StoreState> readStoreStateList(DataInputStream in)
            throws IOException {
        int count = in.readInt();
        checkCount(count, in.available(), 36);
        List<WireMessage.StoreState> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(readStoreState(in));
        }
        return entries;
    }

    private static void checkCount(int count, int available, int minEntryBytes) {
        if (count < 0 || count > 1_000_000 || count > available / minEntryBytes) {
            throw new ProtocolException("invalid entry count: " + count
                    + " (available " + available + ")");
        }
    }
}
