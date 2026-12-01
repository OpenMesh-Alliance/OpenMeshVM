package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A service manager starts the node with stdin at /dev/null; that must not be treated as STOP. */
class NodeMainLifetimeTest {

    @Test
    void stdinEofDoesNotStopTheNode() throws Exception {
        Path empty = Files.createTempFile("openmesh-empty-stdin", ".txt");
        Process process = start(empty);
        try {
            awaitReady(process);
            Thread.sleep(700);
            assertTrue(process.isAlive(), "stdin EOF must not stop the node");
        } finally {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
            Files.deleteIfExists(empty);
        }
    }

    @Test
    void stopCommandExitsTheNode() throws Exception {
        Path input = Files.createTempFile("openmesh-stop-stdin", ".txt");
        Files.writeString(input, "STOP\n", StandardCharsets.UTF_8);
        Process process = start(input);
        try {
            awaitReady(process);
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "STOP must exit the process");
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(input);
        }
    }

    private static Process start(Path input) throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");
        String javaHome = System.getProperty("java.home");
        String java = Path.of(javaHome, "bin",
                System.getProperty("os.name").toLowerCase().contains("win")
                        ? "java.exe" : "java").toString();
        return new ProcessBuilder(List.of(
                java, "-Dfile.encoding=UTF-8", "-Duser.language=en",
                "-cp", classes.toString(),
                "org.openmesh.vm.cli.NodeMain",
                "--id", "a", "--port", "0"))
                .redirectInput(ProcessBuilder.Redirect.from(input.toFile()))
                .redirectErrorStream(true)
                .start();
    }

    private static void awaitReady(Process process) throws Exception {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        Thread.ofVirtual().start(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            } catch (Exception ignored) {
                // process ended
            }
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            String line = lines.poll(100, TimeUnit.MILLISECONDS);
            if (line != null && line.startsWith("READY a ")) {
                return;
            }
        }
        throw new AssertionError("node did not start; last lines: " + lines);
    }
}
