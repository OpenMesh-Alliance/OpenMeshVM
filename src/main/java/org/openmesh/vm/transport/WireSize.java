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

    private static int utf8(String value) {
        return value == null ? 0 : Utf8.encodedLength(value);
    }
}
