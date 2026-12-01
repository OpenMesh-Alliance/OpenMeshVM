package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class MoveLimitTest {

    @Test
    void excessInFlightMovesFailBeforeFreezingTheActor() throws Exception {
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", portB)
                .peer("c", "127.0.0.1", TestSupport.freePort())
                .maxMoves(1)
                .callTimeout(Duration.ofSeconds(3))
                .build()) {
            a.start();
            ActorId first = a.createActor("first", CounterActor.TYPE, false);
            ActorId second = a.createActor("second", CounterActor.TYPE, false);

            try (TestPeer b = TestPeer.connect("b", a.port())) {
                b.send(new WireMessage.Heartbeat("b", 1));
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");

                CompletableFuture<Void> moving = CompletableFuture.runAsync(
                        () -> a.move(first, "b", Duration.ofSeconds(3)));
                TestSupport.await(TestSupport.WAIT, () -> a.health().pendingMoves() == 1,
                        "first move to freeze");

                assertThrows(IllegalStateException.class,
                        () -> a.move(second, "c", Duration.ofMillis(500)));
                assertTrue(a.placement(second).isPresent());
                assertEquals("a", a.placement(second).orElseThrow().nodeId());

                // Do not wait for the first move; close ends it.
                moving.cancel(true);
            }
        }
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
