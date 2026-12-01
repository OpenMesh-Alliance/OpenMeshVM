package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.WireMessage;

/**
 * Heartbeat/LEAVE identity mismatches are rejected from the wire and logged. Like the handshake
 * and placement paths, the claimed id must not inject a new line or an unbounded record.
 */
class HeartbeatLogInjectionTest {

    @Test
    void rejectedHeartbeatAndLeaveIdsAreBoundedAndSingleLine() throws Exception {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            String forged = "other\nSEVERE injected " + "x".repeat(1_000_000);
            try (TestPeer evil = TestPeer.connect("evil", node.port())) {
                evil.send(new WireMessage.Heartbeat(forged, 1));
                evil.send(new WireMessage.Leave(forged, 1));
                TestSupport.await(Duration.ofSeconds(10),
                        () -> handler.records.stream().filter(
                                record -> record.getMessage() != null
                                        && record.getMessage().contains("claiming")).count() >= 2,
                        "both rejections to be logged");
            }
            for (LogRecord record : handler.records) {
                String message = record.getMessage();
                if (message == null || !message.contains("claiming")) {
                    continue;
                }
                assertTrue(!message.contains("\n"),
                        "records must stay on one line: " + message.substring(0, 80));
                assertTrue(message.length() < 512,
                        "records must be bounded, was " + message.length());
            }
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
