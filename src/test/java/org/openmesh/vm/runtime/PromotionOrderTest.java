package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class PromotionOrderTest {

    private static volatile int oldMessages;

    static final class OrderActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            long count = context.state().readLong(0);
            if (message.payload().length == 1 && message.payload()[0] == 99
                    && count < oldMessages) {
                context.state().writeLong(8, 1);
            }
            context.state().writeLong(0, count + 1);
        }
    }

    @Test
    void aPostPromotionTellRunsAfterTheRecoveredMailbox() {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .actorType("order", OrderActor::new)
                .maxMailboxSize(100_000)
                .failureTimeout(Duration.ofSeconds(5))
                .build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("a", "127.0.0.1", portA)
                .actorType("order", OrderActor::new)
                .maxMailboxSize(100_000)
                .failureTimeout(Duration.ofSeconds(5))
                .build();
        try {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
            ActorId actor = a.createActor("order-1", "order", true);
            int total = 50_000;
            for (int i = 0; i < total; i++) {
                a.tell(actor, new byte[] {1});
            }
            a.flush(actor, Duration.ofSeconds(10));

            ReplicaData replica = b.replicaData(actor).orElseThrow();
            long base = replica.state().length < Long.BYTES ? 0
                    : java.nio.ByteBuffer.wrap(replica.state()).getLong(0);
            oldMessages = replica.mailbox().size();
            a.crash();

            TestSupport.await(Duration.ofSeconds(20),
                    () -> b.placement(actor).map(p -> p.nodeId().equals("b")
                            && p.epoch() == 2).orElse(false),
                    "promotion");
            b.tell(actor, new byte[] {99});

            long expected = base + oldMessages + 1;
            TestSupport.await(Duration.ofSeconds(15),
                    () -> value(b, actor) == expected,
                    "promoted actor to process old mailbox and the new tell");
            byte[] state = b.queryState(actor).state();
            assertEquals(0, state.length >= 16 ? state[8] : 0,
                    "the post-promotion tell must not overtake recovered messages");
        } finally {
            a.close();
            b.close();
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        try {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
