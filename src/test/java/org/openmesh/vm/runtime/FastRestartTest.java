package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

/**
 * A node that restarts faster than the failure timeout never looks dead to its peers. Its new
 * heartbeat incarnation must still trigger recovery of the durable actors it lost.
 */
class FastRestartTest {

    @Test
    void aRestartFasterThanTheFailureTimeoutRecoversDurableActors() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .build();
        OpenMeshNode restarted = null;
        try {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b") && b.isAlive("a"),
                    "peer contact");
            ActorId actor = b.createActor("counter-1", CounterActor.TYPE, true);
            b.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(b, actor, 5);
            b.flush(actor);
            TestSupport.await(TestSupport.WAIT, () -> a.replicaData(actor).isPresent(),
                    "replica on a");

            b.crash();
            Thread.sleep(100);
            restarted = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA)
                    .build();
            restarted.start();

            OpenMeshNode recovered = restarted;
            TestSupport.await(Duration.ofSeconds(10), () -> {
                try {
                    return CounterActor.value(recovered.queryState(actor).state()) == 5;
                } catch (RuntimeException e) {
                    return false;
                }
            }, "the restarted node to serve the durable actor again");
            TestSupport.await(Duration.ofSeconds(10), () -> recovered.placement(actor).isPresent(),
                    "the restarted node to receive the directory");
            assertEquals("a", a.placement(actor).orElseThrow().nodeId(),
                    "the surviving replica should have been promoted");
        } finally {
            if (restarted != null) {
                restarted.close();
            }
            a.close();
            b.close();
        }
    }
}
