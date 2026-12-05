package org.openmesh.vm.runtime;

import java.util.List;
import java.util.Objects;
import org.openmesh.vm.store.StoreStats;
import org.openmesh.vm.transport.WireMessage;

/**
 * Maps the runtime's {@link NodeHealth} to the transport-level {@link WireMessage.WireHealth}.
 *
 * <p>The transport must not depend on {@code runtime} or {@code store}, so this is the only place
 * where the two shapes meet. Identity and bounds are already validated by the wire record and the
 * caller; this class only maps fields.</p>
 */
final class HealthWire {

    private HealthWire() {
    }

    static WireMessage.WireHealth toWire(NodeHealth health) {
        Objects.requireNonNull(health, "health");
        return new WireMessage.WireHealth(health.nodeId(), health.started(), health.closed(),
                health.localActors(), health.heldReplicas(), health.unreplicatedDurableActors(),
                health.peers(), health.alivePeers(), health.deadPeers(),
                health.deadPeerIds(), health.oldestDeadPeerAgeMillis(), health.pendingTells(),
                health.oldestPendingTellAgeMillis(), health.pendingPushes(), health.pendingMoves(),
                health.directoryEntries(), health.pendingFlushes(),
                health.oldestPendingFlushAgeMillis(), health.unsyncedMailboxes(),
                health.replicationLagActors(), health.mailboxDepth(), health.outboundQueueDepth(),
                health.droppedFrames(), health.inboundDroppedFrames(), health.inboundRejections(),
                health.acceptFailures(), health.outboundQueuedBytes(), health.pendingRepairs(),
                health.oldestPendingRepairAgeMillis(), health.allocatedBlocks(),
                health.slabCount(), health.mailboxRejected(), health.endpointDropped(),
                health.askTimeouts(), health.tombstones(),
                health.store() == null ? null : toWire(health.store()));
    }

    static NodeHealth fromWire(WireMessage.WireHealth wire) {
        Objects.requireNonNull(wire, "wire");
        return new NodeHealth(wire.nodeId(), wire.started(), wire.closed(), wire.localActors(),
                wire.heldReplicas(), wire.unreplicatedDurableActors(), wire.peers(),
                wire.alivePeers(), wire.deadPeers(), List.copyOf(wire.deadPeerIds()),
                wire.oldestDeadPeerAgeMillis(), wire.pendingTells(),
                wire.oldestPendingTellAgeMillis(), wire.pendingPushes(), wire.pendingMoves(),
                wire.directoryEntries(), wire.pendingFlushes(),
                wire.oldestPendingFlushAgeMillis(), wire.unsyncedMailboxes(),
                wire.replicationLagActors(), wire.mailboxDepth(), wire.outboundQueueDepth(),
                wire.droppedFrames(), wire.inboundDroppedFrames(), wire.inboundRejections(),
                wire.acceptFailures(), wire.outboundQueuedBytes(), wire.pendingRepairs(),
                wire.oldestPendingRepairAgeMillis(), wire.allocatedBlocks(), wire.slabCount(),
                wire.mailboxRejected(), wire.endpointDropped(), wire.askTimeouts(),
                wire.tombstones(), fromWire(wire.store()));
    }

    private static WireMessage.WireStoreStats toWire(StoreStats store) {
        return new WireMessage.WireStoreStats(store.keys(), store.bytes(), store.shards(),
                store.readyShards(), store.syncShards(), store.replicas(), store.deltasOut(),
                store.deltasDropped(), store.hints(), store.hintBytes(), store.repairs(),
                store.repairAgeMillis(), store.digestBytes(), store.collections(),
                store.indexBytes(), store.sweeps(), store.liveNodes());
    }

    private static StoreStats fromWire(WireMessage.WireStoreStats store) {
        if (store == null) {
            return null;
        }
        return new StoreStats(store.keys(), store.bytes(), store.shards(), store.readyShards(),
                store.syncShards(), store.replicas(), store.deltasOut(), store.deltasDropped(),
                store.hints(), store.hintBytes(), store.repairs(), store.repairAgeMillis(),
                store.digestBytes(), store.collections(), store.indexBytes(), store.sweeps(),
                store.liveNodes());
    }
}
