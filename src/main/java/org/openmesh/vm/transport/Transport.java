package org.openmesh.vm.transport;

import java.util.Set;
import java.util.function.Consumer;

/** Point-to-point message transport between cluster nodes. */
public interface Transport extends AutoCloseable {

    void start();

    /** Actual bound port. Useful when constructed with port 0. */
    int port();

    void send(String nodeId, WireMessage message);

    void broadcast(WireMessage message);

    Set<String> connectedPeers();

    void setMessageHandler(Consumer<Envelope> handler);

    void setDisconnectHandler(Consumer<String> handler);

    @Override
    void close();

    record Envelope(String from, WireMessage message) {
    }
}
