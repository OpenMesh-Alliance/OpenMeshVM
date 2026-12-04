package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class ResourceLimitTest {

    @Test
    void transferRespectsTheDirectoryLimit() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("d", 0).stateCapacity(256)
                .maxDirectoryEntries(5)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId marker = node.createActor("marker", CounterActor.TYPE, false);
            try (TestPeer peer = TestPeer.connect("x", node.port())) {
                for (int i = 0; i < 20; i++) {
                    peer.send(new WireMessage.Transfer(ActorId.of("t-" + i), 1, false,
                            CounterActor.TYPE, 1, new byte[] {1}, List.of()));
                }
                // The data queue is FIFO per peer: once the marker tell is processed, every
                // transfer sent before it has been handled too.
                peer.send(new WireMessage.Tell(marker, 1, CounterActor.delta(1)));
                TestSupport.awaitValue(node, marker, 1);
            }
            assertTrue(node.directorySize() <= 5, "directory=" + node.directorySize());
            assertTrue(node.localCellCount() <= 5, "cells=" + node.localCellCount());
        }
    }

    @Test
    void createActorRespectsTheDirectoryLimit() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .maxDirectoryEntries(1)
                .build()) {
            node.start();
            node.createActor("counter-1", CounterActor.TYPE);
            assertThrows(IllegalStateException.class,
                    () -> node.createActor("counter-2", CounterActor.TYPE));
        }
    }

    @Test
    void mailboxRejectsBeyondTheByteBudget() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TestActors.Blocking gateActor = new TestActors.Blocking(entered, release);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("gate", () -> gateActor)
                .maxMailboxBytes(100)
                .heartbeatInterval(Duration.ofMillis(100))
                .failureTimeout(Duration.ofMillis(800))
                .build()) {
            node.start();
            ActorId actor = node.createActor("gate-1", "gate", false);
            node.tell(actor, new byte[60]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            node.tell(actor, new byte[60]);
            node.tell(actor, new byte[60]);

            assertEquals(1, node.health().mailboxDepth());
            release.countDown();
        }
    }
}
