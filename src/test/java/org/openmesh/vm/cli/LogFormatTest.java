package org.openmesh.vm.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.runtime.NodeLogging;

class LogFormatTest {

    @Test
    void theLogFormatIsIsoUtcWithStableLevelNames() {
        LogRecord record = new LogRecord(Level.WARNING, "[a] durable actor c has no replica");
        record.setInstant(Instant.EPOCH);
        record.setLoggerName("test");
        String line = new NodeLogging.PlainFormatter().format(record);
        assertEquals("1970-01-01T00:00:00Z WARNING [a] durable actor c has no replica"
                + System.lineSeparator(), line);
    }

    @Test
    void aThrowableIsIncludedWithoutChangingTheFirstLine() {
        LogRecord record = new LogRecord(Level.SEVERE, "boom");
        record.setInstant(Instant.ofEpochSecond(1));
        record.setThrown(new IllegalStateException("bad state"));
        String line = new NodeLogging.PlainFormatter().format(record);
        assertTrue(line.startsWith("1970-01-01T00:00:01Z SEVERE boom" + System.lineSeparator()));
        assertTrue(line.contains("IllegalStateException: bad state"));
    }
}
