package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class MigrationLossTest {

    @Test
    void failedMovePreservesTheDrainedMailbox() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // Blocks on the first message, then processes each further message slowly.
        TestActors.Gate blocking = new TestActors.Gate(entered, release, 5);
        int deadPort = TestSupport.freePort();
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .peer("b", "127.0.0.1", deadPort)
                .actorType("blocking", () -> blocking)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(800))
                .callTimeout(Duration.ofSeconds(2))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocker", "blocking", false);

            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS), "first message must block");

            for (int i = 0; i < 100; i++) {
                node.tell(actor, new byte[0]);
            }

            CompletableFuture<Void> moving = CompletableFuture.runAsync(() -> node.move(actor, "b"));
            Thread.sleep(200); // let the move freeze and drain the queued messages
            release.countDown();

            assertThrows(ExecutionException.class,
                    () -> moving.get(10, TimeUnit.SECONDS),
                    "move to a dead peer must fail");

            TestSupport.await(TestSupport.WAIT, () -> value(node, actor) == 101,
                    "all 101 messages to be processed on the original owner");
            assertEquals(101, value(node, actor));
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        try {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
