package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Guards the extraction boundary: the socket package must not depend on the VM packages. */
class PackageBoundaryTest {

    private static final Pattern VM_REFERENCE =
            Pattern.compile("org\\.openmesh\\.vm\\.(?!socket\\b)[A-Za-z_]");

    @Test
    void socketPackageDoesNotReferenceVmPackages() throws IOException {
        List<String> offenders = vmReferences(Path.of("src/main/java/org/openmesh/vm/socket"));
        assertTrue(offenders.isEmpty(), "socket package must not depend on the VM: " + offenders);
    }

    @Test
    void aFullyQualifiedReferenceIsCaughtAnywhereInTheFile() throws IOException {
        Path dir = Files.createTempDirectory("openmesh-boundary");
        try {
            Files.writeString(dir.resolve("Leak.java"),
                    "class Leak {\n"
                            + "    Object actor = org.openmesh.vm.api.ActorId.of(\"x\");\n"
                            + "}\n");
            List<String> offenders = vmReferences(dir);
            assertFalse(offenders.isEmpty(),
                    "a fully qualified VM reference must fail the boundary guard");
        } finally {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    private static List<String> vmReferences(Path dir) throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (VM_REFERENCE.matcher(lines.get(i)).find()) {
                        offenders.add(file.getFileName() + ":" + (i + 1) + ": "
                                + lines.get(i).strip());
                    }
                }
            }
        }
        return offenders;
    }
}
