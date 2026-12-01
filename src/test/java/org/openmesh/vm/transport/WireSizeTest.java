package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;

class WireSizeTest {

    @Test
    void countsStateMailboxAndEveryUntrustedField() {
        ActorId actor = ActorId.of("actor");
        String owner = "o".repeat(1_000);
        byte[] state = new byte[1024 * 1024];
        Message message = new Message(1, "s".repeat(100), new byte[512]);
        WireMessage.StateSync sync = new WireMessage.StateSync(actor, owner, 1, true,
                "type", 2, true, 2, state, List.of(message), 3);
        long estimate = WireSize.estimate(sync);
        assertTrue(estimate >= state.length + 1_000 + 512 + 100,
                "state, owner and mailbox bytes must all count: " + estimate);

        WireMessage.QueryReply reply = new WireMessage.QueryReply(1, true, actor, owner, 0,
                state, 0);
        assertTrue(WireSize.estimate(reply) >= state.length + 1_000,
                "a query reply's state must count");
    }
}
