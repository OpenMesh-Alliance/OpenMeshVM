package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorId;

class ActorErrorTest {

    @Test
    void anErrorDoesNotWedgeTheActor() {
        Actor failing = (context, message) -> {
            throw new AssertionError("actor invariant");
        };
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("failing", () -> failing)
                .build()) {
            node.start();
            ActorId actor = node.createActor("failing-1", "failing", false);
            node.tell(actor, new byte[0]);
            node.tell(actor, new byte[0]);

            TestSupport.await(TestSupport.WAIT,
                    () -> node.queryState(actor).version() == 2,
                    "both messages to be consumed despite the Error");
            assertEquals(2, node.queryState(actor).version());
        }
    }
}
