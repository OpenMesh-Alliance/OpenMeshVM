package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.transport.WireMessage;

/**
 * Query replies are bounded by the control byte budget. The state copy must be gated by that
 * budget, otherwise a peer can force a full state copy per tiny query and have the reply dropped.
 */
class QueryCopyBudgetTest {

    @Test
    void aQueryStormDoesNotCopyStateForRepliesThatCannotBeQueued() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", TestSupport.freePort())
                .actorType("grow", ReplicaRepairTest.GrowActor::new)
                .stateCapacity(4 * 1024 * 1024)
                .failureTimeout(Duration.ofSeconds(30))
                .build()) {
            node.start();
            ActorId actor = node.createActor("grow-1", "grow", false);
            node.tell(actor, new byte[0]);
            TestSupport.await(TestSupport.WAIT,
                    () -> node.queryState(actor).state().length >= 1024 * 1024,
                    "the actor to grow its state");
            try (TestPeer probe = TestPeer.connect("probe", node.port())) {
                for (int i = 0; i < 2_000; i++) {
                    probe.send(new WireMessage.Query(actor, i + 1));
                }
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.queryStateCopies() > 0, "queries to be served");
                // The control budget admits roughly 16 replies of 1 MiB. A copy per query would
                // be thousands; allow a small margin for the in-flight frame and retries.
                assertTrue(node.queryStateCopies() <= 24,
                        "queried state was copied for replies that were dropped: copies="
                                + node.queryStateCopies());
            }
        }
    }
}
