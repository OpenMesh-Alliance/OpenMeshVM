package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/**
 * A service manager normally gives the process /dev/null (or no stdin at all). The node must
 * keep serving after EOF, and termination must end it promptly.
 */
class NodeLifecycleIT {

    @Test
    void theNodeSurvivesClosedStdinAndStopsOnTermination() throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");
        int port = TestSupport.freePort();
        Path emptyStdin = Files.createTempFile("openmesh-stdin", ".txt");
        Process process = start(classes, port, emptyStdin);
        try {
            BlockingQueue<String> lines = new LinkedBlockingQueue<>();
            Thread.ofVirtual().start(() -> pump(process, lines));
            assertTrue(awaitReady(lines, Duration.ofSeconds(10)),
                    "node never printed READY");

            Thread.sleep(1_500);
            assertTrue(process.isAlive(), "the node exited when stdin reached EOF");
            try (Socket socket = new Socket("127.0.0.1", port)) {
                assertTrue(socket.isConnected(), "the node stopped listening");
            }

            long started = System.nanoTime();
            process.destroy();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS),
                    "the node did not exit within 5 s of termination");
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(elapsedMs < 5_000, "shutdown took " + elapsedMs + " ms");
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(emptyStdin);
        }
    }

    private static Process start(Path classes, int port, Path stdin) throws IOException {
        String javaHome = System.getProperty("java.home");
        String java = Path.of(javaHome, "bin",
                System.getProperty("os.name").toLowerCase().contains("win")
                        ? "java.exe" : "java").toString();
        List<String> command = List.of(
                java,
                "-Dfile.encoding=UTF-8",
                "-Duser.language=en",
                "-cp", classes.toString(),
                "org.openmesh.vm.cli.NodeMain",
                "--id", "a",
                "--port", String.valueOf(port));
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectInput(stdin.toFile())
                .start();
    }

    private static void pump(Process process, BlockingQueue<String> lines) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (IOException ignored) {
            // process ended
        }
    }

    private static boolean awaitReady(BlockingQueue<String> lines, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String line = lines.poll(100, TimeUnit.MILLISECONDS);
            if (line != null && line.startsWith("READY a ")) {
                return true;
            }
        }
        return false;
    }
}
