package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

class NodeListenerTest {

    @Test
    void placementAndRemovalReachTheListener() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            List<ActorId> placements = new CopyOnWriteArrayList<>();
            List<ActorId> removed = new CopyOnWriteArrayList<>();
            AutoCloseable handle = node.addListener(new NodeListener() {
                @Override
                public void onPlacement(ActorId actor, Placement placement) {
                    placements.add(actor);
                }

                @Override
                public void onActorRemoved(ActorId actor) {
                    removed.add(actor);
                }
            });

            ActorId actor = node.createActor("listener-1", CounterActor.TYPE, false);
            TestSupport.await(Duration.ofSeconds(5), () -> placements.contains(actor),
                    "placement notification");
            node.deleteActor(actor, Duration.ofSeconds(1));
            TestSupport.await(Duration.ofSeconds(5), () -> removed.contains(actor),
                    "removal notification");

            handle.close();
            ActorId afterClose = node.createActor("listener-after-close", CounterActor.TYPE, false);
            Thread.sleep(100);
            assertFalse(placements.contains(afterClose),
                    "a closed listener handle must not receive further callbacks");
        }
    }

    @Test
    void promotionAndPeerDownReachTheListener() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("echo", TestActors.RequestEcho::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("echo", TestActors.RequestEcho::new)
                .build()) {
            List<ActorId> promotions = new CopyOnWriteArrayList<>();
            List<String> down = new CopyOnWriteArrayList<>();
            b.addListener(new NodeListener() {
                @Override
                public void onPromotion(ActorId actor, long epoch) {
                    promotions.add(actor);
                }

                @Override
                public void onPeerDown(String nodeId) {
                    down.add(nodeId);
                }
            });
            a.start();
            b.start();
            ActorId actor = a.createActor("promote-me", "echo", true, 4096);
            TestSupport.await(Duration.ofSeconds(10), () -> b.replicaData(actor).isPresent(),
                    "replica on b");

            a.crash();
            TestSupport.await(Duration.ofSeconds(10), () -> promotions.contains(actor),
                    "promotion notification");
            TestSupport.await(Duration.ofSeconds(10), () -> down.contains("a"),
                    "peer-down notification");
        }
    }

    @Test
    void aLatePeerRaisesPeerUp() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .build()) {
            List<String> up = new CopyOnWriteArrayList<>();
            a.addListener(new NodeListener() {
                @Override
                public void onPeerUp(String nodeId) {
                    up.add(nodeId);
                }
            });
            a.start();
            b.start();
            TestSupport.await(Duration.ofSeconds(10), () -> up.contains("b"),
                    "peer-up notification");
        }
    }

    @Test
    void aThrowingListenerDoesNotStopTheNextListener() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            List<ActorId> seen = new CopyOnWriteArrayList<>();
            node.addListener(new NodeListener() {
                @Override
                public void onPlacement(ActorId actor, Placement placement) {
                    throw new IllegalStateException("listener failure");
                }
            });
            node.addListener(new NodeListener() {
                @Override
                public void onPlacement(ActorId actor, Placement placement) {
                    seen.add(actor);
                }
            });

            ActorId actor = node.createActor("listener-2", CounterActor.TYPE, false);
            TestSupport.await(Duration.ofSeconds(5), () -> seen.contains(actor),
                    "the second listener still runs");
        }
    }

    @Test
    void aSlowListenerDoesNotDelayHeartbeats() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .build()) {
            a.start();
            b.start();
            a.addListener(new NodeListener() {
                @Override
                public void onPlacement(ActorId actor, Placement placement) {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            a.createActor("slow-listener", CounterActor.TYPE, false);
            Thread.sleep(400);
            assertTrue(a.isAlive("b"), "heartbeats must continue while a listener is slow");
        }
    }
}
