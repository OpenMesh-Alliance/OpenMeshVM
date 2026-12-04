package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;

class InboundCountersTest {

    @Test
    void rejectionsAreCountedAndLoggedAtMostOnce() throws Exception {
        Logger logger = Logger.getLogger(TcpTransport.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (TcpTransport transport = new TcpTransport("a", 0).maxInboundConnections(1)) {
            transport.start();
            try (Socket filler = new Socket("127.0.0.1", transport.port())) {
                Thread.sleep(100); // let the filler take the only inbound slot
                for (int i = 0; i < 10; i++) {
                    try (Socket rejected = new Socket("127.0.0.1", transport.port())) {
                        rejected.setSoTimeout(2_000);
                        rejected.getInputStream().read();
                    } catch (IOException expected) {
                        // a reset is also a rejection
                    }
                }

                TestSupport.await(Duration.ofSeconds(5), () -> transport.inboundRejections() == 10,
                        "all ten rejections counted, got " + transport.inboundRejections());
                long lines = handler.records.stream()
                        .filter(record -> record.getMessage() != null
                                && record.getMessage().contains("rejecting inbound connection"))
                        .count();
                assertTrue(lines <= 1, "the log stays rate-limited, got " + lines);
                assertEquals(0, transport.acceptFailures());
            }
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
