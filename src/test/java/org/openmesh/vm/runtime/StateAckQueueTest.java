package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class StateAckQueueTest {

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
    void anAckForABusyActorDoesNotBlockOtherPeerTraffic() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .actorType("gate", Gate::new)
                .build()) {
            node.start();
            try (TestPeer x = TestPeer.connect("x", node.port())) {
                x.send(new WireMessage.Heartbeat("x", 1));
                TestSupport.await(TestSupport.WAIT, () -> node.isAlive("x"), "peer contact");

                ActorId gate = node.createActor("gate-1", "gate", true);
                ActorId counter = node.createActor("counter-1", CounterActor.TYPE, false);
                node.tell(gate, new byte[0]);
                assertTrue(entered.await(5, TimeUnit.SECONDS));

                x.send(new WireMessage.StateAck(gate, 0));
                x.send(new WireMessage.Tell(counter, 7, CounterActor.delta(1)));

                TestSupport.await(Duration.ofSeconds(2),
                        () -> CounterActor.value(node.queryState(counter).state()) == 1,
                        "tell to a healthy actor while the ack waits for the gate");
            } finally {
                release.countDown();
            }
        }
    }
}
