package org.openmesh.vm.runtime;

import java.util.List;
import org.openmesh.vm.store.StoreStats;
import org.openmesh.vm.store.StoreStats;

/**
 * Point-in-time operational view of a node.
 *
 * <p>Counts are advisory snapshots taken without stopping the node; they are meant for health
 * endpoints and the CLI, not for invariants. Ages are milliseconds and may be 0 when nothing is
 * pending. {@link #store()} is {@code null} when the store is not enabled on this node.</p>
 */
public record NodeHealth(String nodeId, boolean started, boolean closed, int localActors,
                         int heldReplicas, int unreplicatedDurableActors, int peers,
                         int alivePeers, int deadPeers, List<String> deadPeerIds,
                         long oldestDeadPeerAgeMillis, int pendingTells,
                         long oldestPendingTellAgeMillis, int pendingPushes, int pendingMoves,
                         int directoryEntries, int pendingFlushes,
                         long oldestPendingFlushAgeMillis, int unsyncedMailboxes,
                         int replicationLagActors, int mailboxDepth, int outboundQueueDepth,
                         long droppedFrames, long inboundDroppedFrames,
                         long inboundRejections, long acceptFailures,
                         long outboundQueuedBytes, int pendingRepairs,
                         long oldestPendingRepairAgeMillis, int allocatedBlocks, int slabCount,
                         long mailboxRejected, long endpointDropped, long askTimeouts,
                         int tombstones, StoreStats store) {
}
