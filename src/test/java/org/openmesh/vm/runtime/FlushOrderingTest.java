package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A remote flush is the state+mailbox barrier. It must observe every frame the same peer sent
 * before it, so a tell cannot be overtaken by the flush that is supposed to cover it.
 */
class FlushOrderingTest {

    private static final int ROUNDS = 50;

    @Test
    void aRemoteFlushObservesAPriorTellFromTheSamePeer() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int probePort = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("probe", "127.0.0.1", probePort)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            TestSupport.await(TestSupport.WAIT, () -> {
                NodeHealth health = a.health();
                return a.isReplicated(actor) && health.replicationLagActors() == 0;
            }, "actor to be replicated");

            try (TestPeer probe = TestPeer.connect("probe", a.port())) {
                for (int round = 0; round < ROUNDS; round++) {
                    long messageId = 1_000 + round;
                    long requestId = 5_000 + round;
                    probe.send(new WireMessage.Tell(actor, messageId, CounterActor.delta(1)));
                    probe.send(new WireMessage.Flush(actor, requestId));

                    boolean tellAcked = false;
                    boolean flushReplied = false;
                    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                    while ((!tellAcked || !flushReplied) && System.nanoTime() < deadline) {
                        WireMessage reply = probe.receive();
                        if (reply instanceof WireMessage.TellAck ack
                                && ack.messageId() == messageId) {
                            tellAcked = true;
                        }
                        if (reply instanceof WireMessage.FlushReply flushReply
                                && flushReply.requestId() == requestId) {
                            flushReplied = true;
                            assertTrue(tellAcked, "round " + round
                                    + ": the flush reply overtook the tell acknowledgement");
                            assertTrue(flushReply.ok(), "round " + round + ": flush failed: "
                                    + flushReply.error());
                        }
                    }
                    assertTrue(tellAcked && flushReplied,
                            "round " + round + ": missing replies");
                }
            }
        }
    }
}
