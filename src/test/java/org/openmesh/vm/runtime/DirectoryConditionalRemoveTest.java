package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/** Removing dead-node placements must never delete a placement that moved on in the meantime. */
class DirectoryConditionalRemoveTest {

    @Test
    void removingADeadNodePlacementKeepsANewerPromotion() {
        Directory directory = new Directory();
        ActorId actor = ActorId.of("counter-1");
        Placement dead = new Placement(actor, "a", 1, false, CounterActor.TYPE);
        directory.apply(dead);

        // A promotion lands between the snapshot and the removal of the dead-node entry.
        Placement promoted = new Placement(actor, "b", 2, false, CounterActor.TYPE);
        directory.apply(promoted);
        assertFalse(directory.removeIf(actor, "a", 1),
                "the stale placement must not match the current one");

        assertEquals(promoted, directory.get(actor).orElseThrow(),
                "the promoted placement must survive the cleanup");
    }

    @Test
    void removingTheCurrentDeadNodePlacementSucceeds() {
        Directory directory = new Directory();
        ActorId actor = ActorId.of("counter-1");
        Placement dead = new Placement(actor, "a", 1, false, CounterActor.TYPE);
        directory.apply(dead);

        assertTrue(directory.removeIf(actor, "a", 1));
        assertTrue(directory.get(actor).isEmpty());
    }
}
