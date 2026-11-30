package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class DirectoryBootstrapTest {

    @Test
    void aLargeDirectoryIsBootstrapPacedWithoutDroppingPlacements() throws Exception {
        int portA = TestSupport.freePort();
        int portB = TestSupport.freePort();
        int portX = TestSupport.freePort();
        int entries = 5_000;
        try (OpenMeshNode a = TestSupport.counterNode("a", portA)
                .peer("b", "127.0.0.1", portB)
                .peer("x", "127.0.0.1", portX)
                .build()) {
            a.start();
            try (TestPeer x = TestPeer.connect("x", a.port())) {
                for (int i = 0; i < entries; i++) {
                    x.send(new WireMessage.Placement(ActorId.of("remote-" + i), "x", 1, false,
                            CounterActor.TYPE));
                }
                TestSupport.await(TestSupport.WAIT,
                        () -> a.health().directoryEntries() == entries,
                        "source directory to fill");
            }

            try (OpenMeshNode b = TestSupport.counterNode("b", portB)
                    .peer("a", "127.0.0.1", portA)
                    .peer("x", "127.0.0.1", portX)
                    .build()) {
                b.start();
                TestSupport.await(Duration.ofSeconds(15),
                        () -> b.health().directoryEntries() == entries,
                        "late joiner to receive every placement");
                assertEquals(entries, b.health().directoryEntries());
            }
        }
    }
}
