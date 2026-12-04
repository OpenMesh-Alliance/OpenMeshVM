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

/** Process-level proof for the session-host path: ask, flush, kill, re-ask, delete. */
class SessionFailoverIT {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @Test
    void aDurableSessionSurvivesKillAndCanBeDeleted() throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");

        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        SessionNodeProcess a = SessionNodeProcess.start("a", portA, "b", portB, classes);
        SessionNodeProcess b = SessionNodeProcess.start("b", portB, "a", portA, classes);
        try {
            a.awaitReady();
            b.awaitReady();
            awaitAlive(a);
            awaitAlive(b);

            a.ok("CREATE session-1 durable 16384");
            a.ok("TELL session-1 5");
            awaitState(a, "session-1", 5);
            a.flushEventually("session-1");
            assertEquals("ASK 5", a.command("ASK session-1"));

            a.kill();
            awaitWhere(b, "session-1", "b");
            awaitState(b, "session-1", 5);
            assertEquals("ASK 5", b.command("ASK session-1"));

            b.ok("TELL session-1 3");
            awaitState(b, "session-1", 8);

            b.ok("DELETE session-1");
            assertTrue(b.command("ASK session-1").startsWith("ERR"),
                    "a deleted session must not answer asks");
        } finally {
            a.close();
            b.close();
        }
    }

    private static void awaitState(SessionNodeProcess node, String actor, long expected) {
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
                // owner may still be promoting
            }
            sleepPoll();
        }
        throw new AssertionError("actor " + actor + " did not reach " + expected + " on "
                + node.id + "; last response: " + last);
    }

    private static void awaitWhere(SessionNodeProcess node, String actor, String expectedNode) {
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

    private static void awaitAlive(SessionNodeProcess node) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            String status = node.command("STATUS");
            if (status.startsWith("STATUS ") && status.contains("alive=1")) {
                return;
            }
            sleepPoll();
        }
        throw new AssertionError("node " + node.id + " did not see its peer alive");
    }

    private static void sleepPoll() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while polling", e);
        }
    }

    private static final class SessionNodeProcess implements AutoCloseable {

        private final String id;
        private final Process process;
        private final BufferedWriter stdin;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

        private SessionNodeProcess(String id, Process process, BufferedWriter stdin) {
            this.id = id;
            this.process = process;
            this.stdin = stdin;
        }

        static SessionNodeProcess start(String id, int port, String peerId, int peerPort,
                                        Path classes) throws IOException {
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
            SessionNodeProcess node = new SessionNodeProcess(id, process, stdin);
            Thread.ofVirtual().name("session-process-" + id).start(node::pump);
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
                return awaitLine(SessionFailoverIT::isResponse, WAIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted waiting for node " + id, e);
            }
        }

        void ok(String command) {
            String response = command(command);
            assertTrue(response.startsWith("OK") || response.startsWith("FLUSH")
                            || response.startsWith("DELETE"),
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
                || line.startsWith("FLUSH ") || line.startsWith("WHERE ")
                || line.startsWith("STATUS ") || line.startsWith("ASK ")
                || line.startsWith("DELETE ");
    }
}
