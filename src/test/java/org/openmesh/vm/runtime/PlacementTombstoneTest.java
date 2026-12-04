package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

class PlacementTombstoneTest {

    private static final ActorId ACTOR = ActorId.of("session-1");

    @Test
    void aTombstoneWinsOverAStalePlacementAndKeepsTheCapacity() {
        Directory directory = new Directory();

        directory.apply(new Placement(ACTOR, "a", 1, true, "session", 4096, false));
        directory.apply(new Placement(ACTOR, "a", 2, true, "session", 4096, true));

        Placement tombstone = directory.get(ACTOR).orElseThrow();
        assertTrue(tombstone.deleted());
        assertEquals(4096, tombstone.stateCapacity());

        directory.apply(new Placement(ACTOR, "b", 1, true, "session", 4096, false));
        assertTrue(directory.get(ACTOR).orElseThrow().deleted(),
                "a lower epoch must not resurrect the actor");

        directory.apply(new Placement(ACTOR, "b", 3, true, "session", 16384, false));
        Placement recreated = directory.get(ACTOR).orElseThrow();
        assertFalse(recreated.deleted());
        assertEquals(3, recreated.epoch());
        assertEquals(16384, recreated.stateCapacity());
    }
}
