package org.openmesh.vm.transport;

import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

/** Every frame that travels between nodes. The codec assigns one byte per variant. */
public sealed interface WireMessage {

    record Hello(String nodeId, int protocolVersion) implements WireMessage {
        public Hello(String nodeId) {
            this(nodeId, Codec.PROTOCOL_VERSION);
        }
    }

    record Heartbeat(String nodeId, long incarnation) implements WireMessage {
    }

    record Leave(String nodeId, long incarnation) implements WireMessage {
        public Leave(String nodeId) {
            this(nodeId, 0L);
        }
    }

    record Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type,
                     int stateCapacity, boolean deleted) implements WireMessage {
        public Placement(ActorId actor, String nodeId, long epoch, boolean durable, String type) {
            this(actor, nodeId, epoch, durable, type, 1024, false);
        }
    }

    record Tell(ActorId actor, long messageId, byte[] payload) implements WireMessage {
    }

    record TellAck(ActorId actor, long messageId) implements WireMessage {
    }

    record StateSync(ActorId actor, String ownerNode, long epoch, boolean durable, String type,
                     int stateCapacity, long version, boolean mailboxIncluded,
                     long mailboxVersion, byte[] state, List<Message> mailbox, long snapshotId)
            implements WireMessage {
        public StateSync(ActorId actor, String ownerNode, long epoch, boolean durable,
                         String type, long version, boolean mailboxIncluded, long mailboxVersion,
                         byte[] state, List<Message> mailbox, long snapshotId) {
            this(actor, ownerNode, epoch, durable, type, 1024, version, mailboxIncluded,
                    mailboxVersion, state, mailbox, snapshotId);
        }

        public StateSync(ActorId actor, String ownerNode, long epoch, boolean durable,
                         String type, long version, boolean mailboxIncluded, long mailboxVersion,
                         byte[] state, List<Message> mailbox) {
            this(actor, ownerNode, epoch, durable, type, 1024, version, mailboxIncluded,
                    mailboxVersion, state, mailbox, 0L);
        }
    }

    record StateAck(ActorId actor, long version, long snapshotId) implements WireMessage {
        public StateAck(ActorId actor, long version) {
            this(actor, version, 0L);
        }
    }

    record Transfer(ActorId actor, long epoch, boolean durable, String type, int stateCapacity,
                    long version, byte[] state, List<Message> mailbox) implements WireMessage {
        public Transfer(ActorId actor, long epoch, boolean durable, String type, long version,
                        byte[] state, List<Message> mailbox) {
            this(actor, epoch, durable, type, 1024, version, state, mailbox);
        }
    }

    record TransferAck(ActorId actor, long epoch) implements WireMessage {
    }

    record MailboxPush(ActorId actor, long epoch, long pushId, List<Message> mailbox)
            implements WireMessage {
    }

    record MailboxPushAck(ActorId actor, long epoch, long pushId) implements WireMessage {
    }

    record Move(ActorId actor, String targetNode, long requestId) implements WireMessage {
    }

    record MoveReply(long requestId, boolean ok, String error) implements WireMessage {
    }

    record Query(ActorId actor, long requestId) implements WireMessage {
    }

    record QueryReply(long requestId, boolean found, ActorId actor, String ownerNode, long epoch,
                      long version, byte[] state, int mailboxSize) implements WireMessage {
        public QueryReply(long requestId, boolean found, ActorId actor, String ownerNode,
                          long version, byte[] state, int mailboxSize) {
            this(requestId, found, actor, ownerNode, 0L, version, state, mailboxSize);
        }
    }

    record Ask(ActorId actor, long requestId, byte[] payload) implements WireMessage {
    }

    record AskReply(long requestId, boolean ok, String ownerNode, long epoch, byte[] payload,
                    String error) implements WireMessage {
    }

    record Delete(ActorId actor, long requestId) implements WireMessage {
    }

    record DeleteReply(long requestId, boolean ok, String error) implements WireMessage {
    }

    record Flush(ActorId actor, long requestId) implements WireMessage {
    }

    record FlushReply(long requestId, boolean ok, long version, String error) implements WireMessage {
    }

    /** A frame with a type byte this version does not know. Ignored for forward compatibility. */
    record Unknown(int type) implements WireMessage {
    }
}
