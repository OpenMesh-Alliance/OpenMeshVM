package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class TransportFailureLogTest {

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
    void aFailedNonHeartbeatWriteIsVisible() throws Exception {
        Logger logger = Logger.getLogger(TcpTransport.class.getName());
        CapturingHandler handler = new CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (TcpTransport transport = new TcpTransport("a", 0)
                .addPeer("ghost", "127.0.0.1", TestSupport.freePort())) {
            transport.start();
            transport.send("ghost", new WireMessage.Tell(ActorId.of("x"), 1L, new byte[0]));

            long deadline = System.nanoTime() + 5_000_000_000L;
            while (System.nanoTime() < deadline
                    && handler.records.stream().noneMatch(record ->
                            record.getLevel() == Level.WARNING
                                    && record.getMessage().contains("Tell")
                                    && record.getMessage().contains("ghost"))) {
                Thread.sleep(20);
            }
            assertTrue(handler.records.stream().anyMatch(record ->
                            record.getLevel() == Level.WARNING
                                    && record.getMessage().contains("Tell")
                                    && record.getMessage().contains("ghost")),
                    "a failed non-heartbeat send must log WARN");
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
