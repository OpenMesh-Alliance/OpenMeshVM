package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class EndpointTest {

    @Test
    void anActorPushesThroughALocalEndpoint() {
        AtomicLong endpointId = new AtomicLong(-1);
        List<byte[]> received = new CopyOnWriteArrayList<>();
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .actorType("push", () -> new Push(endpointId.get()))
                .build()) {
            node.start();
            LocalEndpoint endpoint = node.openEndpoint(payload -> {
                received.add(payload);
                return true;
            });
            endpointId.set(endpoint.id());
            ActorId actor = node.createActor("push-1", "push", false, 4096);

            node.tell(actor, new byte[] {1, 2, 3});
            TestSupport.await(java.time.Duration.ofSeconds(5), () -> received.size() == 1,
                    "one endpoint delivery");
            assertArrayEquals(new byte[] {1, 2, 3}, received.get(0));

            long firstId = endpoint.id();
            endpoint.close();
            node.tell(actor, new byte[] {4});
            TestSupport.await(java.time.Duration.ofSeconds(5), () -> received.size() == 1,
                    "no delivery after close");
            assertFalse(node.sendEndpoint(firstId, new byte[] {5}));

            LocalEndpoint second = node.openEndpoint(payload -> true);
            assertTrue(second.id() > firstId, "endpoint ids are never reused");
            second.close();
        }
    }

    @Test
    void aRefusingSinkIsReportedAsFalse() {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            LocalEndpoint endpoint = node.openEndpoint(payload -> false);
            assertFalse(node.sendEndpoint(endpoint.id(), new byte[] {1}));
            endpoint.close();
        }
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
    }

    private static final class Push implements Actor {

        private final long endpointId;

        private Push(long endpointId) {
            this.endpointId = endpointId;
        }

        @Override
        public void onMessage(ActorContext context, Message message) {
            context.sendEndpoint(endpointId, message.payload());
        }
    }
}
