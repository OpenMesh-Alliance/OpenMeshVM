package org.openmesh.vm.runtime;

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

class HealthNonBlockingTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class BlockingActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            context.state().writeLong(0, context.state().readLong(0) + 1);
        }
    }

    @Test
    void healthCompletesWhileAnActorIsBusy() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("blocking", BlockingActor::new)
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocker", "blocking", true);
            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();
            NodeHealth health = node.health();
            long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

            assertTrue(elapsedMs < 100, "health took " + elapsedMs + " ms");
            assertTrue(health.localActors() == 1);
            assertTrue(health.unreplicatedDurableActors() >= 0);
            release.countDown();
        }
    }
}
