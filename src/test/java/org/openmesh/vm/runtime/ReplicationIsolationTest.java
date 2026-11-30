package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;

class ReplicationIsolationTest {

    private static CountDownLatch entered;
    private static CountDownLatch release;

    static final class BusyActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            context.state().writeLong(0, context.state().readLong(0) + 1);
        }
    }

    @Test
    void aBusyActorDoesNotStopReplicationOfOthers() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("busy", BusyActor::new)
                .build();
             OpenMeshNode b = TestSupport.counterNode("b", portB)
                     .peer("a", "127.0.0.1", portA)
                     .build()) {
            a.start();
            b.start();

            List<ActorId> quiet = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                ActorId actor = a.createActor("quiet-" + i, CounterActor.TYPE, true);
                quiet.add(actor);
                a.tell(actor, CounterActor.delta(1));
            }
            TestSupport.await(Duration.ofSeconds(10),
                    () -> quiet.stream().allMatch(actor -> b.replicaData(actor)
                            .map(data -> data.version() >= 1).orElse(false)),
                    "initial replicas on b");

            ActorId busy = a.createActor("busy-1", "busy", true);
            a.tell(busy, new byte[0]);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            for (ActorId actor : quiet) {
                a.tell(actor, CounterActor.delta(1));
            }

            TestSupport.await(Duration.ofSeconds(5),
                    () -> quiet.stream().allMatch(actor -> b.replicaData(actor)
                            .map(data -> data.version() >= 2 && data.state().length >= Long.BYTES
                                    && java.nio.ByteBuffer.wrap(data.state()).getLong(0) == 2)
                            .orElse(false)),
                    "all quiet actors to replicate while the busy actor is blocked");
            release.countDown();
        }
    }
}
