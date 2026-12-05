package org.openmesh.vm.transport;

import java.util.List;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.api.Utf8;

/**
 * Cheap retained-size estimate of a {@link WireMessage}.
 *
 * <p>Queue budgets must bound memory, and a frame may carry multi-megabyte state and mailbox
 * data. The estimate counts every attacker-controlled field the frame keeps alive (state bytes,
 * mailbox payloads and sender metadata, ids and error strings) so an under-count cannot bypass
 * the budget.</p>
 */
public final class WireSize {

    private WireSize() {
    }

    public static long estimate(WireMessage message) {
        return switch (message) {
            case WireMessage.Tell tell -> 48 + tell.payload().length;
            case WireMessage.StateSync sync -> 64
                    + utf8(sync.actor().value()) + utf8(sync.ownerNode()) + utf8(sync.type())
                    + sync.state().length + mailbox(sync.mailbox());
            case WireMessage.Transfer transfer -> 48
                    + utf8(transfer.actor().value()) + utf8(transfer.type())
                    + transfer.state().length + mailbox(transfer.mailbox());
            case WireMessage.MailboxPush push -> 32
                    + utf8(push.actor().value()) + mailbox(push.mailbox());
            case WireMessage.QueryReply reply -> 32
                    + utf8(reply.actor().value()) + utf8(reply.ownerNode())
                    + reply.state().length;
            case WireMessage.MoveReply reply -> 24 + utf8(reply.error());
            case WireMessage.FlushReply reply -> 24 + utf8(reply.error());
            case WireMessage.Placement placement -> 48
                    + utf8(placement.actor().value()) + utf8(placement.nodeId())
                    + utf8(placement.type());
            case WireMessage.Query query -> 64 + utf8(query.actor().value());
            case WireMessage.Move move -> 128
                    + utf8(move.actor().value()) + utf8(move.targetNode());
            case WireMessage.Flush flush -> 64 + utf8(flush.actor().value());
            case WireMessage.TellAck ack -> 48 + utf8(ack.actor().value());
            case WireMessage.StateAck ack -> 64 + utf8(ack.actor().value());
            case WireMessage.TransferAck ack -> 48;
            case WireMessage.MailboxPushAck ack -> 48;
            case WireMessage.Hello hello -> 32 + utf8(hello.nodeId());
            case WireMessage.Heartbeat heartbeat -> 32 + utf8(heartbeat.nodeId());
            case WireMessage.Leave leave -> 32 + utf8(leave.nodeId());
            case WireMessage.Ask ask -> 48 + utf8(ask.actor().value()) + ask.payload().length;
            case WireMessage.AskReply reply -> 32 + utf8(reply.ownerNode())
                    + reply.payload().length + utf8(reply.error());
            case WireMessage.Delete delete -> 48 + utf8(delete.actor().value());
            case WireMessage.DeleteReply reply -> 24 + utf8(reply.error());
            case WireMessage.HealthRequest request -> 32 + utf8(request.nodeId());
            case WireMessage.HealthReply reply -> 32 + utf8(reply.nodeId()) + utf8(reply.error())
                    + (reply.health() == null ? 0 : health(reply.health()));
            case WireMessage.StoreHello hello -> 32 + utf8(hello.nodeId())
                    + 4L * hello.codecIds().size();
            case WireMessage.StoreOp op -> 32 + storeOpId(op.opId())
                    + op.key().length + op.delta().length;
            case WireMessage.StoreOpAck ack -> 32 + ack.key().length + storeOpId(ack.opId())
                    + utf8(ack.error());
            case WireMessage.StoreRead read -> 32 + read.key().length;
            case WireMessage.StoreReadReply reply -> 32 + reply.typeHlc().length
                    + reply.state().length + reply.versions().length;
            case WireMessage.StoreReadBatch batch -> 32 + keys(batch.keys());
            case WireMessage.StoreReadBatchReply reply -> 32 + storeReadReplies(reply.entries());
            case WireMessage.StoreShardDigest digest -> 32 + 8L * digest.shardHashes().length;
            case WireMessage.StoreKeyDigest digest -> 32 + storeKeyDigestEntries(digest.entries());
            case WireMessage.StoreState state -> 32 + state.key().length + state.typeHlc().length
                    + state.state().length + state.versions().length;
            case WireMessage.StoreStateAck ack -> 32 + ack.key().length + ack.versions().length;
            case WireMessage.StoreRangeSync sync -> 32 + storeStates(sync.entries());
            case WireMessage.StoreRangeSyncAck ack -> 32;
            case WireMessage.StoreOpId opId -> 16 + utf8(opId.nodeId());
            case WireMessage.StoreKeyDigestEntry entry -> 16 + entry.key().length;
            case WireMessage.Unknown ignored -> 16;
        };
    }

    private static long mailbox(List<Message> mailbox) {
        long bytes = 0;
        for (Message message : mailbox) {
            bytes += message.retainedBytes();
        }
        return bytes;
    }

    private static long storeOpId(WireMessage.StoreOpId opId) {
        return 16 + utf8(opId.nodeId());
    }

    /** Scalar overhead plus every variable-length string a health snapshot retains. */
    private static long health(WireMessage.WireHealth health) {
        long bytes = 256; // scalar fields, presence byte, and the peer-count prefix
        bytes += utf8(health.nodeId());
        for (String peerId : health.deadPeerIds()) {
            bytes += utf8(peerId);
        }
        if (health.store() != null) {
            bytes += 128; // 17 scalar store fields plus its presence byte
        }
        return bytes;
    }

    private static long keys(List<byte[]> keys) {
        long bytes = 0;
        for (byte[] key : keys) {
            bytes += 4 + key.length;
        }
        return bytes;
    }

    private static long storeReadReplies(List<WireMessage.StoreReadReply> entries) {
        long bytes = 0;
        for (WireMessage.StoreReadReply entry : entries) {
            bytes += 32 + entry.typeHlc().length + entry.state().length + entry.versions().length;
        }
        return bytes;
    }

    private static long storeKeyDigestEntries(List<WireMessage.StoreKeyDigestEntry> entries) {
        long bytes = 0;
        for (WireMessage.StoreKeyDigestEntry entry : entries) {
            bytes += 12 + entry.key().length;
        }
        return bytes;
    }

    private static long storeStates(List<WireMessage.StoreState> entries) {
        long bytes = 0;
        for (WireMessage.StoreState entry : entries) {
            bytes += 32 + entry.key().length + entry.typeHlc().length + entry.state().length
                    + entry.versions().length;
        }
        return bytes;
    }

    private static int utf8(String value) {
        return value == null ? 0 : Utf8.encodedLength(value);
    }
}
