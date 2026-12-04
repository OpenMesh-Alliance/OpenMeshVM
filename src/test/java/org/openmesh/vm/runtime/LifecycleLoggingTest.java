package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

class LifecycleLoggingTest {

    private static final class CapturingHandler extends Handler {
        private final List<LogRecord> records = new CopyOnWriteArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void startAndCloseLogTheNodeIdentityAndConfiguration() {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        CapturingHandler handler = new CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        int port;
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            port = node.port();
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
        assertTrue(handler.records.stream().anyMatch(record ->
                        record.getMessage().contains("started on 127.0.0.1:" + port)
                                && record.getMessage().contains("peers=[]")),
                "startup must log host/port/peers");
        assertTrue(handler.records.stream().anyMatch(record ->
                        record.getMessage().contains("closing gracefully")),
                "close must log a graceful shutdown");
    }
}
