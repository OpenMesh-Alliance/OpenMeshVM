package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorUnavailableException;

class DeleteTest {

    @Test
    void aDeletedActorFreesItsBlockAndCanBeRecreated() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("session-delete", "echo", false, 4096);
            assertEquals(1, node.health().allocatedBlocks());

            assertTrue(node.deleteActor(actor, Duration.ofSeconds(1)));
            assertEquals(0, node.health().allocatedBlocks());
            assertEquals(0, node.localCellCount());
            assertTrue(node.placement(actor).orElseThrow().deleted());
            assertFalse(node.deleteActor(actor, Duration.ofSeconds(1)));

            assertThrows(ActorUnavailableException.class,
                    () -> node.ask(actor, new byte[0], Duration.ofSeconds(1)));

            ActorId recreated = node.createActor("session-delete", "echo", false, 4096);
            assertEquals(3, node.placement(recreated).orElseThrow().epoch(),
                    "re-create must advance past the tombstone");
            assertEquals(0, node.queryState(recreated).version());
        }
    }

    @Test
    void aTimedOutFreezeLeavesTheActorOwnedAndDeletable() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("blocking", () -> new TestActors.Blocking(entered, release))
                .build()) {
            node.start();
            ActorId actor = node.createActor("delete-blocked", "blocking", false, 4096);
            node.tell(actor, new byte[] {1});
            assertTrue(entered.await(2, TimeUnit.SECONDS), "the actor must be processing");

            assertThrows(IllegalStateException.class,
                    () -> node.deleteActor(actor, Duration.ofMillis(50)));
            assertEquals(1, node.localCellCount(), "a failed delete must not orphan the cell");
            assertEquals(1, node.health().allocatedBlocks(), "the block must still be owned");

            release.countDown();
            assertTrue(node.deleteActor(actor, Duration.ofSeconds(2)));
            assertEquals(0, node.localCellCount());
        }
    }
}
