package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * The source cell must stay open until a push acknowledgement proves its mailbox is empty. A
 * second push (a message that arrived while the first was in flight) must not be the point where
 * the only source copy is closed: if that push is lost, the move fails and the actor must keep
 * processing.
 */
class FailedMoveAfterPushAckTest {

    @Test
    void aFailedSecondPushLeavesTheSourceActorProcessing() throws Exception {
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .failureTimeout(Duration.ofSeconds(30))
                .callTimeout(Duration.ofSeconds(5))
                .build()) {
            a.start();
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, false);
            a.tell(actor, CounterActor.delta(1));
            TestSupport.await(TestSupport.WAIT,
                    () -> CounterValue.value(a, actor) == 1, "the actor to start");

            CompletableFuture<Void> moving;
            try (TestPeer b = TestPeer.connect("b", a.port())) {
                moving = CompletableFuture.runAsync(
                        () -> a.move(actor, "b", Duration.ofSeconds(3)));
                TestSupport.await(TestSupport.WAIT,
                        () -> a.health().pendingMoves() == 1, "the move to freeze");
                WireMessage message;
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.Transfer));
                long epoch = ((WireMessage.Transfer) message).epoch();

                a.tell(actor, CounterActor.delta(2));
                b.send(new WireMessage.TransferAck(actor, epoch));
                WireMessage.MailboxPush firstPush;
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.MailboxPush));
                firstPush = (WireMessage.MailboxPush) message;

                // Make the source build a second push: this message arrives after the first
                // push was taken but before it is acknowledged.
                a.tell(actor, CounterActor.delta(3));
                TestSupport.await(TestSupport.WAIT,
                        () -> a.health().mailboxDepth() >= 1, "the late message to arrive");
                b.send(new WireMessage.MailboxPushAck(actor, epoch, firstPush.pushId()));
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.MailboxPush));
                // A late duplicate of the first ack must not acknowledge the second push.
                b.send(new WireMessage.MailboxPushAck(actor, epoch, firstPush.pushId()));
                Thread.sleep(100);
                // Leave the second push unacknowledged: the move must fail.
            }

            CompletableFuture<Void> failed = moving;
            assertThrows(ExecutionException.class, () -> failed.get(10, TimeUnit.SECONDS),
                    "a lost last push must fail the move");
            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().pendingMoves() == 0 && a.health().pendingTells() == 0
                            && a.health().mailboxDepth() == 0,
                    "the source to unwind the move");
            assertEquals(1, a.localCellCount(), "the source actor must not be disposed");

            assertEquals(6, CounterValue.value(a, actor),
                    "messages acknowledged before the failed push must survive on the source");
            long before = CounterValue.value(a, actor);
            a.tell(actor, CounterActor.delta(9));
            long expected = before + 9;
            TestSupport.await(TestSupport.WAIT,
                    () -> CounterValue.value(a, actor) == expected,
                    "the source actor to keep processing after the failed move");
        }
    }

    private static final class CounterValue {
        static long value(OpenMeshNode node, ActorId actor) {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        }
    }
}
