package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
            a.ok("WAIT b");
            b.ok("WAIT a");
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
                "actor " + actor + " did not reach " + expected + " on " + node.id()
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
}
