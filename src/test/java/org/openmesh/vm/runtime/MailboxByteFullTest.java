package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class MailboxByteFullTest {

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
    void aByteFullTellIsRejectedInsteadOfDeferred() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("gate", Gate::new)
                .maxMailboxBytes(100)
                .build()) {
            node.start();
            ActorId actor = node.createActor("gate-1", "gate", false);
            node.tell(actor, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            node.tell(actor, new byte[80]);
            node.tell(actor, new byte[80]);
            Thread.sleep(100);

            assertEquals(0, node.health().pendingTells(),
                    "a byte-full local tell must not become a retry");
            assertEquals(1, node.health().mailboxDepth());
            release.countDown();
        } finally {
            release.countDown();
        }
    }
}
