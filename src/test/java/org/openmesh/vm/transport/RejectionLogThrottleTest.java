package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;

class RejectionLogThrottleTest {

    @Test
    void aRejectionFloodProducesAtMostOneLine() throws Exception {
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

                long rejectionLines = handler.records.stream()
                        .filter(record -> record.getMessage() != null
                                && record.getMessage().contains("rejecting inbound connection"))
                        .count();
                assertTrue(rejectionLines <= 1,
                        "a flood must not produce one line per socket, got " + rejectionLines);
                assertTrue(handler.records.stream().anyMatch(record ->
                                record.getMessage() != null
                                        && record.getMessage().contains("rejecting inbound connection")
                                        && record.getMessage().contains("127.0.0.1")),
                        "the line still names the remote address");
            }
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
