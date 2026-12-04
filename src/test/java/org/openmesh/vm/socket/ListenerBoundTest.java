package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class ListenerBoundTest {

    @Test
    void startAndResumeReportTheBoundAddress() {
        List<ListenerInfo> events = new CopyOnWriteArrayList<>();
        try (SocketServer server = SocketServer.start(
                SocketServerConfig.builder()
                        .port(0)
                        .events(new ServerEvents() {
                            @Override
                            public void listenerBound(ListenerInfo info) {
                                events.add(info);
                            }
                        })
                        .build(),
                connection -> {
                })) {
            assertEquals(1, events.size(), "one event per bind, got " + events);
            assertEquals(server.port(), events.get(0).address().getPort());

            server.suspend();
            server.resume();

            assertEquals(2, events.size(), "resume reports the rebind, got " + events);
            assertEquals(server.port(), events.get(1).address().getPort());
        }
    }
}
