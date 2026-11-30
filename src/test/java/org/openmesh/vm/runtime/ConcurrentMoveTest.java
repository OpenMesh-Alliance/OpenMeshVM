package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class ConcurrentMoveTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class Gate implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            if (context.state().readLong(0) == 0) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            context.state().writeLong(0, context.state().readLong(0) + 1);
        }
    }

    @Test
    void aSecondConcurrentMoveIsRejected() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("c", "127.0.0.1", portC)
                .actorType("gate", Gate::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .peer("c", "127.0.0.1", portC)
                     .actorType("gate", Gate::new)
                     .build();
             OpenMeshNode c = TestSupport.counterNode("c", portC)
                     .peer("a", "127.0.0.1", portA)
                     .peer("b", "127.0.0.1", portB)
                     .actorType("gate", Gate::new)
                     .build()) {
            a.start();
            b.start();
            c.start();
            ActorId actor = a.createActor("gate-1", "gate", false);
            a.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> {
                try {
                    a.move(actor, "b", Duration.ofSeconds(2));
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            });
            CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> {
                try {
                    a.move(actor, "c", Duration.ofSeconds(2));
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            });
            Thread.sleep(200);
            release.countDown();

            List<Boolean> results = Stream.of(first, second)
                    .map(CompletableFuture::join).toList();
            assertEquals(1, results.stream().filter(Boolean::booleanValue).count(),
                    "exactly one move must succeed");

            TestSupport.await(Duration.ofSeconds(5),
                    () -> a.localCellCount() == 0
                            && b.localCellCount() + c.localCellCount() == 1,
                    "exactly one live copy after the race");
        }
    }
}
