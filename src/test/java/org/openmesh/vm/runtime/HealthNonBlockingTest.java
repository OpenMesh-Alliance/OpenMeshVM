package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class HealthNonBlockingTest {

    @Test
    void healthCompletesWhileAnActorIsBusy() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Blocking blocking = new TestActors.Blocking(entered, release);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("blocking", () -> blocking)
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
