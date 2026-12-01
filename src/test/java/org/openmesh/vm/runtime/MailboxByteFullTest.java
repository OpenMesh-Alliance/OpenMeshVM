package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class MailboxByteFullTest {

    @Test
    void aByteFullTellIsRejectedInsteadOfDeferred() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Blocking gate = new TestActors.Blocking(entered, release);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("gate", () -> gate)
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
