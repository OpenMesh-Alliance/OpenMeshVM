package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

class DirectoryTest {

    private static final ActorId ACTOR = ActorId.of("actor-1");

    @Test
    void higherEpochWins() {
        Directory directory = new Directory();
        assertTrue(directory.apply(new Placement(ACTOR, "a", 1, true, "counter")));
        assertTrue(directory.apply(new Placement(ACTOR, "b", 2, true, "counter")));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
    }

    @Test
    void equalEpochTieBreaksByGreaterNodeId() {
        Directory directory = new Directory();
        directory.apply(new Placement(ACTOR, "a", 3, true, "counter"));
        assertTrue(directory.apply(new Placement(ACTOR, "b", 3, true, "counter")));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
        assertFalse(directory.apply(new Placement(ACTOR, "a", 3, true, "counter")));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
    }

    @Test
    void lowerEpochAndIdenticalPlacementDoNotChangeTheDirectory() {
        Directory directory = new Directory();
        Placement placement = new Placement(ACTOR, "b", 4, true, "counter");
        directory.apply(placement);
        assertFalse(directory.apply(new Placement(ACTOR, "a", 3, true, "counter")));
        assertFalse(directory.apply(placement));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
    }
}
