package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmesh.vm.api.ActorId;

/**
 * The write watchdog must distinguish a slow reader that keeps making progress from a peer that
 * stopped reading: a large frame on a slow link must not be killed mid-transfer.
 */
class SlowWriteProgressTest {

    @Test
    void aSlowButProgressingReaderIsNotDisconnected() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch frameRead = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> slowReader(server, frameRead));
            try (TcpTransport transport = new TcpTransport("a", 0)) {
                transport.addPeer("p", "127.0.0.1", server.getLocalPort());
                transport.writeTimeoutNanos(TimeUnit.MILLISECONDS.toNanos(300));
                transport.start();
                transport.send("p", new WireMessage.Heartbeat("a", 1));
                awaitSession(transport);
                Thread.sleep(100);

                transport.send("p", new WireMessage.Tell(ActorId.of("x"), 1,
                        new byte[8 * 1024 * 1024]));
                assertTrue(frameRead.await(20, TimeUnit.SECONDS),
                        "a slow but progressing reader must not be disconnected");
                assertTrue(!transport.sessions().isEmpty(), "the session must survive");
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

    private static void slowReader(ServerSocket server, CountDownLatch frameRead) {
        try (Socket socket = server.accept()) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            int helloLength = in.readInt();
            in.readFully(new byte[helloLength]);
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            byte[] hello = Codec.encode(new WireMessage.Hello("p"));
            out.writeInt(hello.length);
            out.write(hello);
            out.flush();

            int length = in.readInt();
            byte[] chunk = new byte[4 * 1024];
            int remaining = length;
            while (remaining > 0) {
                int read = in.read(chunk, 0, Math.min(chunk.length, remaining));
                if (read < 0) {
                    return;
                }
                remaining -= read;
                Thread.sleep(2);
            }
            frameRead.countDown();
            Thread.sleep(2_000);
        } catch (IOException | InterruptedException e) {
            // transport closed
        }
    }
}
