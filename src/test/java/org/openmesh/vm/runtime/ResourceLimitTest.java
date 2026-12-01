package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class ResourceLimitTest {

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
    void transferRespectsTheDirectoryLimit() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("d", 0).stateCapacity(256)
                .maxDirectoryEntries(5)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            try (TestPeer peer = TestPeer.connect("x", node.port())) {
                for (int i = 0; i < 20; i++) {
                    peer.send(new WireMessage.Transfer(ActorId.of("t-" + i), 1, false,
                            CounterActor.TYPE, 1, new byte[] {1}, List.of()));
                }
                Thread.sleep(500);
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
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("gate", Gate::new)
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
