package org.openmesh.vm.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.openmesh.vm.api.ActorId;

/**
 * Assigns missing replicas to local actors and repairs actors whose replica node died. Work is
 * bounded to {@link #BATCH} full snapshots per task so a large cluster cannot turn one join or
 * failure into an unbounded outbound burst.
 */
final class ReplicaRepair {

    interface Context {
        boolean isClosed();

        Collection<ActorCell> cells();

        String chooseReplica(ActorId actor);

        void sendSync(ActorCell cell, boolean includeMailbox);

        void failFlushWaiters(ActorId actor, String reason);

        void runNow(Runnable task);

        void schedule(Runnable task);
    }

    private static final System.Logger LOG = System.getLogger(ReplicaRepair.class.getName());
    private static final int BATCH = 64;

    private final String nodeId;
    private final Context context;

    ReplicaRepair(String nodeId, Context context) {
        this.nodeId = nodeId;
        this.context = context;
    }

    void schedule() {
        try {
            context.runNow(this::assignMissing);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "replica assignment skipped during shutdown");
        }
    }

    private void assignMissing() {
        int assigned = 0;
        for (ActorCell cell : context.cells()) {
            if (cell.replicaNode() != null || context.isClosed()) {
                continue;
            }
            String replica = context.chooseReplica(cell.id());
            if (replica == null) {
                continue;
            }
            cell.replicaNode(replica);
            LOG.log(System.Logger.Level.INFO,
                    "[" + nodeId + "] assigned replica " + replica + " to " + cell.id());
            context.sendSync(cell, true);
            if (++assigned >= BATCH) {
                scheduleLater(this::assignMissing);
                return;
            }
        }
    }

    private void scheduleLater(Runnable task) {
        try {
            context.schedule(task);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "replica assignment skipped during shutdown");
        }
    }

    void handleDeath(String deadNode) {
        List<ActorCell> affected = new ArrayList<>();
        for (ActorCell cell : context.cells()) {
            if (deadNode.equals(cell.replicaNode())) {
                affected.add(cell);
            }
        }
        repairBatch(affected, 0, deadNode);
    }

    private void repairBatch(List<ActorCell> affected, int start, String deadNode) {
        int end = Math.min(start + BATCH, affected.size());
        for (int i = start; i < end; i++) {
            ActorCell cell = affected.get(i);
            if (context.isClosed() || !deadNode.equals(cell.replicaNode())) {
                continue;
            }
            String replacement = context.chooseReplica(cell.id());
            cell.replicaNode(replacement);
            if (replacement != null) {
                LOG.log(System.Logger.Level.INFO,
                        "actor " + cell.id() + " switched replica from " + deadNode
                                + " to " + replacement);
                context.sendSync(cell, true);
            } else {
                LOG.log(System.Logger.Level.WARNING,
                        "actor " + cell.id() + " lost its replica " + deadNode
                                + " and has no replacement; it is no longer durable");
                context.failFlushWaiters(cell.id(),
                        "replica " + deadNode + " died and no replacement is available");
            }
        }
        if (end < affected.size()) {
            scheduleLater(() -> repairBatch(affected, end, deadNode));
        }
    }
}
