package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;

class ActorMessagingTest {

    /** On its first message, relays an empty message to the actor named in the payload. */
    private static final class Relay implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            ActorState state = context.state();
            long received = state.readLong(0) + 1;
            state.writeLong(0, received);
            String target = new String(message.payload(), StandardCharsets.UTF_8);
            if (received == 1 && !target.isEmpty()) {
                context.send(ActorId.of(target), new byte[0]);
            }
        }
    }

    @Test
    void actorsCanSendToEachOtherWithoutDeadlocking() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("relay", Relay::new)
                .build()) {
            node.start();
            ActorId first = node.createActor("relay-1", "relay", false);
            ActorId second = node.createActor("relay-2", "relay", false);

            node.tell(first, "relay-2".getBytes(StandardCharsets.UTF_8));
            node.tell(second, "relay-1".getBytes(StandardCharsets.UTF_8));

            TestSupport.await(TestSupport.WAIT, () -> value(node, first) == 2
                    && value(node, second) == 2, "relay messages to cross");
            assertEquals(2, value(node, first));
            assertEquals(2, value(node, second));
        }
    }

    private static long value(OpenMeshNode node, ActorId actor) {
        try {
            byte[] state = node.queryState(actor).state();
            return state.length < Long.BYTES
                    ? 0 : java.nio.ByteBuffer.wrap(state).getLong(0);
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
