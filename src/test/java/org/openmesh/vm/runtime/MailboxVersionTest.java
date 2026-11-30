package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;

class MailboxVersionTest {

    @Test
    void processingMessagesMarksTheMailboxUnsyncedAgain() {
        OffHeapAllocator allocator = new OffHeapAllocator();
        OffHeapBlock block = allocator.allocate();
        ActorState state = new ActorState(block);
        ActorId id = ActorId.of("actor-1");
        ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
        });
        ActorCell cell = new ActorCell(id, "counter", "a", 1, true,
                (ctx, message) -> ctx.state().writeLong(0, ctx.state().readLong(0) + 1),
                state, context, 100, 1024, ignored -> {
                }, () -> allocator.free(block));

        cell.offer(new Message(1, "a", new byte[0]));
        cell.offer(new Message(2, "a", new byte[0]));
        cell.process();

        ActorCell.Snapshot snapshot = cell.snapshot();
        assertEquals(0, snapshot.mailbox().size());
        assertEquals(2, snapshot.version());
        assertTrue(cell.hasUnsyncedMailbox(),
                "draining messages must invalidate the replica mailbox");
        cell.dispose();
        allocator.close();
    }
}
