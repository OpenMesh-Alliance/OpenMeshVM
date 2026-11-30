package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorId;

class FailureTelemetryTest {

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
    void actorFailuresKeepTheThrowableAndDropsAreWarnings() throws Exception {
        Logger actorLogger = Logger.getLogger(ActorCell.class.getName());
        Logger nodeLogger = Logger.getLogger(OpenMeshNode.class.getName());
        CapturingHandler actorRecords = new CapturingHandler();
        CapturingHandler nodeRecords = new CapturingHandler();
        Level actorLevel = actorLogger.getLevel();
        Level nodeLevel = nodeLogger.getLevel();
        actorLogger.setLevel(Level.ALL);
        nodeLogger.setLevel(Level.ALL);
        actorLogger.addHandler(actorRecords);
        nodeLogger.addHandler(nodeRecords);
        try {
            Actor boom = (context, message) -> {
                throw new IllegalStateException("boom");
            };
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .actorType("boom", () -> boom)
                    .build()) {
                node.start();
                ActorId actor = node.createActor("boom-1", "boom", false);
                node.tell(actor, new byte[0]);
                TestSupport.await(TestSupport.WAIT,
                        () -> node.queryState(actor).version() == 1,
                        "failing message to be consumed");

                LogRecord failure = actorRecords.records.stream()
                        .filter(record -> record.getThrown() != null)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("actor failure had no throwable"));
                assertEquals(Level.SEVERE, failure.getLevel());
                assertTrue(failure.getMessage().contains("boom-1"));

                node.tell(ActorId.of("nobody"), new byte[0]);
                assertTrue(nodeRecords.records.stream()
                                .anyMatch(record -> record.getLevel() == Level.WARNING
                                        && record.getMessage().contains("nobody")),
                        "unknown-actor drop should be a warning");
            }
        } finally {
            actorLogger.removeHandler(actorRecords);
            nodeLogger.removeHandler(nodeRecords);
            actorLogger.setLevel(actorLevel);
            nodeLogger.setLevel(nodeLevel);
        }
    }
}
