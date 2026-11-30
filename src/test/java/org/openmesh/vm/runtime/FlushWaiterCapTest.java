package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class FlushWaiterCapTest {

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
    void pendingFlushesAreCappedInsteadOfGrowingWithoutBound() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("gate", Gate::new)
                .maxFlushWaiters(2)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .actorType("gate", Gate::new)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "replica node to join");
            ActorId actor = a.createActor("gate-1", "gate", true);
            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().unreplicatedDurableActors() == 0,
                    "durable actor to get a replica");

            a.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 4; i++) {
                a.tell(actor, new byte[0]);
            }

            ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor();
            try {
                CountDownLatch start = new CountDownLatch(1);
                List<Future<String>> results = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    results.add(callers.submit(() -> {
                        start.await();
                        try {
                            a.flush(actor, Duration.ofMillis(500));
                            return "ok";
                        } catch (IllegalStateException e) {
                            return e.getMessage();
                        }
                    }));
                }
                start.countDown();
                int rejected = 0;
                List<String> outcomes = new ArrayList<>();
                for (Future<String> result : results) {
                    String outcome = result.get(10, TimeUnit.SECONDS);
                    outcomes.add(outcome);
                    if (outcome.contains("too many pending flushes")) {
                        rejected++;
                    }
                }
                assertTrue(rejected >= 5, "expected the cap to reject waiters; outcomes="
                        + outcomes);
            } finally {
                callers.shutdownNow();
                release.countDown();
            }

            TestSupport.await(TestSupport.WAIT, () -> a.health().pendingFlushes() == 0,
                    "flush waiters to be released");
            a.flush(actor, Duration.ofSeconds(5));
        }
    }
}
