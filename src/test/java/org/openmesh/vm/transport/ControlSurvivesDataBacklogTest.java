package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * A full data budget must not reject control frames: acknowledgements and replies are drained
 * ahead of bulk data and have their own retained-byte budget.
 */
class ControlSurvivesDataBacklogTest {

    @Test
    void anAckIsAcceptedWhileTheDataBudgetIsFull() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread.ofVirtual().start(() -> silentReader(server));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                ActorId actor = ActorId.of("x");
                // 17 x 4 MiB = 68 MiB: exceeds the 48 MiB data budget.
                for (int i = 0; i < 17; i++) {
                    transport.send("p", new WireMessage.Tell(actor, i, new byte[4 * 1024 * 1024]));
                }
                long dropsBefore = transport.droppedFrames();
                boolean accepted = transport.send("p", new WireMessage.TellAck(actor, 1));
                assertTrue(accepted, "a control ack must not be rejected by the data backlog");
                assertEquals(dropsBefore, transport.droppedFrames(),
                        "the ack must not be counted as dropped");
            }
        }
    }

    private static void awaitSession(TcpTransport transport) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (!transport.sessions().isEmpty()) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void silentReader(ServerSocket server) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            int length = in.readInt();
            in.readFully(new byte[length]);
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();
            Thread.sleep(10_000);
        } catch (IOException | InterruptedException e) {
            // transport closed
        }
    }
}
