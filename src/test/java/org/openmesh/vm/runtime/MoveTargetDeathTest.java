package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.transport.WireMessage;

class MoveTargetDeathTest {

    @Test
    void aTargetDyingBeforeTheLateMailboxAckLeavesTheSourceServing() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Gate gate = new TestActors.Gate(entered, release);
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", portB)
                .actorType("gate", () -> gate)
                .failureTimeout(Duration.ofMillis(300))
                .callTimeout(Duration.ofSeconds(5))
                .build()) {
            a.start();
            ActorId actor = a.createActor("gate-1", "gate", false);
            a.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 3; i++) {
                a.tell(actor, new byte[0]);
            }

            CompletableFuture<Void> moving = null;
            try (TestPeer b = TestPeer.connect("b", a.port())) {
                moving = CompletableFuture.runAsync(
                        () -> a.move(actor, "b", Duration.ofSeconds(5)));
                release.countDown();

                WireMessage message;
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.Transfer));

                for (int i = 0; i < 5; i++) {
                    a.tell(actor, new byte[0]);
                }
                b.send(new WireMessage.TransferAck(actor,
                        ((WireMessage.Transfer) message).epoch()));

                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.MailboxPush));
                // Die after accepting the transfer and late mailbox, before the ack.
            }

            CompletableFuture<Void> failedMove = moving;
            assertThrows(ExecutionException.class,
                    () -> failedMove.get(5, TimeUnit.SECONDS),
                    "the move must fail when the target dies before the push ack");
            assertEquals(1, a.localCellCount(), "the source must remain the live copy");
            assertEquals("a", a.placement(actor).orElseThrow().nodeId());
            TestSupport.awaitValue(a, actor, 9);
        } finally {
            release.countDown();
        }
    }
}
