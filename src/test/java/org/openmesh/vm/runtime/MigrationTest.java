package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class MigrationTest {

    @Test
    void movesActorByteIdenticallyAndContinuesProcessing() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer b to contact");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            a.tell(actor, CounterActor.delta(3));
            a.tell(actor, CounterActor.delta(4));
            TestSupport.awaitValue(a, actor, 7);
            a.flush(actor);

            StateSnapshot before = a.queryState(actor);
            assertEquals(7, CounterActor.value(before.state()));

            a.move(actor, "b");

            assertEquals("b", a.placement(actor).orElseThrow().nodeId());
            assertEquals("b", b.placement(actor).orElseThrow().nodeId());
            StateSnapshot after = b.queryState(actor);
            assertEquals(before.version(), after.version(), "message version survives the move");
            assertArrayEquals(before.state(), after.state(), "state must move byte-for-byte");
            assertEquals(7, CounterActor.value(after.state()));
            assertEquals(0, a.localCellCount(), "the old owner must drop the actor");

            a.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(b, actor, 12);

            b.move(actor, "a");
            assertEquals("a", a.placement(actor).orElseThrow().nodeId());
            assertEquals(12, CounterActor.value(a.queryState(actor).state()));
            assertEquals(0, b.localCellCount());

            // Non-owner initiates the move: exercises the MOVE request/reply path.
            b.move(actor, "b");
            assertEquals("b", a.placement(actor).orElseThrow().nodeId());
            assertEquals(12, CounterActor.value(b.queryState(actor).state()));
            assertEquals(0, a.localCellCount());
        }
    }

    @Test
    void rejectsMoveToUnknownOrSameNode() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB).build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA).build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, false);

            assertThrows(IllegalArgumentException.class, () -> a.move(actor, "ghost"));
            assertThrows(IllegalArgumentException.class, () -> a.move(actor, "a"));
            assertTrue(a.placement(actor).isPresent());
            assertEquals(1, a.localCellCount(), "failed moves must leave the actor in place");
        }
    }
}
