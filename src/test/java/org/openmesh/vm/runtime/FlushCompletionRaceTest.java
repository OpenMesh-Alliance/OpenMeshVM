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
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * A flush must complete when the snapshot it reserved was already acknowledged, even if the ack
 * arrived in the window between reserving it and registering the waiter.
 */
class FlushCompletionRaceTest {

    @Test
    void anAckThatArrivesBeforeTheWaiterStillCompletesTheFlush() throws Exception {
        try (ServerSocket replica = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> ackWithDelay(replica));
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replica.getLocalPort())
                    .failureTimeout(Duration.ofSeconds(30))
                    .build()) {
                node.start();
                TestSupport.await(TestSupport.WAIT, () -> node.isAlive("b"),
                        "replica peer to contact");
                // Hold the flush between its reservation and its waiter registration so the
                // acknowledgement of the in-flight snapshot lands inside that window.
                node.setFlushWaiterHook(() -> sleep(500));
                ActorId actor = node.createActor("race-1", CounterActor.TYPE, true);

                assertEquals(0, node.flush(actor, Duration.ofSeconds(3)),
                        "a flush whose snapshot was already acked must not time out");
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void ackWithDelay(ServerSocket server) {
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
                if (message instanceof WireMessage.StateSync sync) {
                    sleep(200);
                    writeFrame(out, new WireMessage.StateAck(sync.actor(), sync.version(),
                            sync.snapshotId()));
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
