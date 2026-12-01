package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestPeer;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * A tell acknowledgement is only valid from the peer the tell is currently addressed to. Any
 * member that learns the message id must not be able to cancel another node's retry.
 */
class TellAckSenderTest {

    @Test
    void anAckFromAThirdMemberDoesNotCancelThePendingTell() throws Exception {
        ActorId actor = ActorId.of("victim");
        try (ServerSocket bSocket = new ServerSocket(0)) {
            BlockingQueue<Long> pendingAcks = new LinkedBlockingQueue<>();
            BlockingQueue<Long> tellIds = new LinkedBlockingQueue<>();
            Thread.ofVirtual().start(() -> fakeOwner(bSocket, actor, tellIds, pendingAcks));
            try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", bSocket.getLocalPort())
                    .peer("evil", "127.0.0.1", TestSupport.freePort())
                    .failureTimeout(Duration.ofSeconds(10))
                    .build()) {
                a.start();
                TestSupport.await(TestSupport.WAIT, () -> a.placement(actor).isPresent(),
                        "the placement from the fake owner");
                a.tell(actor, new byte[] {1});
                Long messageId = tellIds.poll(5, TimeUnit.SECONDS);
                org.junit.jupiter.api.Assertions.assertNotNull(messageId, "owner got the tell");
                TestSupport.await(TestSupport.WAIT, () -> a.health().pendingTells() == 1,
                        "the tell to be pending");

                try (TestPeer evil = TestPeer.connect("evil", a.port())) {
                    evil.send(new WireMessage.TellAck(actor, messageId));
                    Thread.sleep(300);
                    assertEquals(1, a.health().pendingTells(),
                            "an ack from a third member must not cancel the retry");
                }

                pendingAcks.add(messageId);
                TestSupport.await(TestSupport.WAIT, () -> a.health().pendingTells() == 0,
                        "the owner's own ack to complete the tell");
            }
        }
    }

    private static void fakeOwner(ServerSocket server, ActorId actor,
                                  BlockingQueue<Long> tellIds,
                                  BlockingQueue<Long> pendingAcks) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            writeFrame(out, new WireMessage.Hello("b"));
            writeFrame(out, new WireMessage.Placement(actor, "b", 1, false,
                    CounterActor.TYPE));
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Long id = pendingAcks.take();
                        writeFrame(out, new WireMessage.TellAck(actor, id));
                    }
                } catch (IOException | InterruptedException e) {
                    // node closed
                }
            });
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.Tell tell && tell.actor().equals(actor)) {
                    tellIds.add(tell.messageId());
                }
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
