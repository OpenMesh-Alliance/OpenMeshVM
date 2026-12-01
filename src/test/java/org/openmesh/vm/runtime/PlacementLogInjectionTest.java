package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * Placement and state-sync metadata come from a peer and are logged on rejection. They must be
 * bounded and single-line, like a rejected handshake identity.
 */
class PlacementLogInjectionTest {

    @Test
    void rejectedPlacementMetadataIsBoundedAndSingleLine() throws Exception {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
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
        };
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            String forged = "evil\nSEVERE injected " + "x".repeat(1_000_000);
            ActorId actor = ActorId.of("victim");
            try (TestPeer evil = TestPeer.connect("evil", node.port())) {
                evil.send(new WireMessage.Placement(actor, forged, 1, false,
                        CounterActor.TYPE));
                evil.send(new WireMessage.StateSync(actor, forged, 1, false, CounterActor.TYPE,
                        0, true, 0, new byte[0], List.of(), 1));
                TestSupport.await(Duration.ofSeconds(10), () -> !records.isEmpty(),
                        "a rejection to be logged");
            }
            for (LogRecord record : records) {
                String message = record.getMessage();
                assertTrue(message == null || !message.contains("\n"),
                        "records must stay on one line: " + describe(message));
                assertTrue(message == null || message.length() < 512,
                        "records must be bounded, was " + (message == null ? 0
                                : message.length()));
            }
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }

    private static String describe(String message) {
        return message == null ? "<null>" : message.substring(0, Math.min(80, message.length()));
    }
}
