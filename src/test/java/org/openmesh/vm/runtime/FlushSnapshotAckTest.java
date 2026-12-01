package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.Actor;
import org.openmesh.vm.api.ActorContext;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.api.Message;
import org.openmesh.vm.runtime.OpenMeshNode;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

class FlushSnapshotAckTest {

    private static final AtomicBoolean delayFull = new AtomicBoolean();
    private static final AtomicBoolean fullUnacked = new AtomicBoolean();

    @Test
    void aStateOnlyAckCannotCompleteAFlushWithAnUnackedFullSnapshot() throws Exception {
        delayFull.set(false);
        fullUnacked.set(false);
        try (ServerSocket replica = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> serve(replica));
            try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                    .peer("b", "127.0.0.1", replica.getLocalPort())
                    .actorType("slow", SlowActor::new)
                    .heartbeatInterval(Duration.ofMillis(100))
                    .failureTimeout(Duration.ofSeconds(5))
                    .replicationInterval(Duration.ofMillis(20))
                    .callTimeout(Duration.ofSeconds(5))
                    .build()) {
                node.start();
                TestSupport.awaitContact(node, "b");
                ActorId actor = node.createActor("slow-1", "slow", true);
                node.flush(actor, Duration.ofSeconds(2));

                for (int i = 0; i < 3; i++) {
                    node.tell(actor, ByteBuffer.allocate(Long.BYTES).putLong(1).array());
                }
                delayFull.set(true);
                CompletableFuture<Long> result = CompletableFuture.supplyAsync(
                        () -> node.flush(actor, Duration.ofSeconds(2)));

                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> result.get(5, TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof IllegalStateException,
                        "flush must time out instead of accepting a state-only ack");
                assertTrue(fullUnacked.get(), "the full snapshot was never acknowledged");
            }
        }
    }

    static final class SlowActor implements Actor {
        @Override
        public void onMessage(ActorContext context, Message message) {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            long delta = ByteBuffer.wrap(message.payload()).getLong();
            context.state().writeLong(0, context.state().readLong(0) + delta);
        }
    }

    private static void serve(ServerSocket server) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            readFrame(in);
            writeFrame(out, new WireMessage.Hello("b"));
            // One heartbeat is enough: the node's failure timeout is 5 s and the test is short.
            writeFrame(out, new WireMessage.Heartbeat("b", 1));
            while (true) {
                WireMessage message = readFrame(in);
                if (message instanceof WireMessage.StateSync sync) {
                    if (sync.mailboxIncluded() && delayFull.get()) {
                        fullUnacked.set(true);
                    } else {
                        writeFrame(out, new WireMessage.StateAck(sync.actor(),
                                sync.version(), sync.snapshotId()));
                    }
                }
            }
        } catch (IOException e) {
            // node closed
        }
    }

    private static void writeFrame(DataOutputStream out, WireMessage message)
            throws IOException {
        byte[] payload = Codec.encode(message);
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
