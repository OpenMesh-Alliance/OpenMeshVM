package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class LocalTimeoutTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class Gate implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void localQueryAndFlushHonourTheirDeadline() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("gate", Gate::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            ActorId actor = a.createActor("gate-1", "gate", true);
            a.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();
            assertThrows(IllegalStateException.class,
                    () -> a.queryState(actor, Duration.ofMillis(100)));
            assertThrows(IllegalStateException.class,
                    () -> a.flush(actor, Duration.ofMillis(100)));
            long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
            assertTrue(elapsedMs < 1_000, "calls took " + elapsedMs + " ms");
            release.countDown();
        }
    }
}
