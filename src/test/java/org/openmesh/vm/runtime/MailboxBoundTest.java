package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class MailboxBoundTest {

    @Test
    void theMailboxNeverExceedsItsConfiguredBound() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Gate gate = new TestActors.Gate(entered, release);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("gate", () -> gate)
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
