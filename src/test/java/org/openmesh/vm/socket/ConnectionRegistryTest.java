package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ConnectionRegistryTest {

    private static final InetAddress LOCAL = address("127.0.0.1");
    private static final InetAddress OTHER = address("127.0.0.2");

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void awaitEmptyDoesNotIgnoreReservationsThatAreNotLiveYet() {
        ConnectionRegistry registry = new ConnectionRegistry();
        assertTrue(registry.tryReserve(2, LOCAL, 2), "reservation taken");

        assertFalse(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)),
                "a reserved connection is still in flight, not empty");

        registry.release(LOCAL);
        assertTrue(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)),
                "released reservation brings the registry to empty");
    }

    @Test
    void aReservationCannotBecomeLiveAfterStopAccepting() throws Exception {
        ConnectionRegistry registry = new ConnectionRegistry();
        try (ServerSocket listener = new ServerSocket(0);
                Socket client = new Socket("127.0.0.1", listener.getLocalPort());
                Socket accepted = listener.accept()) {
            assertTrue(client.isConnected(), "client side of the test pair is connected");
            Connection connection = new Connection(accepted);
            assertTrue(registry.tryReserve(2, LOCAL, 2), "in-flight reservation taken");
            registry.stopAccepting();
            assertFalse(registry.tryReserve(2, LOCAL, 2), "no new reservations after stop");
            assertFalse(registry.addIfAccepting(connection),
                    "an in-flight reservation is refused at registration");
            registry.release(LOCAL);
        }
        assertTrue(registry.awaitEmpty(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)),
                "nothing became live");
    }

    @Test
    void oneSourceCannotConsumeEverySlot() {
        ConnectionRegistry registry = new ConnectionRegistry();
        assertTrue(registry.tryReserve(10, LOCAL, 2));
        assertTrue(registry.tryReserve(10, LOCAL, 2));
        assertFalse(registry.tryReserve(10, LOCAL, 2), "third connection from one source refused");
        assertTrue(registry.tryReserve(10, OTHER, 2), "another source still gets its own budget");

        registry.release(LOCAL);
        assertTrue(registry.tryReserve(10, LOCAL, 2), "a released slot is reusable");
    }
}
