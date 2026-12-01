package org.openmesh.vm.transport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import org.junit.jupiter.api.Test;

/**
 * The first frame is unauthenticated. A declared length far above a HELLO must be rejected from
 * its length prefix, before the node allocates or decodes the payload.
 */
class HandshakeFrameBoundTest {

    @Test
    void anOversizedFirstFrameIsRejectedBeforeThePayload() throws Exception {
        try (TcpTransport transport = new TcpTransport("a", 0)) {
            transport.addPeer("b", "127.0.0.1", 1);
            transport.start();
            try (Socket socket = new Socket("127.0.0.1", transport.port())) {
                socket.setSoTimeout(2_000);
                DataInputStream in = new DataInputStream(
                        new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                readFrame(in); // the server sends its HELLO first

                out.writeInt(16 * 1024 * 1024);
                out.write(new byte[] {1, 2, 3, 4});
                out.flush();

                // The server must close the connection without waiting for 16 MiB. If it tried
                // to read the payload, this read would time out instead of reaching EOF.
                int next;
                try {
                    next = in.read();
                } catch (java.net.SocketTimeoutException stillWaiting) {
                    org.junit.jupiter.api.Assertions.fail(
                            "the server kept waiting for the oversized payload");
                    return;
                } catch (IOException closed) {
                    next = -1;
                }
                assertTrue(next == -1, "the server should close an oversized handshake frame");
            }
        }
    }

    private static WireMessage readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return Codec.decode(payload);
    }
}
