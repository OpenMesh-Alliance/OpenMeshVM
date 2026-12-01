package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class NodeLogAttributionTest {


    @Test
    void operationalWarningsNameTheNode() {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try (OpenMeshNode node = TestSupport.counterNode("node-a", 0).build()) {
            node.start();
            node.tell(ActorId.of("missing"), new byte[0]);
            assertTrue(handler.records.stream().anyMatch(record ->
                            record.getLevel() == Level.WARNING
                                    && record.getMessage().contains("[node-a]")
                                    && record.getMessage().contains("missing")),
                    "warning must name the node and actor");
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
