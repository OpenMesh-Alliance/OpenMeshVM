package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;

class FlushCoalescingTest {

    @Test
    void concurrentFlushesShareOneInFlightFullSnapshot() {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            ActorState state = new ActorState(block);
            ActorId id = ActorId.of("coalesce-1");
            ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
            });
            ActorCell cell = new ActorCell(id, "counter", "a", 1, true,
                    (ctx, message) -> {
                    }, state, context, 1_000, 1_000_000, ignored -> {
                    }, () -> allocator.free(block));

            ActorCell.FlushReservation first = cell.reserveFlushSnapshot(4, 3);
            assertTrue(first.send());
            ActorCell.FlushReservation second = cell.reserveFlushSnapshot(4, 3);
            assertFalse(second.send());
            assertEquals(first.snapshotId(), second.snapshotId());

            cell.ackFullSnapshot(first.snapshotId());
            ActorCell.FlushReservation third = cell.reserveFlushSnapshot(4, 3);
            assertTrue(third.send());
            assertNotEquals(first.snapshotId(), third.snapshotId());
            cell.dispose();
        }
    }

    @Test
    void anOlderAckCannotMarkANewerMailboxSynced() {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            ActorState state = new ActorState(block);
            ActorId id = ActorId.of("coalesce-2");
            ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
            });
            ActorCell cell = new ActorCell(id, "counter", "a", 1, true,
                    (ctx, message) -> {
                    }, state, context, 1_000, 1_000_000, ignored -> {
                    }, () -> allocator.free(block));

            cell.markSyncSent(4, 3, true, 1);
            cell.markSyncSent(5, 4, true, 2);
            assertFalse(cell.ackMailboxSnapshot(1, 4),
                    "the ack must not apply to the newer mailbox");
            assertTrue(cell.ackMailboxSnapshot(2, 5));
            cell.dispose();
        }
    }
}
