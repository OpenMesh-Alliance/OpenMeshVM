package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.ActorState;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.memory.OffHeapAllocator;
import org.openmesh.vm.memory.OffHeapBlock;

class SnapshotPairingTest {

    private static final CountDownLatch releaseFirst = new CountDownLatch(1);

    @Test
    void aSnapshotNeverDropsAMessageBetweenStateAndMailbox() throws Exception {
        try (OffHeapAllocator allocator = new OffHeapAllocator()) {
            OffHeapBlock block = allocator.allocate();
            ActorState state = new ActorState(block);
            ActorId id = ActorId.of("pair-1");
            ActorContext context = new ActorContext(id, "a", state, (target, payload) -> {
            });
            ActorCell cell = new ActorCell(id, "slow", "a", 1, true,
                    (ctx, message) -> {
                        long count = ctx.state().readLong(0);
                        if (count == 0) {
                            try {
                                releaseFirst.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        ctx.state().writeLong(0, count + 1);
                    },
                    state, context, 1_000, 1_000_000, ignored -> {
                    }, () -> allocator.free(block));

            int total = 20;
            for (int i = 1; i <= total; i++) {
                cell.offer(new Message(i, "a", new byte[0]));
            }
            Object mailboxLock = field(cell, "mailboxLock");
            CompletableFuture<ActorCell.Snapshot> snapshot = new CompletableFuture<>();
            Thread process;
            synchronized (mailboxLock) {
                process = Thread.ofVirtual().start(cell::process);
                Thread.sleep(100);
                Thread.ofVirtual().start(() -> {
                    try {
                        snapshot.complete(cell.snapshot());
                    } catch (Throwable t) {
                        snapshot.completeExceptionally(t);
                    }
                });
                Thread.sleep(100);
            }
            releaseFirst.countDown();
            ActorCell.Snapshot result = snapshot.get(5, TimeUnit.SECONDS);
            process.join(5_000);
            assertEquals(total, result.version() + result.mailbox().size(),
                    "every message is either applied or still in the mailbox");
            assertTrue(result.version() >= 1);
            cell.dispose();
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
