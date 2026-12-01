package org.openmesh.vm.socket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Guards the extraction boundary: the socket package must not depend on the VM packages. */
class PackageBoundaryTest {

    @Test
    void socketPackageDoesNotImportVmPackages() throws IOException {
        Path dir = Path.of("src/main/java/org/openmesh/vm/socket");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    String trimmed = line.strip();
                    if (trimmed.startsWith("import org.openmesh.vm.")
                            && !trimmed.startsWith("import org.openmesh.vm.socket.")) {
                        offenders.add(file.getFileName() + ": " + trimmed);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "socket package must not depend on the VM: " + offenders);
    }
}
