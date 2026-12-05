package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.api.Utf8;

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

    @Test
    void countsEveryHealthPeerId() {
        List<String> peers = IntStream.range(0, 200).mapToObj(i -> "peer-" + i).toList();
        long none = WireSize.estimate(healthReply(List.of()));
        long many = WireSize.estimate(healthReply(peers));

        assertTrue(many > none, "more peer ids must estimate more: " + none + " vs " + many);
        long strings = Utf8.encodedLength("b") + Utf8.encodedLength("b");
        for (String peer : peers) {
            strings += Utf8.encodedLength(peer);
        }
        assertTrue(many >= strings,
                "the estimate must cover every node, error, and peer string: "
                        + many + " < " + strings);
    }

    private static WireMessage.HealthReply healthReply(List<String> peers) {
        WireMessage.WireHealth health = new WireMessage.WireHealth("b", true, false,
                0, 0, 0, 0, 0, 0, peers, 0L, 0, 0L, 0, 0, 0, 0, 0L,
                0, 0, 0, 0, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0, 0L, 0L, 0L, 0, null);
        return new WireMessage.HealthReply(1L, true, "b", "", health);
    }
}
