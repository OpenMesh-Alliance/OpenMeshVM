package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestActors;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;

class AskMailboxTest {

    @Test
    void aQueuedAskIsNotCopiedIntoASnapshot() {
        OffHeapAllocator allocator = new OffHeapAllocator();
        OffHeapBlock block = allocator.allocate();
        ActorState state = new ActorState(block);
        ActorId actor = ActorId.of("ask-mailbox");
        ActorContext context = new ActorContext(actor, "a", state, (target, payload) -> {
        });
        ActorCell cell = new ActorCell(actor, "echo", "a", 1, false,
                new TestActors.RequestEcho(), state, context, 10, 1024,
                ignored -> {
                }, () -> allocator.free(block));

        cell.offer(new Message(1, "a", longBytes(1)));
        cell.offer(Message.ask(2, "a", longBytes(2)));

        ActorCell.Snapshot snapshot = cell.snapshot();
        assertEquals(1, snapshot.mailbox().size(), "only the tell belongs in the snapshot");
        assertFalse(snapshot.mailbox().get(0).expectsReply());
        cell.dispose();
    }

    @Test
    void aTellAndAnAskWithTheSameIdAreDistinct() {
        OffHeapAllocator allocator = new OffHeapAllocator();
        OffHeapBlock block = allocator.allocate();
        ActorState state = new ActorState(block);
        ActorId actor = ActorId.of("ask-dedup");
        ActorContext context = new ActorContext(actor, "a", state, (target, payload) -> {
        });
        ActorCell cell = new ActorCell(actor, "echo", "a", 1, false,
                new TestActors.RequestEcho(), state, context, 10, 1024,
                ignored -> {
                }, () -> allocator.free(block));

        cell.offer(new Message(7, "a", longBytes(1)));
        cell.offer(Message.ask(7, "a", longBytes(2)));

        assertEquals(2, cell.mailboxDepth(),
                "the dedup window must not confuse a tell with an ask");
        cell.dispose();
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
