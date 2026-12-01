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
    void theBuildVersionIsAlwaysIdentifiable() {
        assertTrue(NodeMain.buildVersion() != null && !NodeMain.buildVersion().isBlank(),
                "startup must always name a build, even without a jar manifest");
    }
}
