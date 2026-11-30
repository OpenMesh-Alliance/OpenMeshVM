package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class StaleTransferTest {

    @Test
    void aTransferAtTheCurrentEpochCannotRewindState() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("d", 0).stateCapacity(256)
                .peer("x", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, false);
            node.tell(actor, CounterActor.delta(5));
            TestSupport.awaitValue(node, actor, 5);

            try (TestPeer x = TestPeer.connect("x", node.port())) {
                x.send(new WireMessage.Transfer(actor, 1, false, CounterActor.TYPE, 1,
                        ByteBuffer.allocate(Long.BYTES).putLong(0).array(), List.of()));
                Thread.sleep(300);
            }

            assertEquals(5, CounterActor.value(node.queryState(actor).state()));
            assertEquals(1, node.queryState(actor).version());
        }
    }
}
