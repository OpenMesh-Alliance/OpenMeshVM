package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/**
 * The documented deterministic format must hold with a non-English default locale. JUL's default
 * formatter would print {@code Dez. 01, 2026 ... WARNUNG: ...} here.
 */
class LocaleLogFormatIT {

    @Test
    void aGermanJvmStillLogsIsoUtcWithEnglishLevels() throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");
        int port = TestSupport.freePort();
        String javaHome = System.getProperty("java.home");
        String java = Path.of(javaHome, "bin",
                System.getProperty("os.name").toLowerCase().contains("win")
                        ? "java.exe" : "java").toString();
        List<String> command = List.of(java,
                "-Duser.language=de", "-Duser.country=DE", "-Duser.variant=DE",
                "-Dfile.encoding=UTF-8",
                "-cp", classes.toString(),
                "org.openmesh.vm.cli.NodeMain",
                "--id", "a", "--port", String.valueOf(port));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            assertTrue(awaitLine(reader, "READY a " + port, Duration.ofSeconds(10)),
                    "the node never started");
            OutputStream stdin = process.getOutputStream();
            stdin.write("CREATE counter-1 durable\n".getBytes(StandardCharsets.UTF_8));
            stdin.flush();

            String line;
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            boolean matched = false;
            while (System.nanoTime() < deadline && (line = reader.readLine()) != null) {
                if (line.matches("^\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z WARNING \\[a] durable actor "
                        + "counter-1 has no replica.*")) {
                    matched = true;
                    break;
                }
                assertTrue(!line.contains("WARNUNG") && !line.contains("Dez."),
                        "a localized log line leaked through: " + line);
            }
            assertTrue(matched, "expected an ISO-8601 UTC WARNING line on a German JVM");
        } finally {
            process.destroy();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "the node to stop");
            process.destroyForcibly();
        }
    }

    private static boolean awaitLine(BufferedReader reader, String prefix, Duration timeout)
            throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String line = reader.readLine();
            if (line == null) {
                return false;
            }
            if (line.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
