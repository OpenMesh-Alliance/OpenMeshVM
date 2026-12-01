package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * The move timer follows the caller's timeout, but the late-mailbox push used `callTimeout`. A
 * caller asking for a longer move must not be failed at the node-wide default.
 */
class MovePushDeadlineTest {

    @Test
    void aMoveUsesTheCallersDeadlineForTheLateMailbox() throws Exception {
        ActorId[] moved = new ActorId[1];
        try (ServerSocket target = new ServerSocket(0)) {
            CountDownLatch transferReceived = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> fakeTarget(target, moved, transferReceived));
            try (OpenMeshNode a = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", target.getLocalPort())
                    .callTimeout(Duration.ofMillis(300))
                    .failureTimeout(Duration.ofSeconds(30))
                    .build()) {
                a.start();
                TestSupport.await(TestSupport.WAIT, () -> a.isAlive("b"), "peer contact");
                ActorId actor = a.createActor("volatile-1", CounterActor.TYPE, false);
                moved[0] = actor;

                AtomicReference<Throwable> failure = new AtomicReference<>();
                CountDownLatch done = new CountDownLatch(1);
                Thread.ofVirtual().start(() -> {
                    try {
                        a.move(actor, "b", Duration.ofSeconds(3));
                    } catch (Throwable e) {
                        failure.set(e);
                    } finally {
                        done.countDown();
                    }
                });
                assertTrue(transferReceived.await(5, TimeUnit.SECONDS),
                        "the transfer to reach the target");
                // Accepted after the freeze: it can only reach the target through the push.
                a.tell(actor, CounterActor.delta(1));

                assertTrue(done.await(5, TimeUnit.SECONDS), "the move to finish");
                assertNull(failure.get(), "the move must honour the caller's 3 s deadline: "
                        + failure.get());
                assertEquals("b", a.placement(actor).orElseThrow().nodeId());
            }
        }
    }

    private static void fakeTarget(ServerSocket server, ActorId[] actor,
                                   CountDownLatch transferReceived) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            writeFrame(out, new WireMessage.Hello("b"));
            Thread.ofVirtual().start(() -> heartbeat(out));
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.Transfer transfer) {
                    transferReceived.countDown();
                    sleep(200);
                    writeFrame(out, new WireMessage.TransferAck(transfer.actor(),
                            transfer.epoch()));
                } else if (message instanceof WireMessage.MailboxPush push) {
                    sleep(800); // longer than the 300 ms callTimeout, inside the 3 s move
                    writeFrame(out, new WireMessage.MailboxPushAck(push.actor(), push.epoch()));
                }
            }
        } catch (IOException e) {
            // node closed
        }
    }

    private static void heartbeat(DataOutputStream out) {
        try {
            while (true) {
                Thread.sleep(100);
                writeFrame(out, new WireMessage.Heartbeat("b", 1));
            }
        } catch (IOException | InterruptedException e) {
            // node closed
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
