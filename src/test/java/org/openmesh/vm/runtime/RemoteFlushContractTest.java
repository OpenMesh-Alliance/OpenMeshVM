package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.WireMessage;

/**
 * A durable actor without a replica must fail a flush the same way locally and remotely: the
 * remote reply must never claim success that the owner would refuse locally.
 */
class RemoteFlushContractTest {

    @Test
    void aRemoteFlushWithoutAReplicaReportsFailure() throws Exception {
        int probePort = TestSupport.freePort();
        try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                .peer("probe", "127.0.0.1", probePort)
                .build()) {
            node.start();
            ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
            assertThrows(IllegalStateException.class, () -> node.flush(actor),
                    "the local contract is a failed flush without a replica");

            try (TestPeer probe = TestPeer.connect("probe", node.port())) {
                probe.send(new WireMessage.Flush(actor, 42L));
                WireMessage reply = probe.receive();
                assertTrue(reply instanceof WireMessage.FlushReply,
                        "expected a flush reply, got " + reply);
                WireMessage.FlushReply flushReply = (WireMessage.FlushReply) reply;
                assertFalse(flushReply.ok(),
                        "a remote flush without a replica must not report success");
                assertTrue(flushReply.error().contains("replica"),
                        "the error should name the missing replica: " + flushReply.error());
            }
        }
    }
}
