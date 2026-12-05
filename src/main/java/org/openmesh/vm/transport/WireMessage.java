package org.openmesh.vm.transport;

import java.util.List;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.api.Utf8;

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

    // ---- Health ----
    //
    // A health probe and its snapshot. The wire records carry plain values so the transport does
    // not depend on the runtime's NodeHealth or the store's StoreStats; the runtime maps between
    // them.

    record HealthRequest(long requestId, String nodeId) implements WireMessage {
        public HealthRequest {
            checkNodeId(nodeId);
        }
    }

    /** Reply to a {@link HealthRequest}; {@code health} is present exactly when {@code ok}. */
    record HealthReply(long requestId, boolean ok, String nodeId, String error, WireHealth health)
            implements WireMessage {
        public HealthReply {
            checkNodeId(nodeId);
            if (ok && health == null) {
                throw new IllegalArgumentException("a successful health reply must carry health");
            }
            if (!ok && health != null) {
                throw new IllegalArgumentException("a failed health reply must not carry health");
            }
        }
    }

    record WireHealth(String nodeId, boolean started, boolean closed, int localActors,
                      int heldReplicas, int unreplicatedDurableActors, int peers, int alivePeers,
                      int deadPeers, List<String> deadPeerIds, long oldestDeadPeerAgeMillis,
                      int pendingTells, long oldestPendingTellAgeMillis, int pendingPushes,
                      int pendingMoves, int directoryEntries, int pendingFlushes,
                      long oldestPendingFlushAgeMillis, int unsyncedMailboxes,
                      int replicationLagActors, int mailboxDepth, int outboundQueueDepth,
                      long droppedFrames, long inboundDroppedFrames, long inboundRejections,
                      long acceptFailures, long outboundQueuedBytes, int pendingRepairs,
                      long oldestPendingRepairAgeMillis, int allocatedBlocks, int slabCount,
                      long mailboxRejected, long endpointDropped, long askTimeouts, int tombstones,
                      WireStoreStats store) {
        public WireHealth {
            checkNodeId(nodeId);
            if (deadPeerIds.size() > Codec.MAX_HEALTH_PEERS) {
                throw new IllegalArgumentException("dead peer list exceeds "
                        + Codec.MAX_HEALTH_PEERS + " entries: " + deadPeerIds.size());
            }
            for (String peerId : deadPeerIds) {
                checkNodeId(peerId);
            }
        }
    }

    record WireStoreStats(long keys, long bytes, int shards, int readyShards, int syncShards,
                          int replicas, long deltasOut, long deltasDropped, long hints,
                          long hintBytes, long repairs, long repairAgeMillis, long digestBytes,
                          long collections, long indexBytes, long sweeps, int liveNodes) {
    }

    private static void checkNodeId(String nodeId) {
        int length = Utf8.encodedLength(nodeId);
        if (length > Codec.MAX_NODE_ID_BYTES) {
            throw new IllegalArgumentException("node or peer id exceeds "
                    + Codec.MAX_NODE_ID_BYTES + " UTF-8 bytes: " + length);
        }
    }

    // ---- Store (CRDT store plane) ----
    //
    // These frames belong to the node's store capability. The transport package must not depend
    // on org.openmesh.vm.store, so HLC stamps and version vectors travel as opaque byte[] and the
    // CRDT type, read mode and opcode travel as ints.

    record StoreHello(String nodeId, long storeEpoch, int replicaFactor, int shardCount,
                      List<Integer> codecIds) implements WireMessage {
    }

    record StoreOpId(String nodeId, long storeEpoch, long seq) implements WireMessage {
    }

    record StoreOp(StoreOpId opId, byte[] key, int opcode, byte[] delta) implements WireMessage {
    }

    record StoreOpAck(byte[] key, StoreOpId opId, boolean ok, String error) implements WireMessage {
    }

    record StoreRead(byte[] key, long requestId, int mode) implements WireMessage {
    }

    record StoreReadReply(long requestId, boolean found, int type, byte[] typeHlc, byte[] state,
                          byte[] versions, long deadline) implements WireMessage {
    }

    record StoreReadBatch(long requestId, int mode, List<byte[]> keys, int maxBytes)
            implements WireMessage {
    }

    record StoreReadBatchReply(long requestId, List<StoreReadReply> entries, boolean truncated)
            implements WireMessage {
    }

    record StoreShardDigest(long syncId, long rootHash, long[] shardHashes) implements WireMessage {
    }

    record StoreKeyDigest(long syncId, int shard, int cursor, List<StoreKeyDigestEntry> entries)
            implements WireMessage {
    }

    record StoreKeyDigestEntry(byte[] key, long stateHash) implements WireMessage {
    }

    record StoreState(long syncId, byte[] key, int type, byte[] typeHlc, byte[] state,
                      byte[] versions, long deadline) implements WireMessage {
    }

    record StoreStateAck(long syncId, byte[] key, byte[] versions) implements WireMessage {
    }

    record StoreRangeSync(long syncId, int reason, int shardFrom, int shardCount, int phase,
                          List<StoreState> entries) implements WireMessage {
    }

    record StoreRangeSyncAck(long syncId, int shardFrom, int shardCount, int phase)
            implements WireMessage {
    }

    /** A frame with a type byte this version does not know. Ignored for forward compatibility. */
    record Unknown(int type) implements WireMessage {
    }
}
