package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Invalid option values must be usage errors, not raw Java stack traces. */
class NodeOptionErrorIT {

    @Test
    void invalidOptionValuesPrintUsageAndExitNonZero() throws Exception {
        assertUsageError("--id", "a", "--port", "abc");
        assertUsageError("--id", "a", "--port", "7000", "--log-level", "VERBOSE");
        assertUsageError("--id", "a", "--port", "7000", "--peers", "nonsense");
        assertUsageError("--port", "7000");
    }

    private static void assertUsageError(String... args) throws IOException, InterruptedException {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");
        String javaHome = System.getProperty("java.home");
        String java = Path.of(javaHome, "bin",
                System.getProperty("os.name").toLowerCase().contains("win")
                        ? "java.exe" : "java").toString();
        List<String> command = new java.util.ArrayList<>();
        command.add(java);
        command.add("-cp");
        command.add(classes.toString());
        command.add("org.openmesh.vm.cli.NodeMain");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "the process to exit");
        assertEquals(2, process.exitValue(), "usage errors exit with status 2: " + output);
        assertTrue(output.contains("ERR "), "expected a usage error line: " + output);
        assertTrue(output.contains("usage: NodeMain"), "expected the usage line: " + output);
        assertTrue(output.contains("WARN"),
                "both usage strings must advertise the documented levels: " + output);
        assertTrue(!output.contains("\tat "), "no stack trace: " + output);
    }

    @Test
    void invalidConfigurationValuesAlsoExitWithAUsageError() throws Exception {
        assertUsageError("--id", "a", "--port", "70000");
        assertUsageError("--id", "a", "--port", "7000", "--failure-timeout-ms", "100");
        assertUsageError("--id", "a", "--port", "7000", "--call-timeout-ms", "0");
    }
}
