package org.openmesh.vm.runtime;

/**
 * Point-in-time operational view of a node.
 *
 * <p>Counts are advisory snapshots taken without stopping the node; they are meant for health
 * endpoints and the CLI, not for invariants.</p>
 */
public record NodeHealth(String nodeId, boolean started, boolean closed, int localActors,
                         int heldReplicas, int peers, int alivePeers, int deadPeers,
                         int pendingTells, int pendingPushes, int pendingMoves,
                         int directoryEntries, int pendingFlushes, int unsyncedMailboxes,
                         int replicationLagActors) {
}
