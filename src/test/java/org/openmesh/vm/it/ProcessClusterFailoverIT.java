package org.openmesh.vm.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;

/**
 * Three real JVMs: every actor created on A is replicated to B or C, then A is killed with
 * destroyForcibly(). The survivors must serve every actor, spread over both, with the flushed
 * state.
 */
class ProcessClusterFailoverIT {

    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final int ACTORS = 20;

    @Test
    void threeNodesSurviveForcedKillOfOne() throws Exception {
        Path classes = Path.of("target/classes").toAbsolutePath();
        assertTrue(Files.isDirectory(classes), "run through Maven so target/classes exists");

        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portC = TestSupport.freePort();
        NodeProcess a = NodeProcess.start("a", portA,
                List.of("b@127.0.0.1:" + portB, "c@127.0.0.1:" + portC), classes);
        NodeProcess b = NodeProcess.start("b", portB,
                List.of("a@127.0.0.1:" + portA, "c@127.0.0.1:" + portC), classes);
        NodeProcess c = NodeProcess.start("c", portC,
                List.of("a@127.0.0.1:" + portA, "b@127.0.0.1:" + portB), classes);
        try {
            a.awaitReady();
            b.awaitReady();
            c.awaitReady();
            a.ok("WAIT b");
            a.ok("WAIT c");
            b.ok("WAIT a");
            c.ok("WAIT a");
            System.out.println("started a/b/c pids=" + a.pid() + "/" + b.pid() + "/" + c.pid());

            for (int i = 0; i < ACTORS; i++) {
                String actor = "actor-" + i;
                a.ok("CREATE " + actor + " durable");
                a.ok("TELL " + actor + " " + (i + 1));
                awaitState(a, actor, i + 1);
                a.ok("FLUSH " + actor);
            }

            a.kill();
            System.out.println("killed node a forcibly (pid " + a.pid() + ")");

            int ownedByB = 0;
            int ownedByC = 0;
            for (int i = 0; i < ACTORS; i++) {
                String actor = "actor-" + i;
                String owner = awaitOwner(b, c, actor);
                if (owner.equals("b")) {
                    ownedByB++;
                } else {
                    ownedByC++;
                }
                awaitState(owner.equals("b") ? b : c, actor, i + 1);
            }
            assertTrue(ownedByB > 0, "node b must take over part of the load");
            assertTrue(ownedByC > 0, "node c must take over part of the load");
            System.out.println("after failover: ownedByB=" + ownedByB + " ownedByC=" + ownedByC
                    + " statusB=" + b.command("STATUS") + " statusC=" + c.command("STATUS"));
        } finally {
            a.close();
            b.close();
            c.close();
        }
    }

    private static String awaitOwner(NodeProcess b, NodeProcess c, String actor) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        String last = "";
        while (System.nanoTime() < deadline) {
            String whereB = b.command("WHERE " + actor);
            String whereC = c.command("WHERE " + actor);
            last = whereB + " / " + whereC;
            for (String where : List.of(whereB, whereC)) {
                if (where.startsWith("WHERE ")) {
                    String owner = where.split("\\s+")[2];
                    if (owner.equals("b") || owner.equals("c")) {
                        return owner;
                    }
                }
            }
            sleepPoll();
        }
        throw new AssertionError("actor " + actor + " has no surviving owner; last: " + last);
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
                // owner may still be promoting
            }
            sleepPoll();
        }
        throw new AssertionError(
                "actor " + actor + " did not reach " + expected + " on " + node.id()
                        + "; last: " + last);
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
