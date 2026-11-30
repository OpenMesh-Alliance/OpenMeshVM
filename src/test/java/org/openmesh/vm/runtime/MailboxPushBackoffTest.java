package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.transport.WireMessage;

class MailboxPushBackoffTest {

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
        }
    }

    @Test
    void aLostAckDoesNotResendTheWholeMailboxEveryTick() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int portB = TestSupport.freePort();
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .peer("b", "127.0.0.1", portB)
                .actorType("blocking", BlockingActor::new)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofSeconds(5))
                .retryInterval(Duration.ofMillis(20))
                .callTimeout(Duration.ofSeconds(2))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocker", "blocking", false);
            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            for (int i = 0; i < 10; i++) {
                node.tell(actor, new byte[16]);
            }

            try (TestPeer b = TestPeer.connect("b", node.port())) {
                CompletableFuture<Void> moving = CompletableFuture.runAsync(
                        () -> node.move(actor, "b", Duration.ofSeconds(2)));
                release.countDown();

                WireMessage message;
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.Transfer));

                for (int i = 0; i < 5; i++) {
                    node.tell(actor, new byte[1_024]);
                }
                b.send(new WireMessage.TransferAck(actor,
                        ((WireMessage.Transfer) message).epoch()));

                int pushes = 0;
                int lastMailboxSize = 0;
                long deadline = System.nanoTime() + Duration.ofMillis(1_200).toNanos();
                b.readTimeoutMillis(150);
                while (System.nanoTime() < deadline) {
                    try {
                        message = b.receive();
                    } catch (SocketTimeoutException e) {
                        continue;
                    }
                    if (message instanceof WireMessage.MailboxPush push) {
                        pushes++;
                        lastMailboxSize = push.mailbox().size();
                    }
                }

                assertTrue(pushes >= 2, "the delayed mailbox must be retried, got " + pushes);
                assertTrue(pushes <= 12, "retries must back off, got " + pushes + " full resends");
                assertEquals(5, lastMailboxSize, "the late mailbox itself is unchanged");
                assertTrue(!moving.isDone(), "without an ack the move is still pending");
                assertThrows(ExecutionException.class,
                        () -> moving.get(5, TimeUnit.SECONDS),
                        "a lost ack eventually fails the move instead of hanging");
            } finally {
                release.countDown();
            }
        }
    }
}
