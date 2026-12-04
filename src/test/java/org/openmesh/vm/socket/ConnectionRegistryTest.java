package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ConnectionRegistryTest {

    @Test
    void awaitEmptyDoesNotIgnoreReservationsThatAreNotLiveYet() {
        ConnectionRegistry registry = new ConnectionRegistry();
        assertTrue(registry.tryReserve(2), "reservation taken");

        assertFalse(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)),
                "a reserved connection is still in flight, not empty");

        registry.release();
        assertTrue(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)),
                "released reservation brings the registry to empty");
    }

    @Test
    void aReservationCannotBecomeLiveAfterStopAccepting() throws Exception {
        ConnectionRegistry registry = new ConnectionRegistry();
        try (ServerSocket listener = new ServerSocket(0);
                Socket client = new Socket("127.0.0.1", listener.getLocalPort());
                Socket accepted = listener.accept()) {
            Connection connection = new Connection(accepted);
            assertTrue(registry.tryReserve(2), "in-flight reservation taken");
            registry.stopAccepting();
            assertFalse(registry.tryReserve(2), "no new reservations after stop");
            assertFalse(registry.addIfAccepting(connection),
                    "an in-flight reservation is refused at registration");
            registry.release();
        }
        assertTrue(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)),
                "nothing became live");
    }
}
