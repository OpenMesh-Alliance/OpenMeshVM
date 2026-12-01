package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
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
 * Real two-process proof: migrate an actor, then kill its owner with destroyForcibly() (the
 * Windows equivalent of SIGKILL). The replica must take over with the last flushed state.
 */
class ProcessFailoverIT {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @Test
    void migratesAndSurvivesKillMinusNine() throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");

        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        NodeProcess a = NodeProcess.start("a", portA, "b", portB, classes);
        NodeProcess b = NodeProcess.start("b", portB, "a", portA, classes);
        try {
            a.awaitReady();
            b.awaitReady();
            System.out.println("started node a pid=" + a.pid() + " port=" + portA
                    + ", node b pid=" + b.pid() + " port=" + portB);

            a.ok("CREATE counter-1 durable");
            a.ok("TELL counter-1 1");
            a.ok("TELL counter-1 2");
            awaitState(a, "counter-1", 3);
            a.flushEventually("counter-1");

            a.ok("CREATE counter-2 durable");
            a.ok("TELL counter-2 5");
            awaitState(a, "counter-2", 5);
            a.flushEventually("counter-2");
            a.ok("MOVE counter-2 b");
            awaitWhere(b, "counter-2", "b");
            awaitState(b, "counter-2", 5);

            a.kill();
            System.out.println("killed node a forcibly (pid " + a.pid() + ")");

            awaitWhere(b, "counter-1", "b");
            awaitState(b, "counter-1", 3);
            System.out.println("node b serves counter-1 with the flushed state: "
                    + b.command("STATE counter-1"));
            b.ok("TELL counter-1 4");
            awaitState(b, "counter-1", 7);
            awaitState(b, "counter-2", 5);
            System.out.println("after failover: " + b.command("STATE counter-1")
                    + " / " + b.command("STATE counter-2"));
        } finally {
            a.close();
            b.close();
        }
    }

    private static void awaitState(NodeProcess node, String actor, long expected) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        String last = "";
        while (System.nanoTime() < deadline) {
            try {
                String response = node.command("STATE " + actor);
                last = response;
                if (response.startsWith("STATE ")) {
                    String[] parts = response.split("\\s+");
                    if (Long.parseLong(parts[2]) == expected) {
                        return;
                    }
                }
            } catch (RuntimeException ignored) {
                // owner may still be moving / promoting
            }
            sleepPoll();
        }
        throw new AssertionError(
                "actor " + actor + " did not reach " + expected + " on " + node.id
                        + "; last response: " + last);
    }

    private static void awaitWhere(NodeProcess node, String actor, String expectedNode) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            String response = node.command("WHERE " + actor);
            if (response.startsWith("WHERE ")) {
                String[] parts = response.split("\\s+");
                if (parts[2].equals(expectedNode)) {
                    return;
                }
            }
            sleepPoll();
        }
        throw new AssertionError("actor " + actor + " did not reach node " + expectedNode);
    }

    private static void sleepPoll() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while polling", e);
        }
    }

    private static final class NodeProcess implements AutoCloseable {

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
                    "--id", id,
                    "--port", String.valueOf(port),
                    "--peers", peerId + "@127.0.0.1:" + peerPort,
                    "--failure-timeout-ms", "800",
                    "--call-timeout-ms", "5000");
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
                return awaitLine(ProcessFailoverIT::isResponse, WAIT);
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

        void flushEventually(String actor) {
            long deadline = System.nanoTime() + WAIT.toNanos();
            String last = "";
            while (System.nanoTime() < deadline) {
                last = command("FLUSH " + actor);
                if (last.startsWith("FLUSH")) {
                    return;
                }
                sleepPoll();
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
            throw new IllegalStateException("timed out waiting for output from node " + id);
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
    }

    private static boolean isResponse(String line) {
        return line.startsWith("OK") || line.startsWith("ERR") || line.startsWith("STATE ")
                || line.startsWith("FLUSH ") || line.startsWith("WHERE ");
    }
}
