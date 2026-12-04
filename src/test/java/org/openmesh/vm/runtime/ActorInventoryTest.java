package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class ActorInventoryTest {

    @Test
    void theInventoryReportsCapacityEpochAndRemoval() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            node.start();
            ActorId echo = node.createActor("inventory-echo", "echo", false, 4096);
            ActorId counter = node.createActor("inventory-counter", "counter", false, 65_536);

            assertEquals(2, node.localActors().size());
            ActorInfo echoInfo = node.localActor(echo).orElseThrow();
            assertEquals("echo", echoInfo.type());
            assertEquals(4096, echoInfo.capacity());
            assertEquals(1, echoInfo.epoch());
            assertEquals(65_536, node.localActor(counter).orElseThrow().capacity());
            assertEquals(1, node.queryState(echo).epoch());

            node.deleteActor(echo, Duration.ofSeconds(1));
            assertEquals(1, node.localActors().size());
        }
    }
}
