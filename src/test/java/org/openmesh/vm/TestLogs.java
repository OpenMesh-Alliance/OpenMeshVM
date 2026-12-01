package org.openmesh.vm;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** Shared log-capture scaffolding for tests. */
public final class TestLogs {

    private TestLogs() {
    }

    /** Collects every published record so a test can assert on level, message, and throwable. */
    public static final class CapturingHandler extends Handler {

        public final List<LogRecord> records = new CopyOnWriteArrayList<>();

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
}
