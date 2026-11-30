package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class MoveTimeoutTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class BlockingActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            try {
                if (context.state().readLong(0) == 0) {
                    entered.countDown();
                    release.await(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            context.state().writeLong(0, context.state().readLong(0) + 1);
        }
    }

    @Test
    void theCallerTimeoutBoundsTheFreezeAndTheActorRecovers() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .actorType("blocking", BlockingActor::new)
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
