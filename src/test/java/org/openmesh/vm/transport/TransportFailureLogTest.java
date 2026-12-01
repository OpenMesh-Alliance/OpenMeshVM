package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;

class TransportFailureLogTest {


    @Test
    void aFailedNonHeartbeatWriteIsVisible() throws Exception {
        Logger logger = Logger.getLogger(TcpTransport.class.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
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
                                    && record.getMessage().contains("ghost")
                                    && record.getMessage().contains("[a]")),
                    "a failed non-heartbeat send must log WARN with the node id");
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
    }
}
