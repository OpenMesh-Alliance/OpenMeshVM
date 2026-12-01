package org.openmesh.vm.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.runtime.OpenMeshNode;

/**
 * Actor code reaches the store through {@link ActorContext#store()}, and the value written from
 * a behavior is the same one {@link OpenMeshNode#store()} reads.
 */
class ActorContextStoreTest {

    private static StoreOptions storeOptions() {
        return StoreOptions.builder()
                .memoryBytes(1 << 20)
                .maxValueBytes(1 << 16)
                .build();
    }

    private static byte[] delta(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    /** Increments {@code "actor:counter"} by the payload delta through the context store. */
    private static final class StoreCounterActor implements Actor {
        static final String TYPE = "store-counter";

        @Override
        public void onMessage(ActorContext context, Message message) {
            long value = ByteBuffer.wrap(message.payload()).getLong();
            context.store().incr("actor:counter", value);
        }
    }

    @Test
    void aBehaviorWritesThroughTheContextStoreAndTheNodeReadsIt() {
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType(StoreCounterActor.TYPE, StoreCounterActor::new)
                .store(storeOptions())
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", StoreCounterActor.TYPE, false);

            node.tell(actor, delta(5));
            TestSupport.await(TestSupport.WAIT,
                    () -> node.store().getCounter("actor:counter") == 5,
                    "the behavior's increment to be visible through node.store()");

            node.tell(actor, delta(2));
            TestSupport.await(TestSupport.WAIT,
                    () -> node.store().getCounter("actor:counter") == 7,
                    "the second increment to be visible through node.store()");

            assertEquals(7, node.store().getCounter("actor:counter"));
        }
    }

    @Test
    void contextStoreThrowsWhenTheStoreIsNotEnabled() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Actor probe = (context, message) -> {
            try {
                context.store();
                failure.set(new AssertionError("ctx.store() should have thrown"));
            } catch (IllegalStateException e) {
                failure.set(e);
            }
        };
        try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                .actorType("probe", () -> probe)
                .build()) {
            node.start();
            ActorId actor = node.createActor("probe-1", "probe", false);
            node.tell(actor, new byte[0]);

            TestSupport.await(TestSupport.WAIT,
                    () -> failure.get() != null,
                    "the behavior to observe ctx.store() throwing");

            assertNotNull(failure.get());
            assertInstanceOf(IllegalStateException.class, failure.get());
            assertEquals("store is not enabled", failure.get().getMessage());
        }
    }
}
