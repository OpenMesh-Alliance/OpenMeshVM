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
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;

class MigrationLossTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    /** Blocks on the first message, then processes each further message slowly. */
    static final class BlockingActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            ActorState state = context.state();
            try {
                if (state.readLong(0) == 0) {
                    entered.countDown();
                    release.await(10, TimeUnit.SECONDS);
                } else {
                    Thread.sleep(5);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
            state.writeLong(0, state.readLong(0) + 1);
        }
    }

    @Test
    void failedMovePreservesTheDrainedMailbox() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int deadPort = TestSupport.freePort();
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .peer("b", "127.0.0.1", deadPort)
                .actorType("blocking", BlockingActor::new)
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
