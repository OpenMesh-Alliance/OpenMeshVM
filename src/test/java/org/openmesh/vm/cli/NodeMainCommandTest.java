package org.openmesh.vm.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.runtime.OpenMeshNode;

class NodeMainCommandTest {

    @Test
    void malformedCommandsReturnAStableUsageError() {        PrintStream previous = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            assertTrue(NodeMain.handle(node, "CREATE only-a-name"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("ERR usage: CREATE"));

            output.reset();
            assertTrue(NodeMain.handle(node, "CREATE a durable extra"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("ERR usage: CREATE"));

            output.reset();
            assertTrue(NodeMain.handle(node, "MOVE a"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("ERR usage: MOVE"));
        } finally {
            System.setOut(previous);
        }
    }

    @Test
    void createAskAndDeleteAreSupported() {
        PrintStream previous = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
        try (OpenMeshNode node = TestSupport.counterNode("a", 0).build()) {
            node.start();
            assertTrue(NodeMain.handle(node, "CREATE cli-1 durable 16384"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("OK cli-1 durable 16384"));

            output.reset();
            assertTrue(NodeMain.handle(node, "ASK cli-1"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("ASK 0"));

            assertTrue(NodeMain.handle(node, "TELL cli-1 5"));
            TestSupport.awaitValue(node, org.openmesh.vm.api.ActorId.of("cli-1"), 5);

            output.reset();
            assertTrue(NodeMain.handle(node, "ASK cli-1"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("ASK 5"));

            output.reset();
            assertTrue(NodeMain.handle(node, "DELETE cli-1"));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("DELETE ok"));
        } finally {
            System.setOut(previous);
        }
    }

    @Test
    void theBuildVersionIsAlwaysIdentifiable() {
        assertTrue(NodeMain.buildVersion() != null && !NodeMain.buildVersion().isBlank(),
                "startup must always name a build, even without a jar manifest");
    }
}
