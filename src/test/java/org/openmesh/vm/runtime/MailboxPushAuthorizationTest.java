package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

class MailboxPushAuthorizationTest {

    @Test
    void aConfiguredMemberCannotInjectMessagesWithoutATransfer() throws Exception {
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("evil", "127.0.0.1", TestSupport.freePort())
                .build()) {
            node.start();
            ActorId actor = node.createActor("victim", CounterActor.TYPE, false);

            try (TestPeer evil = TestPeer.connect("evil", node.port())) {
                evil.send(new WireMessage.MailboxPush(actor, 1, 7,
                        List.of(new Message(42, "evil", CounterActor.delta(500)))));
                Thread.sleep(300);
            }

            assertEquals(0, CounterActor.value(node.queryState(actor).state()));
        }
    }
}
