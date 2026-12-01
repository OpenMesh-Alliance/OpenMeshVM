package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;

class MailboxBoundTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class GateActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            ActorState state = context.state();
            try {
                if (state.readLong(0) == 0) {
                    entered.countDown();
                    release.await(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            state.writeLong(0, state.readLong(0) + 1);
        }
    }

    @Test
    void theMailboxNeverExceedsItsConfiguredBound() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("gate", GateActor::new)
                .maxMailboxSize(50)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(800))
                .build()) {
            node.start();
            ActorId actor = node.createActor("gate-1", "gate", false);

            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 500; i++) {
                node.tell(actor, new byte[0]);
            }

            int mailboxSize = node.health().mailboxDepth();
            assertTrue(mailboxSize <= 50, "mailbox size was " + mailboxSize);
            assertTrue(node.health().droppedMailbox() > 0,
                    "rejected mailbox messages must be counted");

            release.countDown();
            TestSupport.await(TestSupport.WAIT,
                    () -> node.health().mailboxDepth() == 0,
                    "accepted messages to drain");
            Thread.sleep(200); // let the last behavior finish before close disposes the block
            assertTrue(value(node, actor) >= 50);
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        byte[] state = node.queryState(actor).state();
        return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
    }
}
