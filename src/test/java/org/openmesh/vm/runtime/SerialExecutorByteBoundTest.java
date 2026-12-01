package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/** A decoded frame can be 16 MiB, so the per-peer queue must bound retained bytes too. */
class SerialExecutorByteBoundTest {

    @Test
    void theByteBudgetRejectsAndThenRecovers() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger ran = new AtomicInteger();
        try (ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor()) {
            SerialExecutor serial = new SerialExecutor(delegate, 10, 100, "test");
            assertTrue(serial.submit(() -> {
                started.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, 60));
            assertTrue(started.await(5, TimeUnit.SECONDS));

            assertTrue(serial.submit(ran::incrementAndGet, 50), "50 bytes fit");
            assertFalse(serial.submit(ran::incrementAndGet, 60),
                    "50 + 60 exceeds the 100-byte budget");

            release.countDown();
            TestSupport.await(Duration.ofSeconds(5), () -> ran.get() == 1,
                    "the admitted task to run");
            assertTrue(serial.submit(ran::incrementAndGet, 100),
                    "the budget is free again after the queue drains");
            TestSupport.await(Duration.ofSeconds(5), () -> ran.get() == 2,
                    "the large task to run");
        }
    }

    @Test
    void theCountBoundStillApplies() {
        java.util.List<Runnable> drains = new java.util.ArrayList<>();
        SerialExecutor serial = new SerialExecutor(drains::add, 1, 1_000, "test");
        assertTrue(serial.submit(() -> {
        }, 1));
        assertFalse(serial.submit(() -> {
        }, 1), "the single task slot is occupied");
    }
}
