package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class LocalActorTest {

    @Test
    void processesMessagesInOrderAndKeepsStateOffHeap() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);

            for (long i = 1; i <= 10; i++) {
                node.tell(actor, CounterActor.delta(i));
            }

            TestSupport.awaitValue(node, actor, 55);
            StateSnapshot snapshot = node.queryState(actor);
            assertEquals(10, snapshot.version(), "one version bump per processed message");
            assertEquals("a", snapshot.ownerNode());
            assertTrue(snapshot.state().length >= Long.BYTES);
        }
    }

    @Test
    void rejectsUnknownActorTypeAndDuplicateActor() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            assertThrows(IllegalArgumentException.class,
                    () -> node.createActor("x", "missing", false));
            node.createActor("counter-1", CounterActor.TYPE, false);
            assertThrows(IllegalStateException.class,
                    () -> node.createActor("counter-1", CounterActor.TYPE, false));
        }
    }

    @Test
    void queryOnUnknownActorFails() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            assertThrows(IllegalStateException.class,
                    () -> node.queryState(ActorId.of("nobody")));
        }
    }
}
