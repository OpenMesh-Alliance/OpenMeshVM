package org.openmesh.vm.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.TestSupport;
import org.openmesh.vm.api.ActorId;
import org.openmesh.vm.demo.CounterActor;
import org.openmesh.vm.transport.Codec;
import org.openmesh.vm.transport.WireMessage;

class ReplicationLagWarningTest {

    private static final class CapturingHandler extends Handler {
        private final List<LogRecord> records = new CopyOnWriteArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void sustainedLagEmitsABoundedWarning() throws Exception {
        try (ServerSocket replica = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> serve(replica));
            Logger logger = Logger.getLogger(OpenMeshNode.class.getName());
            CapturingHandler handler = new CapturingHandler();
            Level previous = logger.getLevel();
            logger.setLevel(Level.ALL);
            logger.addHandler(handler);
            try (OpenMeshNode node = OpenMeshNode.builder("a", 0)
                    .peer("b", "127.0.0.1", replica.getLocalPort())
                    .actorType(CounterActor.TYPE, CounterActor::new)
                    .heartbeatInterval(Duration.ofMillis(100))
                    .failureTimeout(Duration.ofSeconds(5))
                    .replicationInterval(Duration.ofMillis(20))
                    .callTimeout(Duration.ofSeconds(2))
                    .build()) {
                node.start();
                TestSupport.awaitContact(node, "b");
                ActorId actor = node.createActor("counter-1", CounterActor.TYPE);
                node.tell(actor, CounterActor.delta(1));
                TestSupport.awaitValue(node, actor, 1);

                TestSupport.await(TestSupport.WAIT, () -> handler.records.stream().anyMatch(
                                record -> record.getMessage().contains("replication lag")),
                        "a replication-lag warning");
                assertTrue(handler.records.stream()
                                .filter(r -> r.getMessage().contains("replication lag"))
                                .count() <= 2,
                        "the warning must be rate-limited");
            } finally {
                logger.removeHandler(handler);
                logger.setLevel(previous);
            }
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
            writeFrame(out, new WireMessage.Heartbeat("b", 1));
            while (true) {
                readFrame(in); // deliberately never acknowledge STATE_SYNC
            }
        } catch (IOException ignored) {
            // node closed
        }
    }

    private static void writeFrame(DataOutputStream out, WireMessage message) throws IOException {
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
