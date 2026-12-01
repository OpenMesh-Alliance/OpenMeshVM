package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/** An Error from one inbound handler must not wedge the per-peer queue for good. */
class SerialExecutorErrorTest {

    @Test
    void anErrorDoesNotStopLaterTasks() {
        try (ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor()) {
            SerialExecutor serial = new SerialExecutor(delegate, 10, 1_000_000, "test");
            AtomicInteger ran = new AtomicInteger();
            assertTrue(serial.submit(() -> {
                throw new AssertionError("boom");
            }));
            assertTrue(serial.submit(ran::incrementAndGet));
            TestSupport.await(Duration.ofSeconds(5), () -> ran.get() == 1,
                    "the task after the error to run");
        }
    }
}
