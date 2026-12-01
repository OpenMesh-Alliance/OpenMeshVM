package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

/**
 * A flush rejected by the waiter cap must release the snapshot it reserved but never sent;
 * otherwise the next flush reuses it and waits for an acknowledgement that cannot arrive.
 */
class FlushCapReservationTest {

    @Test
    void aRejectedFlushReleasesItsUnsentSnapshot() throws Exception {
        try (ServerSocket replica = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> silentPeer(replica));
            try (OpenMeshNode node = TestSupport.counterNode("a", 0)
                    .peer("b", "127.0.0.1", replica.getLocalPort())
                    .maxFlushWaiters(1)
                    .failureTimeout(Duration.ofSeconds(30))
                    .build()) {
                node.start();
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE, true);
                node.tell(actor, CounterActor.delta(1));
                TestSupport.awaitValue(node, actor, 1);
                TestSupport.await(TestSupport.WAIT, () -> node.isReplicated(actor),
                        "the actor to get a replica");

                CompletableFuture<Long> first = CompletableFuture.supplyAsync(
                        () -> node.flush(actor, Duration.ofSeconds(1)));
                TestSupport.await(TestSupport.WAIT, () -> node.health().pendingFlushes() == 1,
                        "the first flush to wait");

                node.tell(actor, CounterActor.delta(1));
                TestSupport.awaitValue(node, actor, 2);
                long leaked = node.inFlightFlushSnapshot(actor);
                assertNotEquals(0, leaked, "a full snapshot is in flight");

                assertThrows(IllegalStateException.class, () -> node.flush(actor,
                                Duration.ofMillis(500)),
                        "the second flush hits the waiter cap");
                assertEquals(0, node.inFlightFlushSnapshot(actor),
                        "the rejected flush must release the snapshot it never sent");

                try {
                    first.get();
                } catch (Exception expected) {
                    // the silent replica never acknowledges it; the assertion above is the point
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
            byte[] hello = Codec.encode(new WireMessage.Hello("b"));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Thread.sleep(100);
                        byte[] beat = Codec.encode(new WireMessage.Heartbeat("b", 1));
                        synchronized (out) {
                            out.writeInt(beat.length);
                            out.write(beat);
                            out.flush();
                        }
                    }
                } catch (IOException | InterruptedException e) {
                    // node closed
                }
            });
            while (true) {
                readFrame(in); // never acknowledge any state sync
            }
        } catch (IOException e) {
            // node closed
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
