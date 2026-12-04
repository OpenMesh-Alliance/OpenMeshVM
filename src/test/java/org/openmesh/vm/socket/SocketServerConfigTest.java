package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SocketServerConfigTest {

    @Test
    void defaultsMatchTheDesign() {
        SocketServerConfig config = SocketServerConfig.builder().build();
        assertEquals(1, config.acceptors(), "acceptors default");
        assertEquals(1_024, config.maxConnections());
        assertEquals(5, config.maxConnectionsRetryCount());
        assertEquals(30_000, config.readTimeout().toMillis());
        assertEquals(0, config.port());
        assertEquals(ThreadMode.PLATFORM, config.connectionThreads());
    }

    @Test
    void rejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().acceptors(0).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().acceptors(65).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().maxConnections(0).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().port(-1).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().port(65_536).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().maxConnectionsRetryCount(-1).build());
        assertThrows(IllegalArgumentException.class,
                () -> SocketServerConfig.builder().readTimeout(java.time.Duration.ofMillis(-1)).build());
    }

    @Test
    void defaultsToLoopback() {
        assertEquals("127.0.0.1", SocketServerConfig.builder().build().host(),
                "a stand-alone server must not expose every interface by default");
    }
}
