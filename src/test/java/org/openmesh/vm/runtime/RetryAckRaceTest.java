package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class RetryAckRaceTest {

    @Test
    void ackedTellsDoNotResurrectUnderRetryPressure() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .retryInterval(Duration.ofMillis(1))
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .retryInterval(Duration.ofMillis(1))
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
            ActorId actor = b.createActor("counter-1", CounterActor.TYPE, false);
            TestSupport.await(TestSupport.WAIT,
                    () -> a.placement(actor).map(p -> p.nodeId().equals("b")).orElse(false),
                    "placement to reach a");

            int total = 100;
            for (int i = 0; i < total; i++) {
                a.tell(actor, CounterActor.delta(1));
            }

            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (System.nanoTime() < deadline) {
                try {
                    if (CounterActor.value(b.queryState(actor).state()) == total) {
                        break;
                    }
                } catch (RuntimeException ignored) {
                    // actor temporarily busy
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            assertEquals(total, CounterActor.value(b.queryState(actor).state()),
                    "all tells must be acknowledged exactly once");
            TestSupport.await(TestSupport.WAIT, () -> a.health().pendingTells() == 0,
                    "acknowledged tells to leave the pending table");
            assertEquals(0, a.health().pendingTells());
        }
    }
}
