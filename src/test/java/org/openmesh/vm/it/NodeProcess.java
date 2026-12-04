package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A real NodeMain JVM driven through stdin/stdout, for process-level tests. */
final class NodeProcess implements AutoCloseable {

    static final Duration WAIT = Duration.ofSeconds(90);

    private final String id;
    private final Process process;
    private final BufferedWriter stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

    private NodeProcess(String id, Process process, BufferedWriter stdin) {
        this.id = id;
        this.process = process;
        this.stdin = stdin;
    }

    static NodeProcess start(String id, int port, String peerId, int peerPort, Path classes)
            throws IOException {
        return start(id, port, List.of(peerId + "@127.0.0.1:" + peerPort), classes);
    }

    static NodeProcess start(String id, int port, List<String> peers, Path classes)
            throws IOException {
        String javaHome = System.getProperty("java.home");
        String java = Path.of(javaHome, "bin",
                System.getProperty("os.name").toLowerCase().contains("win")
                        ? "java.exe" : "java").toString();
        List<String> command = new ArrayList<>(List.of(
                java,
                "-Dfile.encoding=UTF-8",
                "-Duser.language=en",
                "-cp", classes.toString(),
                "org.openmesh.vm.cli.NodeMain",
                "--id", id,
                "--port", String.valueOf(port),
                "--peers", String.join(",", peers),
                "--failure-timeout-ms", "800",
                "--call-timeout-ms", "5000"));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        BufferedWriter stdin = new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        NodeProcess node = new NodeProcess(id, process, stdin);
        Thread.ofVirtual().name("process-" + id).start(node::pump);
        return node;
    }

    private void pump() {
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

    void awaitReady() throws InterruptedException {
        awaitLine(line -> line.startsWith("READY " + id + " "), WAIT);
    }

    String command(String command) {
        try {
            stdin.write(command);
            stdin.newLine();
            stdin.flush();
        } catch (IOException e) {
            throw new IllegalStateException("cannot write to node " + id, e);
        }
        try {
            return awaitLine(NodeProcess::isResponse, WAIT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for node " + id, e);
        }
    }

    void ok(String command) {
        String response = command(command);
        assertTrue(response.startsWith("OK") || response.startsWith("FLUSH"),
                "command '" + command + "' failed on " + id + ": " + response);
    }

    /** FLUSH can fail until the first heartbeat assigns a replica; retry within the test wait. */
    void flushEventually(String actor) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        String last = "";
        while (System.nanoTime() < deadline) {
            last = command("FLUSH " + actor);
            if (last.startsWith("FLUSH")) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while flushing " + actor, e);
            }
        }
        throw new AssertionError("FLUSH " + actor + " never succeeded on " + id
                + "; last response: " + last);
    }

    private String awaitLine(java.util.function.Predicate<String> predicate, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String line = lines.poll(100, TimeUnit.MILLISECONDS);
            if (line != null && predicate.test(line)) {
                return line;
            }
        }
        throw new IllegalStateException("timed out waiting for output from node " + id
                + " (alive=" + process.isAlive() + ", buffered=" + lines + ")");
    }

    String id() {
        return id;
    }

    long pid() {
        return process.pid();
    }

    void kill() throws InterruptedException {
        process.destroyForcibly();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "process " + id + " did not die");
    }

    @Override
    public void close() {
        try {
            stdin.close();
        } catch (IOException ignored) {
            // closing anyway
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private static boolean isResponse(String line) {
        return line.startsWith("OK") || line.startsWith("ERR") || line.startsWith("STATE ")
                || line.startsWith("FLUSH ") || line.startsWith("WHERE ")
                || line.startsWith("STATUS ") || line.startsWith("READY ");
    }
}
