package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestLogs;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.transport.TcpTransport;

/**
 * Debugging an unreachable peer must not produce one heartbeat record per tick per direction:
 * that is roughly 1.8 million records per day for one dead peer.
 */
class HeartbeatLogRateTest {

    @Test
    void heartbeatDebugLoggingIsRateLimited() throws Exception {
        TestLogs.CapturingHandler nodeLogs = capture(OpenMeshNode.class);
        TestLogs.CapturingHandler transportLogs = capture(TcpTransport.class);
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("b", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            Thread.sleep(2_000);
        } finally {
            release(OpenMeshNode.class, nodeLogs);
            release(TcpTransport.class, transportLogs);
        }

        List<LogRecord> records = new CopyOnWriteArrayList<>();
        records.addAll(nodeLogs.records);
        records.addAll(transportLogs.records);
        long heartbeatRecords = records.stream()
                .filter(record -> record.getLevel() == Level.FINE)
                .filter(record -> record.getMessage() != null
                        && record.getMessage().toLowerCase().contains("heartbeat"))
                .count();
        assertTrue(heartbeatRecords < 20,
                "heartbeat debug logging was not rate-limited: " + heartbeatRecords);
    }

    private static TestLogs.CapturingHandler capture(Class<?> type) {
        Logger logger = Logger.getLogger(type.getName());
        TestLogs.CapturingHandler handler = new TestLogs.CapturingHandler();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        return handler;
    }

    private static void release(Class<?> type, TestLogs.CapturingHandler handler) {
        Logger.getLogger(type.getName()).removeHandler(handler);
    }
}
