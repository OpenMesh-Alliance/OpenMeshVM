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
        directory.apply(new Placement(ACTOR, "a", 1, true, "counter"));
        directory.apply(new Placement(ACTOR, "b", 2, true, "counter"));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
    }

    @Test
    void equalEpochTieBreaksByGreaterNodeId() {
        Directory directory = new Directory();
        directory.apply(new Placement(ACTOR, "a", 3, true, "counter"));
        directory.apply(new Placement(ACTOR, "b", 3, true, "counter"));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
        directory.apply(new Placement(ACTOR, "a", 3, true, "counter"));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
    }

    @Test
    void conditionalRemoveKeepsANewerPlacement() {
        Directory directory = new Directory();
        Placement old = new Placement(ACTOR, "a", 1, true, "counter");
        Placement newer = new Placement(ACTOR, "b", 2, true, "counter");
        directory.apply(old);
        directory.apply(newer);
        assertFalse(directory.remove(ACTOR, old), "stale placement must not remove the newer one");
        assertEquals(newer, directory.get(ACTOR).orElseThrow());
        assertTrue(directory.remove(ACTOR, newer));
        assertTrue(directory.get(ACTOR).isEmpty());
    }

    @Test
    void lowerEpochAndIdenticalPlacementDoNotChangeTheDirectory() {
        Directory directory = new Directory();
        Placement placement = new Placement(ACTOR, "b", 4, true, "counter");
        directory.apply(placement);
        directory.apply(new Placement(ACTOR, "a", 3, true, "counter"));
        assertEquals("b", directory.get(ACTOR).orElseThrow().nodeId());
        directory.apply(placement);
        assertEquals(1, directory.version(),
                "only the first real change bumps the version");
    }

    @Test
    void theVersionBumpsExactlyOncePerRealChange() {
        Directory directory = new Directory();
        assertEquals(0, directory.version());
        directory.apply(new Placement(ACTOR, "a", 1, true, "counter"));
        assertEquals(1, directory.version());
        directory.apply(new Placement(ACTOR, "a", 1, true, "counter"));
        assertEquals(1, directory.version(), "an identical placement is not a change");
        directory.apply(new Placement(ACTOR, "b", 1, true, "counter"));
        assertEquals(2, directory.version(), "a higher node id at the same epoch is a change");
        directory.apply(new Placement(ACTOR, "b", 2, true, "counter"));
        assertEquals(3, directory.version());
    }
}
