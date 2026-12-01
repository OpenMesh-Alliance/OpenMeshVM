package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
