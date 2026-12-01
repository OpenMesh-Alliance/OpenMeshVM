package org.openmesh.vm.transport;

import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

/** Every frame that travels between nodes. The codec assigns one byte per variant. */
public sealed interface WireMessage {

    record Hello(String nodeId, int protocolVersion) implements WireMessage {
        public static final int PROTOCOL_VERSION = 1;

        public Hello(String nodeId) {
            this(nodeId, PROTOCOL_VERSION);
        }
    }

    record Heartbeat(String nodeId, long incarnation) implements WireMessage {
    }

    record Leave(String nodeId) implements WireMessage {
    }

    record Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type)
            implements WireMessage {
    }

    record Tell(ActorId actor, long messageId, byte[] payload) implements WireMessage {
    }

    record TellAck(ActorId actor, long messageId) implements WireMessage {
    }

    record StateSync(ActorId actor, String ownerNode, long epoch, boolean durable, String type,
                     long version, boolean mailboxIncluded, long mailboxVersion, byte[] state,
                     List<Message> mailbox, long snapshotId) implements WireMessage {
        public StateSync(ActorId actor, String ownerNode, long epoch, boolean durable,
                         String type, long version, boolean mailboxIncluded, long mailboxVersion,
                         byte[] state, List<Message> mailbox) {
            this(actor, ownerNode, epoch, durable, type, version, mailboxIncluded,
                    mailboxVersion, state, mailbox, 0L);
        }
    }

    record StateAck(ActorId actor, long version, long snapshotId) implements WireMessage {
        public StateAck(ActorId actor, long version) {
            this(actor, version, 0L);
        }
    }

    record Transfer(ActorId actor, long epoch, boolean durable, String type, long version,
                    byte[] state, List<Message> mailbox) implements WireMessage {
    }

    record TransferAck(ActorId actor, long epoch) implements WireMessage {
    }

    record MailboxPush(ActorId actor, long epoch, List<Message> mailbox) implements WireMessage {
    }

    record MailboxPushAck(ActorId actor, long epoch) implements WireMessage {
    }

    record Move(ActorId actor, String targetNode, long requestId) implements WireMessage {
    }

    record MoveReply(long requestId, boolean ok, String error) implements WireMessage {
    }

    record Query(ActorId actor, long requestId) implements WireMessage {
    }

    record QueryReply(long requestId, boolean found, ActorId actor, String ownerNode, long version,
                      byte[] state, int mailboxSize) implements WireMessage {
    }

    record Flush(ActorId actor, long requestId) implements WireMessage {
    }

    record FlushReply(long requestId, boolean ok, long version, String error) implements WireMessage {
    }

    /** A frame with a type byte this version does not know. Ignored for forward compatibility. */
    record Unknown(int type) implements WireMessage {
    }
}
