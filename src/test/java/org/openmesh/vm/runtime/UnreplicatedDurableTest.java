package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

class UnreplicatedDurableTest {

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
    void aDurableActorWithoutReplicaIsLoudAndVisible() {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        CapturingHandler handler = new CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", "counter", true);

            assertTrue(handler.records.stream().anyMatch(record ->
                            record.getLevel() == Level.WARNING
                                    && record.getMessage().contains("counter-1")
                                    && record.getMessage().contains("no replica")),
                    "creation without a replica should warn");
            assertEquals(1, node.health().unreplicatedDurableActors());
            assertThrows(IllegalStateException.class, () -> node.flush(actor));
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
