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
import org.openmesh.vm.api.Message;

class MoveTargetDeathDuringFreezeTest {

    private static volatile CountDownLatch started = new CountDownLatch(1);

    static final class BlockingActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            long value = context.state().readLong(0);
            if (value == 0) {
                started.countDown();
                sleep();
            }
            context.state().writeLong(0, value + 1);
        }

        private static void sleep() {
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void targetDeathDuringFreezeRestoresTheActor() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("blocking", BlockingActor::new)
                .build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("blocking", BlockingActor::new)
                .build();
        try {
            a.start();
            b.start();
            TestSupport.awaitContact(a, "b");
            started = new CountDownLatch(1);
            ActorId actor = a.createActor("blocking-1", "blocking");
            a.tell(actor, new byte[0]);
            assertTrue(started.await(5, TimeUnit.SECONDS), "actor starts processing");

            CompletableFuture<Void> move = CompletableFuture.runAsync(
                    () -> a.move(actor, "b", Duration.ofSeconds(5)));
            Thread.sleep(200);
            b.crash();

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> move.get(10, TimeUnit.SECONDS));
            Throwable cause = failure.getCause();
            assertTrue(cause instanceof IllegalStateException
                            || cause.getCause() instanceof IllegalStateException,
                    "move fails cleanly: " + cause);

            a.tell(actor, new byte[0]);
            TestSupport.awaitValue(a, actor, 2);
            assertEquals(2, value(a, actor));
        } finally {
            a.close();
            b.close();
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        byte[] state = node.queryState(actor).state();
        return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
    }
}
