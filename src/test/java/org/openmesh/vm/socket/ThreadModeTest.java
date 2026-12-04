package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class ThreadModeTest {

    @Test
    void virtualModeRunsTheHandlerOnAVirtualThread() {
        AtomicBoolean virtual = new AtomicBoolean();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .connectionThreads(ThreadMode.VIRTUAL)
                        .build(),
                connection -> virtual.set(Thread.currentThread().isVirtual()));
        try (Socket ignored = new Socket("127.0.0.1", server.port())) {
            TestSupport.await(Duration.ofSeconds(5), virtual::get,
                    "the VIRTUAL mode must actually use a virtual thread");
            assertTrue(virtual.get());
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        } finally {
            server.stop(Duration.ofMillis(200));
        }
    }

    @Test
    void platformModeRunsTheHandlerOnAPlatformThread() {
        AtomicBoolean platform = new AtomicBoolean();
        SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .connectionThreads(ThreadMode.PLATFORM)
                        .build(),
                connection -> platform.set(!Thread.currentThread().isVirtual()));
        try (Socket ignored = new Socket("127.0.0.1", server.port())) {
            TestSupport.await(Duration.ofSeconds(5), platform::get,
                    "the PLATFORM mode must use a platform thread");
            assertTrue(platform.get());
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        } finally {
            server.stop(Duration.ofMillis(200));
        }
    }
}
