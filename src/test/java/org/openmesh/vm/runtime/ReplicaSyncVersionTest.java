package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class ReplicaSyncVersionTest {

    @Test
    void equalStateVersionOnlyAcceptsANewerMailboxVersion() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("d", 0).stateCapacity(256)
                .peer("a", "127.0.0.1", TestSupport.freePort()).build()) {
            node.start();
            ActorId actor = ActorId.of("actor-1");
            byte[] state = ByteBuffer.allocate(Long.BYTES).putLong(3).array();
            Message pending = new Message(1, "a", new byte[] {7});

            try (TestPeer peer = TestPeer.connect("a", node.port())) {
                peer.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        2, true, 5, state, List.of(pending)));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.replicaData(actor).map(data -> data.version() == 2
                                && data.mailbox().size() == 1).orElse(false),
                        "initial replica");

                peer.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        2, true, 4, state, List.of()));
                Thread.sleep(200);
                assertEquals(1, node.replicaData(actor).orElseThrow().mailbox().size(),
                        "an older mailbox version must not overwrite");

                peer.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        2, true, 6, state, List.of()));
                TestSupport.await(Duration.ofSeconds(5),
                        () -> node.replicaData(actor).map(data -> data.mailbox().isEmpty())
                                .orElse(false),
                        "newer mailbox version to replace the mailbox");
            }
        }
    }
}
