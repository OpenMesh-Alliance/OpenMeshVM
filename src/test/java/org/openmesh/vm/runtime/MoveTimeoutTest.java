package org.openmesh.vm.runtime;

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

class MoveTimeoutTest {

    @Test
    void theCallerTimeoutBoundsTheFreezeAndTheActorRecovers() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Gate blocking = new TestActors.Gate(entered, release);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .actorType("blocking", () -> blocking)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(800))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocker", "blocking", false);
            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();
            CompletableFuture<Void> moving = CompletableFuture.runAsync(
                    () -> node.move(actor, "b", Duration.ofMillis(200)));
            assertThrows(ExecutionException.class,
                    () -> moving.get(2, TimeUnit.SECONDS),
                    "the move must fail while the actor is still blocked");
            long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
            assertTrue(elapsedMs < 1_500, "move took " + elapsedMs + " ms");

            release.countDown();
            node.tell(actor, new byte[0]);
            TestSupport.await(TestSupport.WAIT,
                    () -> value(node, actor) == 2, "actor to process both messages");
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        byte[] state = node.queryState(actor).state();
        return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
    }
}
