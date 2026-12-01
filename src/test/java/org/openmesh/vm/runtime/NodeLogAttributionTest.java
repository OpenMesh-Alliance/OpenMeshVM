package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;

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

    @Test
    void aLostReplicaWarningNamesTheNode() throws Exception {
        Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        Level previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        OpenMeshNode a = TestSupport.counterNode("node-a", portA)
                .peer("b", "127.0.0.1", portB)
                .failureTimeout(Duration.ofMillis(300))
                .build();
        OpenMeshNode b = TestSupport.counterNode("b", portB)
                .peer("node-a", "127.0.0.1", portA)
                .failureTimeout(Duration.ofMillis(300))
                .build();
        try {
            a.start();
            b.start();
            TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
            ActorId actor = a.createActor("counter-1", CounterActor.TYPE, true);
            TestSupport.await(TestSupport.WAIT, () -> a.isReplicated(actor), "replica");
            b.crash();

            TestSupport.await(Duration.ofSeconds(5),
                    () -> handler.records.stream().anyMatch(record ->
                            record.getLevel() == Level.WARNING
                                    && record.getMessage().contains("[node-a]")
                                    && record.getMessage().contains("lost its replica")),
                    "a lost replica to be logged with the node id");
        } finally {
            a.close();
            b.close();
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
