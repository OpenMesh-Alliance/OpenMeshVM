package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.TellOutcome;

class TellOutcomeTest {

    @Test
    void aFullMailboxAndAnUnknownActorAreReported() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .maxMailboxSize(1)
                .actorType("blocking", () -> new TestActors.Blocking(entered, release))
                .build()) {
            node.start();
            ActorId actor = node.createActor("blocking-1", "blocking", false, 4096);

            assertEquals(TellOutcome.QUEUED, node.tell(actor, new byte[] {1}));
            assertTrue(entered.await(2, TimeUnit.SECONDS), "the first tell must be processing");
            assertEquals(TellOutcome.QUEUED, node.tell(actor, new byte[] {2}));
            assertEquals(TellOutcome.MAILBOX_FULL, node.tell(actor, new byte[] {3}));
            assertEquals(1, node.health().mailboxRejected());
            assertEquals(TellOutcome.UNKNOWN_ACTOR,
                    node.tell(ActorId.of("missing"), new byte[0]));

            release.countDown();
        }
    }
}
