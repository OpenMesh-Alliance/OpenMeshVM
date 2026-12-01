package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

class FailedMoveMailboxTest {

    /**
     * Sums payload deltas and blocks on the first empty-payload message. It stays local rather
     * than using {@link org.openmesh.vm.TestActors.Gate} because it must not change the summed
     * value; the latches are instances, not statics.
     */
    static final class Sum implements Actor {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        Sum(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public void onMessage(ActorContext context, Message message) {
            if (context.state().readLong(0) == 0 && message.payload().length == 0) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            long delta = message.payload().length == 0 ? 0 : message.payload()[0];
            context.state().writeLong(0, context.state().readLong(0) + delta);
        }
    }

    @Test
    void aFailedMovePreservesMessagesAcceptedBeforeTheFreeze() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .actorType("sum", () -> new Sum(entered, release))
                .maxMailboxSize(1)
                .failureTimeout(Duration.ofMillis(300))
                .callTimeout(Duration.ofSeconds(5))
                .build()) {
            a.start();
            ActorId actor = a.createActor("sum-1", "sum", false);
            a.tell(actor, new byte[0]);
            entered.await(5, TimeUnit.SECONDS);

            CompletableFuture<Void> moving = null;
            try (TestPeer b = TestPeer.connect("b", a.port())) {
                moving = CompletableFuture.runAsync(
                        () -> a.move(actor, "b", Duration.ofSeconds(5)));
                TestSupport.await(TestSupport.WAIT,
                        () -> a.health().pendingMoves() == 1, "move to freeze");
                a.tell(actor, new byte[] {10});
                release.countDown();

                WireMessage message;
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.Transfer));

                a.tell(actor, new byte[] {20});
                b.send(new WireMessage.TransferAck(actor,
                        ((WireMessage.Transfer) message).epoch()));
                do {
                    message = b.receive();
                } while (!(message instanceof WireMessage.MailboxPush));
            }

            CompletableFuture<Void> failed = moving;
            assertThrows(ExecutionException.class,
                    () -> failed.get(5, TimeUnit.SECONDS));
            TestSupport.await(TestSupport.WAIT,
                    () -> a.health().mailboxDepth() == 0
                            && a.queryState(actor).version() >= 2,
                    "restored mailbox to drain");
            assertEquals(10, CounterActorValue.value(a, actor),
                    "the pre-freeze message must win over the late message; state="
                            + CounterActorValue.value(a, actor)
                            + " version=" + a.queryState(actor).version());
        } finally {
            release.countDown();
        }
    }

    private static final class CounterActorValue {
        static long value(OpenMeshNode node, ActorId actor) {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        }
    }
}
