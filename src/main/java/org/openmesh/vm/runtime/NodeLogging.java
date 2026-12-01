package org.openmesh.vm.runtime;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Installable log output for embedders.
 *
 * <p>The runtime logs through {@link System.Logger}, which the JDK forwards to
 * {@code java.util.logging}. JUL's default formatter localizes level names and timestamps, so a
 * deployment on a non-English JVM produces lines that do not match the documented
 * {@code <ISO-8601 UTC> <LEVEL> <message>} shape. Calling {@link #install(Level)} from the
 * embedding entry point makes the output deterministic without the CLI.</p>
 */
public final class NodeLogging {

    private NodeLogging() {
    }

    /** Installs the deterministic formatter and level on the JUL root logger. */
    public static void install(Level level) {
        Logger root = Logger.getLogger("");
        root.setLevel(level);
        for (Handler handler : root.getHandlers()) {
            handler.setLevel(level);
            handler.setFormatter(new PlainFormatter());
        }
    }

    /** Installs the deterministic formatter with the named level (e.g. {@code WARN}). */
    public static void install(String levelName) {
        install(parseLevel(levelName));
    }

    /** Maps the CLI vocabulary to JUL levels; unknown names are parsed by JUL. */
    public static Level parseLevel(String name) {
        return switch (name.toUpperCase(java.util.Locale.ROOT)) {
            case "DEBUG", "TRACE" -> Level.FINE;
            case "INFO" -> Level.INFO;
            case "WARN", "WARNING" -> Level.WARNING;
            case "ERROR" -> Level.SEVERE;
            default -> Level.parse(name.toUpperCase(java.util.Locale.ROOT));
        };
    }

    /**
     * Deterministic log format: {@code <ISO-8601 UTC> <LEVEL> <message>}. The level name is the
     * JUL constant, never a locale-specific translation, and the timestamp is UTC.
     */
    public static final class PlainFormatter extends Formatter {

        @Override
        public String format(LogRecord record) {
            StringBuilder line = new StringBuilder()
                    .append(Instant.ofEpochMilli(record.getMillis()))
                    .append(' ')
                    .append(record.getLevel().getName())
                    .append(' ')
                    .append(formatMessage(record))
                    .append(System.lineSeparator());
            if (record.getThrown() != null) {
                StringWriter trace = new StringWriter();
                record.getThrown().printStackTrace(new PrintWriter(trace));
                line.append(trace);
            }
            return line.toString();
        }
    }
}
