package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;
import org.junit.jupiter.api.Test;

/**
 * An embedding deployment (no CLI) must still emit the documented deterministic format on a
 * non-English JVM; JUL's default formatter localizes both the level name and the timestamp.
 */
class NodeLoggingTest {

    @Test
    void anEmbedderGetsIsoUtcEnglishLevelsOnAGermanJvm() {
        Locale previous = Locale.getDefault();
        Locale.setDefault(Locale.GERMANY);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamHandler handler = new StreamHandler(out, new java.util.logging.SimpleFormatter());
        Logger root = Logger.getLogger("");
        root.addHandler(handler);
        try {
            NodeLogging.install(Level.ALL);
            System.getLogger("openmesh.test").log(System.Logger.Level.WARNING,
                    "[node-a] durable actor c has no replica");
            handler.flush();
        } finally {
            root.removeHandler(handler);
            Locale.setDefault(previous);
        }

        String line = out.toString(StandardCharsets.UTF_8);
        assertTrue(line.matches("(?s)^\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z WARNING "
                        + "\\[node-a] durable actor c has no replica.*"),
                "embedding output must use the documented format: " + line);
        assertTrue(!line.contains("WARNUNG"), "the level name must not be localized: " + line);
    }
}
