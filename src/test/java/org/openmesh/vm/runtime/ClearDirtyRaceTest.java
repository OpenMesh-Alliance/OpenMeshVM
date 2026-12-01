package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;

/** An acknowledgement may only cover the version it actually acknowledged. */
class ClearDirtyRaceTest {

    @Test
    void anOlderAcknowledgementCannotHideANewerVersion() {
        try (OffHeapAllocator allocator = new OffHeapAllocator(64, 64 * 1024)) {
            OffHeapBlock block = allocator.allocate();
            ActorState state = new ActorState(block);
            ActorId id = ActorId.of("a");
            ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
            });
            ActorCell cell = new ActorCell(id, "counter", "a", 1, true,
                    (ctx, message) -> {
                    }, state, context, 10, 1024, ignored -> {
                    }, () -> allocator.free(block));

            cell.offer(new Message(1, "a", new byte[0]));
            cell.process();
            cell.offer(new Message(2, "a", new byte[0]));
            cell.process();
            assertTrue(cell.isDirty(), "processing messages leaves unreplicated state");

            cell.markAcked(1);
            assertTrue(cell.isDirty(),
                    "an ack for version 1 must not hide version 2");

            cell.markAcked(2);
            assertFalse(cell.isDirty(), "the matching ack clears the dirty state");
        }
    }
}
