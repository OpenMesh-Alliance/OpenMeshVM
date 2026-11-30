package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

class StateSyncSizeTest {

    @Test
    void theSizeEstimateMatchesTheEncodedFrameExactly() {
        ActorId actor = ActorId.of("actor-1");
        byte[] state = new byte[257];
        List<Message> mailbox = List.of(
                new Message(1, "owner-with-a-longer-name", new byte[3]),
                new Message(2, "peer", new byte[0]),
                new Message(3, "owner-with-a-longer-name", new byte[511]));

        long estimate = OpenMeshNode.stateSyncSize(actor.value(), "owner-node", CounterActor.TYPE,
                state, mailbox);
        WireMessage.StateSync sync = new WireMessage.StateSync(actor, "owner-node", 7, true,
                CounterActor.TYPE, 42, true, 9, state, mailbox);

        assertEquals(Codec.encode(sync).length, estimate);
    }
}
