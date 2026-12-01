package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class StateOnlyMailboxTest {

    @Test
    void stateOnlySyncCannotEraseAFlushedMailbox() throws Exception {
        try (OpenMeshNode b = TestSupport.counterNode("b", 0)
                .peer("a", "127.0.0.1", TestSupport.freePort())
                .build()) {
            b.start();
            ActorId actor = ActorId.of("counter-1");
            byte[] state = ByteBuffer.allocate(Long.BYTES).putLong(5).array();
            Message pending = new Message(42, "a", CounterActor.delta(10));

            try (TestPeer a = TestPeer.connect("a", b.port())) {
                a.send(new WireMessage.Placement(actor, "a", 1, true, CounterActor.TYPE));
                a.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        1, true, 1, state, List.of(pending)));
                TestSupport.await(TestSupport.WAIT,
                        () -> b.replicaData(actor)
                                .map(data -> data.mailbox().size() == 1).orElse(false),
                        "full snapshot with one pending message");

                a.send(new WireMessage.StateSync(actor, "a", 1, true, CounterActor.TYPE,
                        2, false, 2, state, List.of()));
                Thread.sleep(300);

                ReplicaData replica = b.replicaData(actor).orElseThrow();
                assertEquals(1, replica.version(), "an inconsistent state-only sync is ignored");
                assertEquals(1, replica.mailbox().size(), "the flushed mailbox must survive");
                a.send(new WireMessage.Leave("a", 0));
            }

            TestSupport.await(TestSupport.WAIT,
                    () -> b.placement(actor).map(p -> p.nodeId().equals("b")).orElse(false),
                    "replica promotion");
            assertEquals(15, CounterActor.value(b.queryState(actor).state()),
                    "the promoted mailbox must still contain the flushed message");
        }
    }
}
