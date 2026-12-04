package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

class TombstoneGcTest {

    private static final ActorId ACTOR = ActorId.of("session-gc");

    @Test
    void tombstonesExpireButLivePlacementsSurvive() {
        AtomicLong clock = new AtomicLong(1_000);
        Directory directory = new Directory(clock::get);

        directory.apply(new Placement(ACTOR, "a", 1, true, "session", 4096, false));
        directory.apply(new Placement(ACTOR, "a", 2, true, "session", 4096, true));
        clock.addAndGet(10);

        directory.gcTombstones(5);
        assertTrue(directory.get(ACTOR).isEmpty(), "an expired tombstone is collected");

        directory.apply(new Placement(ACTOR, "b", 3, true, "session", 4096, false));
        clock.addAndGet(100);
        directory.gcTombstones(5);
        assertTrue(directory.get(ACTOR).isPresent(), "a live placement is never collected");
    }
}
