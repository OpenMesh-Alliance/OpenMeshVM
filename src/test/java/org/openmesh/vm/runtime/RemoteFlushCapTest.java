package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/** A remote flush that would exceed the waiter cap gets an immediate failure reply. */
class RemoteFlushCapTest {

    @Test
    void aRemoteFlushAtTheCapGetsAFailureReply() throws Exception {
        try (ServerSocket replica = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> silentPeer(replica));
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replica.getLocalPort())
                    .peer("probe", "127.0.0.1", TestSupport.freePort())
                    .maxFlushWaiters(1)
                    .failureTimeout(Duration.ofSeconds(30))
                    .build()) {
                node.start();
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
                TestSupport.await(TestSupport.WAIT, () -> node.isReplicated(actor),
                        "the actor to get a replica");

                try (TestPeer probe = TestPeer.connect("probe", node.port())) {
                    probe.send(new WireMessage.Flush(actor, 1L));
                    TestSupport.await(TestSupport.WAIT,
                            () -> node.health().pendingFlushes() == 1,
                            "the first flush to wait");
                    probe.send(new WireMessage.Flush(actor, 2L));

                    WireMessage reply;
                    do {
                        reply = probe.receive();
                    } while (!(reply instanceof WireMessage.FlushReply flushReply
                            && flushReply.requestId() == 2L));
                    WireMessage.FlushReply cap = (WireMessage.FlushReply) reply;
                    assertFalse(cap.ok(), "a flush above the cap must fail");
                    assertTrue(cap.error().contains("too many pending flushes"),
                            "the reply names the cap: " + cap.error());
                }
            }
        }
    }

    private static void silentPeer(ServerSocket server) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            writeFrame(out, new WireMessage.Hello("b"));
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Thread.sleep(100);
                        writeFrame(out, new WireMessage.Heartbeat("b", 1));
                    }
                } catch (IOException | InterruptedException e) {
                    // node closed
                }
            });
            while (true) {
                readFrame(in); // never ack a state sync
            }
        } catch (IOException e) {
            // node closed
        }
    }

    private static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
        byte[] payload = Codec.encode(message);
        synchronized (out) {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
