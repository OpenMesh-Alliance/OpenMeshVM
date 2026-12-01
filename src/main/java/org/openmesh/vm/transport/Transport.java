package org.openmesh.vm.transport;

import java.util.function.Consumer;

/** Point-to-point message transport between cluster nodes. */
public interface Transport extends AutoCloseable {

    void start();

    /** Actual bound port. Useful when constructed with port 0. */
    int port();

    /** Sends one frame; returns false when the outbound queue rejected it. */
    boolean send(String nodeId, WireMessage message);

    void setMessageHandler(Consumer<Envelope> handler);

    void setDisconnectHandler(Consumer<String> handler);

    /** Called whenever bytes for a peer arrive, even inside a large frame. */
    void setReadProgressHandler(Consumer<String> handler);

    @Override
    void close();

    record Envelope(String from, WireMessage message) {
    }
}
